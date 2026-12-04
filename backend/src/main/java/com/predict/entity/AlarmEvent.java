package com.predict.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("alarm_event")
public class AlarmEvent {
    @TableId
    private Long alarmId;
    private String deviceId;
    private LocalDateTime alarmTime;
    private Double anomalyScore;
    private String featureValues;
    private String source;
    private String ruleId;
    private Integer isHandled;
    /** 去重指纹：设备 + 来源/规则 + 时间桶 */
    private String fingerprint;
    /** 同一指纹的命中次数 */
    private Integer alarmCount;
}

