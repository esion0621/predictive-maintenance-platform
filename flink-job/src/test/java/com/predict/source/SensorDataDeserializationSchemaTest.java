package com.predict.source;

import com.predict.pojo.SensorData;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 契约测试：Kafka 消息解析不会让作业失败，坏消息变成会被清洗过滤掉的无效记录。 */
class SensorDataDeserializationSchemaTest {

    private final SensorDataDeserializationSchema schema = new SensorDataDeserializationSchema();

    @Test
    void parsesProducerMessageIncludingAbnormalFlag() throws Exception {
        String json = "{\"device_id\":\"device_001\",\"timestamp\":1700000000000,\"temperature\":50.0,"
                + "\"vibration\":1.2,\"current\":1.5,\"pressure\":100.0,\"is_abnormal\":true}";
        SensorData d = schema.deserialize(json.getBytes(StandardCharsets.UTF_8));
        assertEquals("device_001", d.getDeviceId());
        assertEquals(1700000000000L, d.getTimestamp());
        assertEquals(50.0, d.getTemperature());
        assertTrue(d.getIsAbnormal());
    }

    @Test
    void abnormalFlagDefaultsToFalseWhenMissing() throws Exception {
        String json = "{\"device_id\":\"device_001\",\"timestamp\":1,\"temperature\":50.0,"
                + "\"vibration\":1.2,\"current\":1.5,\"pressure\":100.0}";
        assertFalse(schema.deserialize(json.getBytes(StandardCharsets.UTF_8)).getIsAbnormal());
    }

    @Test
    void emptyOrMalformedMessageBecomesInvalidRecordInsteadOfException() throws Exception {
        SensorData empty = schema.deserialize(new byte[0]);
        SensorData nullMsg = schema.deserialize(null);
        SensorData garbage = schema.deserialize("not json".getBytes(StandardCharsets.UTF_8));
        for (SensorData d : new SensorData[]{empty, nullMsg, garbage}) {
            assertNotNull(d);
            assertEquals(0.0, d.getTemperature(), "全 0 记录会被 FlinkJob.SensorDataFilter 过滤");
        }
    }
}
