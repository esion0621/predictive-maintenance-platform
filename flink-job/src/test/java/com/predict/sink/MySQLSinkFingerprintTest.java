package com.predict.sink;

import com.predict.pojo.AnomalyResult;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** 契约测试：告警指纹 = 设备 + 来源/规则 + 时间桶，决定 alarm_event 的去重键。 */
class MySQLSinkFingerprintTest {

    @Test
    void sameBucketSameRuleDeduplicates() {
        AnomalyResult a = new AnomalyResult("device_001", 61_000L, new double[4], 0.9, true, "CEP", "R1");
        AnomalyResult b = new AnomalyResult("device_001", 119_999L, new double[4], 0.9, true, "CEP", "R1");
        assertEquals(MySQLSink.fingerprint(a), MySQLSink.fingerprint(b));
    }

    @Test
    void differentRuleOrBucketDiffers() {
        AnomalyResult r1 = new AnomalyResult("device_001", 61_000L, new double[4], 1.0, true, "CEP", "R1");
        AnomalyResult r3 = new AnomalyResult("device_001", 61_000L, new double[4], 1.0, true, "CEP", "R3");
        AnomalyResult nextBucket = new AnomalyResult("device_001", 120_000L, new double[4], 1.0, true, "CEP", "R1");
        AnomalyResult model = new AnomalyResult("device_001", 61_000L, new double[4], 0.9, true, "MODEL", null);
        assertNotEquals(MySQLSink.fingerprint(r1), MySQLSink.fingerprint(r3));
        assertNotEquals(MySQLSink.fingerprint(r1), MySQLSink.fingerprint(nextBucket));
        assertNotEquals(MySQLSink.fingerprint(r1), MySQLSink.fingerprint(model));
        assertEquals("device_001:MODEL::1", MySQLSink.fingerprint(model));
    }
}
