package com.predict.pojo;

import java.io.Serializable;

public class AnomalyResult implements Serializable {
    private String deviceId;
    private long timestamp;
    /** 模型输入特征 [avgTemperature, maxVibration, currentVariance, pressureChangeRate]；CEP 结果为原始读数。 */
    private double[] features;
    /** 原始传感器读数 [temperature, vibration, current, pressure]，Redis 设备状态用它展示。 */
    private double[] rawSensor;
    private double anomalyScore;
    private boolean isAlarm;
    private String source;   // "CEP" 或 "MODEL"，默认 "MODEL"
    private String ruleId;   // CEP 命中的规则ID（"R1"/"R2"/"R3"），MODEL 时为 null

    public AnomalyResult() {}

    public AnomalyResult(String deviceId, long timestamp, double[] features, double anomalyScore, boolean isAlarm) {
        this(deviceId, timestamp, features, features, anomalyScore, isAlarm, "MODEL", null);
    }

    public AnomalyResult(String deviceId, long timestamp, double[] features, double anomalyScore, boolean isAlarm, String source, String ruleId) {
        this(deviceId, timestamp, features, features, anomalyScore, isAlarm, source, ruleId);
    }

    public AnomalyResult(String deviceId, long timestamp, double[] features, double[] rawSensor,
                         double anomalyScore, boolean isAlarm, String source, String ruleId) {
        this.deviceId = deviceId;
        this.timestamp = timestamp;
        this.features = features;
        this.rawSensor = rawSensor;
        this.anomalyScore = anomalyScore;
        this.isAlarm = isAlarm;
        this.source = source;
        this.ruleId = ruleId;
    }

    // Getters and Setters
    public String getDeviceId() { return deviceId; }
    public void setDeviceId(String deviceId) { this.deviceId = deviceId; }
    public long getTimestamp() { return timestamp; }
    public void setTimestamp(long timestamp) { this.timestamp = timestamp; }
    public double[] getFeatures() { return features; }
    public void setFeatures(double[] features) { this.features = features; }
    public double[] getRawSensor() { return rawSensor; }
    public void setRawSensor(double[] rawSensor) { this.rawSensor = rawSensor; }
    public double getAnomalyScore() { return anomalyScore; }
    public void setAnomalyScore(double anomalyScore) { this.anomalyScore = anomalyScore; }
    public boolean isAlarm() { return isAlarm; }
    public void setAlarm(boolean alarm) { isAlarm = alarm; }
    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
    public String getRuleId() { return ruleId; }
    public void setRuleId(String ruleId) { this.ruleId = ruleId; }
}
