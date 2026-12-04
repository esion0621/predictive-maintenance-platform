package com.predict;

import com.predict.config.JobConfig;
import com.predict.pojo.AnomalyResult;
import com.predict.pojo.SensorData;
import com.predict.process.CEPRuleDetector;
import com.predict.process.FeatureExtractor;
import com.predict.process.ModelLoader;
import com.predict.sink.MySQLSink;
import com.predict.sink.RedisSink;
import com.predict.source.SensorDataDeserializationSchema;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.functions.FilterFunction;
import org.apache.flink.connector.file.sink.FileSink;
import org.apache.flink.contrib.streaming.state.RocksDBStateBackend;
import org.apache.flink.core.fs.Path;
import org.apache.flink.formats.parquet.ParquetWriterFactory;
import org.apache.flink.formats.parquet.avro.AvroParquetWriters;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.sink.filesystem.BucketAssigner;
import org.apache.flink.streaming.api.functions.sink.filesystem.bucketassigners.SimpleVersionedStringSerializer;
import org.apache.flink.streaming.api.functions.sink.filesystem.rollingpolicies.CheckpointRollingPolicy;
import org.apache.flink.streaming.api.functions.sink.filesystem.PartFileInfo;
import org.apache.flink.streaming.connectors.kafka.FlinkKafkaConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

public class FlinkJob {
    private static final Logger LOG = LoggerFactory.getLogger(FlinkJob.class);

    public static void main(String[] args) throws Exception {
        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.setParallelism(2);

        env.setStateBackend(new RocksDBStateBackend(JobConfig.HDFS_NAMENODE + JobConfig.HDFS_CHECKPOINT_PATH));
        env.enableCheckpointing(60000);
        env.getCheckpointConfig().setMinPauseBetweenCheckpoints(30000);
        env.getCheckpointConfig().setCheckpointTimeout(600000);

        Properties kafkaProps = new Properties();
        kafkaProps.setProperty("bootstrap.servers", JobConfig.KAFKA_BOOTSTRAP_SERVERS);
        kafkaProps.setProperty("group.id", JobConfig.KAFKA_GROUP_ID);

        FlinkKafkaConsumer<SensorData> kafkaSource = new FlinkKafkaConsumer<>(
                JobConfig.KAFKA_TOPIC,
                new SensorDataDeserializationSchema(),
                kafkaProps
        );
        kafkaSource.assignTimestampsAndWatermarks(
                WatermarkStrategy.<SensorData>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                        .withTimestampAssigner((event, timestamp) -> event.getTimestamp())
        );

        DataStream<SensorData> sensorStream = env.addSource(kafkaSource).name("Kafka Source");
        // 数据清洗：过滤非法值/解析失败的记录。合法区间在 JobConfig 中，必须与 producer.py 的 LIMITS 一致。
        sensorStream = sensorStream
                .filter(new SensorDataFilter())
                .name("Data Cleaning");


        // ----- 使用 Parquet 格式写入 HDFS，按天分区（dt=yyyy-MM-dd），按大小/时间滚动 -----
        Path parquetOutputPath = new Path(JobConfig.HDFS_SENSOR_OUTPUT_PATH);
        ParquetWriterFactory<SensorData> writerFactory = AvroParquetWriters.forReflectRecord(SensorData.class);
        final ConcurrentHashMap<String, Long> bucketCreationTime = new ConcurrentHashMap<>();
        final long rollSizeBytes = 128L * 1024 * 1024;

        FileSink<SensorData> parquetSink = FileSink
                .forBulkFormat(parquetOutputPath, writerFactory)
                .withBucketAssigner(new DateTimeBucketAssigner())
                .withRollingPolicy(new CheckpointRollingPolicy<SensorData, String>() {
                    @Override
                    public boolean shouldRollOnCheckpoint(PartFileInfo<String> partFileState) {
                        // 不按 checkpoint 滚动：每分钟一个小文件会产生大量 HDFS 小文件
                        return false;
                    }

                    @Override
                    public boolean shouldRollOnEvent(PartFileInfo<String> partFileState, SensorData element) throws IOException {
                        return partFileState.getSize() > rollSizeBytes;
                    }

                    @Override
                    public boolean shouldRollOnProcessingTime(PartFileInfo<String> partFileState, long currentTime) throws IOException {
                        String bucketId = partFileState.getBucketId();
                        long creationTime = bucketCreationTime.computeIfAbsent(bucketId, k -> currentTime);
                        boolean shouldRoll = (currentTime - creationTime) > 10 * 60 * 1000;
                        if (shouldRoll) {
                            bucketCreationTime.remove(bucketId);
                        }
                        return shouldRoll;
                    }
                })
                .build();
        sensorStream.sinkTo(parquetSink).name("HDFS Parquet Sink");

        // CEP 前置检测：逐条匹配已知异常模式，命中则毫秒级告警
        DataStream<AnomalyResult> cepResultStream = sensorStream
                .keyBy(SensorData::getDeviceId)
                .process(new CEPRuleDetector()).name("CEP Rule Detector");

        // 特征提取 + 模型推理
        DataStream<AnomalyResult> modelResultStream = sensorStream
                .keyBy(SensorData::getDeviceId)
                .process(new FeatureExtractor()).name("Feature Extractor")
                .map(new ModelLoader()).name("Model Inference");

        // union：已知故障走规则，未知异常走模型；两路独立写入 Redis/MySQL，告警按指纹去重
        DataStream<AnomalyResult> resultStream = cepResultStream.union(modelResultStream);

        resultStream.addSink(new RedisSink()).name("Redis Sink");
        resultStream.addSink(new MySQLSink()).name("MySQL Sink");

        env.execute("Device Anomaly Detection Job");
    }

    /** 非法值直接丢弃并计数；解析失败的记录全为 0，同样在这里被过滤。 */
    public static class SensorDataFilter implements FilterFunction<SensorData> {
        private static final Logger FILTER_LOG = LoggerFactory.getLogger(SensorDataFilter.class);
        private transient long dropped;

        @Override
        public boolean filter(SensorData value) {
            boolean valid = value.getTemperature() >= JobConfig.MIN_TEMPERATURE && value.getTemperature() <= JobConfig.MAX_TEMPERATURE &&
                            value.getVibration() >= JobConfig.MIN_VIBRATION && value.getVibration() <= JobConfig.MAX_VIBRATION &&
                            value.getCurrent() >= JobConfig.MIN_CURRENT && value.getCurrent() <= JobConfig.MAX_CURRENT &&
                            value.getPressure() >= JobConfig.MIN_PRESSURE && value.getPressure() <= JobConfig.MAX_PRESSURE;
            if (!valid) {
                dropped++;
                if (dropped % 100 == 1) {
                    FILTER_LOG.warn("Dropped {} invalid records so far on this subtask, last: {}", dropped, value);
                }
            }
            return valid;
        }
    }

    public static class DateTimeBucketAssigner implements BucketAssigner<SensorData, String> {
        private static final DateTimeFormatter formatter = DateTimeFormatter.ofPattern("'dt='yyyy-MM-dd");

        @Override
        public String getBucketId(SensorData element, Context context) {
            long timestamp = element.getTimestamp();
            LocalDateTime dateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(timestamp), ZoneId.systemDefault());
            return formatter.format(dateTime);
        }

        @Override
        public SimpleVersionedStringSerializer getSerializer() {
            return SimpleVersionedStringSerializer.INSTANCE;
        }
    }
}
