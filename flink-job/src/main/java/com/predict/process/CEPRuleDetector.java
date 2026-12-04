package com.predict.process;

import com.predict.config.JobConfig;
import com.predict.pojo.AnomalyResult;
import com.predict.pojo.SensorData;
import org.apache.flink.api.common.state.MapState;
import org.apache.flink.api.common.state.MapStateDescriptor;
import org.apache.flink.api.common.state.ValueState;
import org.apache.flink.api.common.state.ValueStateDescriptor;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.util.Collector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * CEP前置拦截：逐条检测已知时序异常模式
 * R1: 温度连续上升（每条增幅 ≥ 阈值，连续 ≥ N 次）
 * R2: 振动+电流双超阈值
 * R3: 压力急降
 * 命中规则：立即生成告警（source=CEP），不再等模型推理。
 * 同一 (deviceId, ruleId) 在冷却期内只输出一次告警，避免故障持续期间重复告警。
 */
public class CEPRuleDetector extends KeyedProcessFunction<String, SensorData, AnomalyResult> {

    private static final Logger LOG = LoggerFactory.getLogger(CEPRuleDetector.class);

    private transient ValueState<Double> lastTemp;
    private transient ValueState<Integer> tempRiseCount;
    private transient ValueState<Double> lastPressure;
    /** key = ruleId，value = 该规则上一次告警的事件时间 */
    private transient MapState<String, Long> lastAlarmTime;

    @Override
    public void open(Configuration parameters) throws Exception {
        super.open(parameters);
        lastTemp = getRuntimeContext().getState(new ValueStateDescriptor<>("cepLastTemp", Double.class));
        tempRiseCount = getRuntimeContext().getState(new ValueStateDescriptor<>("cepTempRiseCount", Integer.class));
        lastPressure = getRuntimeContext().getState(new ValueStateDescriptor<>("cepLastPressure", Double.class));
        lastAlarmTime = getRuntimeContext().getMapState(new MapStateDescriptor<>("cepLastAlarmTime", String.class, Long.class));
    }

    @Override
    public void processElement(SensorData value, Context ctx, Collector<AnomalyResult> out) throws Exception {
        List<String> hits = new ArrayList<>();

        // R1: 温度连续上升
        Double prevTemp = lastTemp.value();
        Integer riseCount = tempRiseCount.value();
        if (riseCount == null) riseCount = 0;

        if (prevTemp != null && (value.getTemperature() - prevTemp) >= JobConfig.CEP_TEMP_RISE_THRESHOLD) {
            riseCount++;
        } else {
            riseCount = 0;
        }
        if (riseCount >= JobConfig.CEP_TEMP_RISE_COUNT) {
            hits.add("R1");
        }
        lastTemp.update(value.getTemperature());
        tempRiseCount.update(riseCount);

        // R2: 振动+电流双超阈值
        if (value.getVibration() > JobConfig.CEP_VIBRATION_THRESHOLD
                && value.getCurrent() > JobConfig.CEP_CURRENT_THRESHOLD) {
            hits.add("R2");
        }

        // R3: 压力急降
        Double prevPressure = lastPressure.value();
        if (prevPressure != null && (prevPressure - value.getPressure()) >= JobConfig.CEP_PRESSURE_DROP_THRESHOLD) {
            hits.add("R3");
        }
        lastPressure.update(value.getPressure());

        double[] raw = {
                value.getTemperature(),
                value.getVibration(),
                value.getCurrent(),
                value.getPressure()
        };
        for (String ruleId : hits) {
            Long last = lastAlarmTime.get(ruleId);
            if (last != null && value.getTimestamp() - last < JobConfig.CEP_ALARM_COOLDOWN_MS) {
                continue; // 冷却期内不重复告警
            }
            lastAlarmTime.put(ruleId, value.getTimestamp());
            out.collect(new AnomalyResult(value.getDeviceId(), value.getTimestamp(), raw, 1.0, true, "CEP", ruleId));
            LOG.info("CEP rule {} triggered for device {}", ruleId, value.getDeviceId());
        }
    }
}
