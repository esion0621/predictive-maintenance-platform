package com.predict.dto;

import lombok.Data;

@Data
public class DeviceRULResultDTO {
    private String deviceId;
    private Integer daysInService;
    private Integer predictedRul;
    private String healthLevel;
    /** 实时 RUL 的来源：RULE（设计寿命 - 服役天数 - 异常折减），GBT 模型仅做离线评估 */
    private String source = "RULE";
}
