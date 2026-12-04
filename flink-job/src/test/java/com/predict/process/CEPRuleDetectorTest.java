package com.predict.process;

import com.predict.config.JobConfig;
import com.predict.pojo.AnomalyResult;
import com.predict.pojo.SensorData;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.streaming.api.operators.KeyedProcessOperator;
import org.apache.flink.streaming.runtime.streamrecord.StreamRecord;
import org.apache.flink.streaming.util.KeyedOneInputStreamOperatorTestHarness;
import org.apache.flink.streaming.api.watermark.Watermark;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 契约测试：CEP 规则命中 + 同一 (deviceId, ruleId) 冷却期内只告警一次。 */
class CEPRuleDetectorTest {

    private KeyedOneInputStreamOperatorTestHarness<String, SensorData, AnomalyResult> harness;

    @BeforeEach
    void setUp() throws Exception {
        harness = new KeyedOneInputStreamOperatorTestHarness<>(
                new KeyedProcessOperator<>(new CEPRuleDetector()),
                SensorData::getDeviceId,
                Types.STRING
        );
        harness.open();
    }

    @AfterEach
    void tearDown() throws Exception {
        harness.close();
    }

    private static SensorData data(long ts, double temp, double vib, double curr, double pres) {
        return new SensorData("device_001", ts, temp, vib, curr, pres, false);
    }

    private static SensorData normal(long ts) {
        return data(ts, 45, 0.5, 1.5, 100);
    }

    @Test
    void r1FiresOnceDuringCooldown() throws Exception {
        // 温度每秒 +4°C，连续上升 6 个点：riseCount 在第 3 次上升时达到 3
        for (int i = 0; i < 6; i++) {
            harness.processElement(new StreamRecord<>(data(1000L * (i + 1), 45 + 4 * i, 0.5, 1.5, 100)));
        }
        List<AnomalyResult> out = harness.extractOutputValues();
        assertEquals(1, out.size(), "冷却期内不应重复告警");
        assertEquals("R1", out.get(0).getRuleId());
        assertEquals("CEP", out.get(0).getSource());
        assertEquals(1.0, out.get(0).getAnomalyScore());
    }

    @Test
    void r1FiresAgainAfterCooldown() throws Exception {
        long ts = 1000L;
        int emitted = 0;
        for (int i = 0; i < 100; i++, ts += 1000L) {
            harness.processElement(new StreamRecord<>(data(ts, 45 + 4 * i, 0.5, 1.5, 100)));
        }
        List<AnomalyResult> out = harness.extractOutputValues();
        for (AnomalyResult r : out) {
            if ("R1".equals(r.getRuleId())) emitted++;
        }
        // 100 秒持续上升，冷却期 60 秒：第一次在第 3 秒，第二次在 ≥ 63 秒
        assertEquals(2, emitted, "冷却期结束后应再次告警");
        assertTrue(out.get(1).getTimestamp() - out.get(0).getTimestamp() >= JobConfig.CEP_ALARM_COOLDOWN_MS);
    }

    @Test
    void r1DoesNotFireOnSlowRise() throws Exception {
        for (int i = 0; i < 10; i++) {
            harness.processElement(new StreamRecord<>(data(1000L * (i + 1), 45 + 1.0 * i, 0.5, 1.5, 100)));
        }
        assertTrue(harness.extractOutputValues().isEmpty(), "单次升幅 1°C < 阈值 2°C，不应命中 R1");
    }

    @Test
    void r2FiresOnVibrationAndCurrentOverThreshold() throws Exception {
        harness.processElement(new StreamRecord<>(normal(1000L)));
        harness.processElement(new StreamRecord<>(data(2000L, 45, 6.0, 4.0, 100)));
        List<AnomalyResult> out = harness.extractOutputValues();
        assertEquals(Collections.singletonList("R2"), out.stream().map(AnomalyResult::getRuleId).collect(Collectors.toList()));
    }

    @Test
    void r3FiresOnPressureDrop() throws Exception {
        harness.processElement(new StreamRecord<>(normal(1000L)));
        harness.processElement(new StreamRecord<>(data(2000L, 45, 0.5, 1.5, 95))); // 下降 5，不够
        assertTrue(harness.extractOutputValues().isEmpty());
        harness.processElement(new StreamRecord<>(data(3000L, 45, 0.5, 1.5, 80))); // 下降 15 ≥ 10
        List<AnomalyResult> out = harness.extractOutputValues();
        assertEquals(1, out.size());
        assertEquals("R3", out.get(0).getRuleId());
        assertEquals(80.0, out.get(0).getRawSensor()[3]);
    }
}
