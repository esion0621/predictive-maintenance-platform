package com.predict.pojo;

import java.io.Serializable;

/** 一个滑动窗口的四个特征 + 窗口内最后一条原始读数（供 Redis 展示真实传感器值）。 */
public class FeatureWindow implements Serializable {
    private String deviceId;
    private long windowEndTime;
    private double avgTemperature;
    private double maxVibration;
    private double currentVariance;
    private double pressureChangeRate;
    /** 窗口内最后一条原始读数，字段顺序：[temperature, vibration, current, pressure] */
    private double[] lastSensor;

    public FeatureWindow() {}

    public FeatureWindow(String deviceId, long windowEndTime, double avgTemperature, double maxVibration,
                         double currentVariance, double pressureChangeRate, double[] lastSensor) {
        this.deviceId = deviceId;
        this.windowEndTime = windowEndTime;
        this.avgTemperature = avgTemperature;
        this.maxVibration = maxVibration;
        this.currentVariance = currentVariance;
        this.pressureChangeRate = pressureChangeRate;
        this.lastSensor = lastSensor;
    }

    // Getters and Setters
    public String getDeviceId() { return deviceId; }
    public void setDeviceId(String deviceId) { this.deviceId = deviceId; }
    public long getWindowEndTime() { return windowEndTime; }
    public void setWindowEndTime(long windowEndTime) { this.windowEndTime = windowEndTime; }
    public double getAvgTemperature() { return avgTemperature; }
    public void setAvgTemperature(double avgTemperature) { this.avgTemperature = avgTemperature; }
    public double getMaxVibration() { return maxVibration; }
    public void setMaxVibration(double maxVibration) { this.maxVibration = maxVibration; }
    public double getCurrentVariance() { return currentVariance; }
    public void setCurrentVariance(double currentVariance) { this.currentVariance = currentVariance; }
    public double getPressureChangeRate() { return pressureChangeRate; }
    public void setPressureChangeRate(double pressureChangeRate) { this.pressureChangeRate = pressureChangeRate; }
    public double[] getLastSensor() { return lastSensor; }
    public void setLastSensor(double[] lastSensor) { this.lastSensor = lastSensor; }

    public double[] getFeatures() {
        return new double[]{avgTemperature, maxVibration, currentVariance, pressureChangeRate};
    }
}
