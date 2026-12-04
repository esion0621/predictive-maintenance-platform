package com.predict.process;

import com.predict.pojo.FeatureWindow;
import com.predict.pojo.SensorData;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.streaming.api.operators.KeyedProcessOperator;
import org.apache.flink.streaming.api.watermark.Watermark;
import org.apache.flink.streaming.runtime.streamrecord.StreamRecord;
import org.apache.flink.streaming.util.KeyedOneInputStreamOperatorTestHarness;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 契约测试：FeatureExtractor 的窗口边界与四个特征公式。
 * 窗口 [windowEnd - 30s, windowEnd] 两端闭区间，windowEnd 对齐到 10s；ModelTrainingJob 必须给出同样的结果。
 */
class FeatureExtractorTest {

    private KeyedOneInputStreamOperatorTestHarness<String, SensorData, FeatureWindow> harness;

    @BeforeEach
    void setUp() throws Exception {
        harness = new KeyedOneInputStreamOperatorTestHarness<>(
                new KeyedProcessOperator<>(new FeatureExtractor()),
                SensorData::getDeviceId,
                Types.STRING
        );
        harness.open();
    }

    @AfterEach
    void tearDown() throws Exception {
        harness.close();
    }

    @Test
    void computesWindowFeaturesAndCarriesLastRawReading() throws Exception {
        double sumCurrent = 0;
        for (int i = 1; i <= 9; i++) {
            double current = 1.0 + 0.1 * i;
            sumCurrent += current;
            harness.processElement(new StreamRecord<>(
                    new SensorData("device_001", i * 1000L, 40 + i, 0.1 * i, current, 100 - i, false)));
        }
        harness.processWatermark(new Watermark(10000L));

        List<FeatureWindow> out = harness.extractOutputValues();
        assertEquals(1, out.size());
        FeatureWindow w = out.get(0);
        assertEquals("device_001", w.getDeviceId());
        assertEquals(10000L, w.getWindowEndTime());

        assertEquals(45.0, w.getAvgTemperature(), 1e-9);          // 41..49 的均值
        assertEquals(0.9, w.getMaxVibration(), 1e-9);              // 0.1..0.9 的最大值
        double meanCurrent = sumCurrent / 9;
        double expectedVar = 0;
        for (int i = 1; i <= 9; i++) {
            expectedVar += Math.pow(1.0 + 0.1 * i - meanCurrent, 2);
        }
        expectedVar /= 9;
        assertEquals(expectedVar, w.getCurrentVariance(), 1e-9);   // 总体方差
        assertEquals(-8.0, w.getPressureChangeRate(), 1e-9);       // 末条 91 - 首条 99
        assertEquals(49.0, w.getLastSensor()[0], 1e-9);   // 40 + 9
        assertEquals(0.9, w.getLastSensor()[1], 1e-9);
        assertEquals(1.9, w.getLastSensor()[2], 1e-9);
        assertEquals(91.0, w.getLastSensor()[3], 1e-9);
    }

    @Test
    void recordOnWindowBoundaryBelongsToBothWindows() throws Exception {
        // ts=10000 的记录既属于窗口 [−20000,10000]，也属于窗口 [−10000,20000]（两端闭区间，与 Spark 侧一致）
        harness.processElement(new StreamRecord<>(new SensorData("device_001", 5000L, 45, 1, 1.5, 100, false)));
        harness.processElement(new StreamRecord<>(new SensorData("device_001", 10000L, 50, 1, 1.5, 100, false)));
        harness.processElement(new StreamRecord<>(new SensorData("device_001", 15000L, 60, 1, 1.5, 100, false)));
        harness.processWatermark(new Watermark(20000L));

        List<FeatureWindow> out = harness.extractOutputValues();
        assertEquals(2, out.size());
        assertEquals(10000L, out.get(0).getWindowEndTime());
        assertEquals(47.5, out.get(0).getAvgTemperature(), 1e-9);  // (45 + 50) / 2
        assertEquals(20000L, out.get(1).getWindowEndTime());
        assertEquals((45 + 50 + 60) / 3.0, out.get(1).getAvgTemperature(), 1e-9);   // 窗口 [−10000, 20000] 含 3 条
    }
}
