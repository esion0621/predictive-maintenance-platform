package com.predict.process;

import com.predict.config.JobConfig;
import com.predict.pojo.FeatureWindow;
import com.predict.pojo.SensorData;
import org.apache.flink.api.common.state.ListState;
import org.apache.flink.api.common.state.ListStateDescriptor;
import org.apache.flink.api.common.state.ValueState;
import org.apache.flink.api.common.state.ValueStateDescriptor;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.util.Collector;

import java.util.ArrayList;
import java.util.List;

/**
 * 手写滑动窗口：窗口长度 WINDOW_SIZE_MS、滑动步长 WINDOW_SLIDE_MS，按事件时间对齐。
 * 窗口 [windowEnd - WINDOW_SIZE_MS, windowEnd] 两端闭区间；窗口结束时输出四个特征。
 * ModelTrainingJob 的离线特征必须使用完全相同的窗口定义与公式。
 */
public class FeatureExtractor extends KeyedProcessFunction<String, SensorData, FeatureWindow> {

    private transient ListState<SensorData> windowBuffer;
    private transient ValueState<Long> nextTriggerTime;

    @Override
    public void open(Configuration parameters) throws Exception {
        super.open(parameters);
        ListStateDescriptor<SensorData> bufferDesc = new ListStateDescriptor<>("windowBuffer", SensorData.class);
        windowBuffer = getRuntimeContext().getListState(bufferDesc);

        ValueStateDescriptor<Long> triggerDesc = new ValueStateDescriptor<>("nextTriggerTime", Long.class);
        nextTriggerTime = getRuntimeContext().getState(triggerDesc);
    }

    @Override
    public void processElement(SensorData value, Context ctx, Collector<FeatureWindow> out) throws Exception {
        // 将当前数据加入窗口缓冲区
        windowBuffer.add(value);

        // 计算当前时间戳的窗口结束时间（对齐到滑动步长）
        long currentTime = value.getTimestamp();
        long windowEnd = ((currentTime / JobConfig.WINDOW_SLIDE_MS) + 1) * JobConfig.WINDOW_SLIDE_MS;

        // 获取下次触发时间
        Long next = nextTriggerTime.value();
        if (next == null || windowEnd > next) {
            // 注册定时器，在窗口结束时间触发
            ctx.timerService().registerEventTimeTimer(windowEnd);
            nextTriggerTime.update(windowEnd);
        }
    }

    @Override
    public void onTimer(long timestamp, OnTimerContext ctx, Collector<FeatureWindow> out) throws Exception {
        // 从状态中取出所有属于该窗口的数据
        List<SensorData> buffer = new ArrayList<>();
        windowBuffer.get().forEach(buffer::add);
        if (buffer.isEmpty()) return;

        // 清理过期数据：只保留仍可能落在后续窗口内的数据（timestamp > timestamp - WINDOW_SIZE）
        long windowStart = timestamp - JobConfig.WINDOW_SIZE_MS;
        windowBuffer.clear();
        List<SensorData> windowData = new ArrayList<>();
        List<SensorData> retained = new ArrayList<>();
        for (SensorData data : buffer) {
            if (data.getTimestamp() > windowStart) {
                retained.add(data);
            }
            // 与 Flink 窗口语义一致：两端闭区间
            if (data.getTimestamp() >= windowStart && data.getTimestamp() <= timestamp) {
                windowData.add(data);
            }
        }
        // ListState.add 声明了受检异常，不能直接作为 forEach 的 Consumer
        for (SensorData data : retained) {
            windowBuffer.add(data);
        }

        if (windowData.isEmpty()) return;

        // 计算特征（buffer 为到达顺序，生产者按 device_id 分区后即时间顺序）
        double avgTemp = 0, maxVib = -Double.MAX_VALUE, sumCurrent = 0;
        for (SensorData d : windowData) {
            avgTemp += d.getTemperature();
            maxVib = Math.max(maxVib, d.getVibration());
            sumCurrent += d.getCurrent();
        }
        avgTemp /= windowData.size();
        double avgCurrent = sumCurrent / windowData.size();
        double currentVariance = 0;
        for (SensorData d : windowData) {
            currentVariance += Math.pow(d.getCurrent() - avgCurrent, 2);
        }
        currentVariance /= windowData.size();
        double pressureChangeRate = windowData.get(windowData.size() - 1).getPressure() - windowData.get(0).getPressure();

        SensorData last = windowData.get(windowData.size() - 1);
        double[] lastSensor = {last.getTemperature(), last.getVibration(), last.getCurrent(), last.getPressure()};

        out.collect(new FeatureWindow(
                ctx.getCurrentKey(),
                timestamp,
                avgTemp,
                maxVib,
                currentVariance,
                pressureChangeRate,
                lastSensor
        ));
    }
}
