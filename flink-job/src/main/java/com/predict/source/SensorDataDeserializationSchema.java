package com.predict.source;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.predict.pojo.SensorData;
import org.apache.flink.api.common.serialization.DeserializationSchema;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;

public class SensorDataDeserializationSchema implements DeserializationSchema<SensorData> {
    private static final long serialVersionUID = 1L;
    private static final Logger LOG = LoggerFactory.getLogger(SensorDataDeserializationSchema.class);
    private static final ObjectMapper objectMapper = new ObjectMapper();
    private static final SensorData INVALID = new SensorData();

    private transient long droppedCount;

    /**
     * 空消息或非法 JSON 不会让作业失败：返回一条全 0 的无效记录，由后续数据清洗过滤掉。
     */
    @Override
    public SensorData deserialize(byte[] message) throws IOException {
        if (message != null && message.length > 0) {
            try {
                return objectMapper.readValue(message, SensorData.class);
            } catch (Exception e) {
                LOG.warn("Skipping malformed Kafka record: {}", e.getMessage());
            }
        }
        droppedCount++;
        if (droppedCount % 100 == 1) {
            LOG.warn("Dropped {} malformed/empty Kafka records so far on this subtask", droppedCount);
        }
        return INVALID;
    }

    @Override
    public boolean isEndOfStream(SensorData nextElement) {
        return false;
    }

    @Override
    public TypeInformation<SensorData> getProducedType() {
        return TypeInformation.of(SensorData.class);
    }
}
