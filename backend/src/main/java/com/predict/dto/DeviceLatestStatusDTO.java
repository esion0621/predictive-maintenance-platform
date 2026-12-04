package com.predict.dto;

import lombok.Data;

@Data
public class DeviceLatestStatusDTO {
    private String deviceId;
    private Double temperature;
    private Double vibration;
    private Double current;
    private Double pressure;
    private Double anomalyScore;
    private Long updateTime;
    /** Redis 中是否有该设备的数据；false 时其余字段为 null，前端应显示"离线/暂无数据" */
    private Boolean online;
}
