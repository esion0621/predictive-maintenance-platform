package com.predict.sink;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.predict.config.JobConfig;
import com.predict.pojo.AnomalyResult;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.streaming.api.functions.sink.RichSinkFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

import java.util.HashMap;
import java.util.Map;

/**
 * Redis 写入：
 * - device:latest:{id}  Hash：原始传感器读数（temperature/vibration/current/pressure）+ anomaly_score + source + rule_id + update_time
 * - alarm:list          List：最近 REDIS_ALARM_LIST_MAX 条告警 JSON
 * CEP 与 MODEL 两路都写 latest，互不抑制：原始读数两者一致，anomaly_score 为最后一次写入的分数。
 */
public class RedisSink extends RichSinkFunction<AnomalyResult> {
    private static final Logger LOG = LoggerFactory.getLogger(RedisSink.class);
    private static final int MAX_RETRIES = 3;

    private transient JedisPool jedisPool;
    private transient ObjectMapper objectMapper;

    @Override
    public void open(Configuration parameters) throws Exception {
        JedisPoolConfig poolConfig = new JedisPoolConfig();
        objectMapper = new ObjectMapper();
        poolConfig.setMaxTotal(10);
        jedisPool = new JedisPool(poolConfig, JobConfig.REDIS_HOST, JobConfig.REDIS_PORT, 2000, JobConfig.REDIS_PASSWORD);
    }

    @Override
    public void invoke(AnomalyResult value, Context context) throws Exception {
        try {
            writeWithRetry(value);
        } catch (Exception e) {
            LOG.error("Redis write failed for device {} after {} retries", value.getDeviceId(), MAX_RETRIES, e);
        }
    }

    private void writeWithRetry(AnomalyResult value) throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            try (Jedis jedis = jedisPool.getResource()) {
                write(jedis, value);
                return;
            } catch (Exception e) {
                last = e;
                LOG.warn("Redis write attempt {}/{} failed for device {}", attempt, MAX_RETRIES, value.getDeviceId());
            }
        }
        throw last;
    }

    private void write(Jedis jedis, AnomalyResult value) throws Exception {
        String latestKey = JobConfig.REDIS_DEVICE_LATEST_PREFIX + value.getDeviceId();
        double[] raw = value.getRawSensor();

        Map<String, String> status = new HashMap<>();
        status.put("temperature", String.valueOf(raw[0]));
        status.put("vibration", String.valueOf(raw[1]));
        status.put("current", String.valueOf(raw[2]));
        status.put("pressure", String.valueOf(raw[3]));
        status.put("anomaly_score", String.valueOf(value.getAnomalyScore()));
        status.put("update_time", String.valueOf(System.currentTimeMillis()));
        status.put("source", value.getSource() != null ? value.getSource() : "MODEL");
        status.put("rule_id", value.getRuleId() != null ? value.getRuleId() : "");
        jedis.hset(latestKey, status);

        // 如果告警，加入告警列表
        if (value.isAlarm()) {
            String alarmJson = objectMapper.writeValueAsString(value);
            jedis.lpush(JobConfig.REDIS_ALARM_LIST_KEY, alarmJson);
            jedis.ltrim(JobConfig.REDIS_ALARM_LIST_KEY, 0, JobConfig.REDIS_ALARM_LIST_MAX - 1);
        }
    }

    @Override
    public void close() throws Exception {
        if (jedisPool != null) {
            jedisPool.close();
        }
    }
}
