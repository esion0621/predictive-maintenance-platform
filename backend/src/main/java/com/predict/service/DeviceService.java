package com.predict.service;

import com.predict.dto.*;
import com.predict.entity.DeviceDailyStats;
import com.predict.entity.ModelMetrics;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

public interface DeviceService {

    /** 所有设备最新状态；Redis 无数据的设备 online=false，字段为 null */
    List<DeviceLatestStatusDTO> getAllDevicesLatestStatus();

    List<DeviceInfoDTO> getAllDeviceInfo();

    /** 最近告警（已解析为对象，而不是 Redis 中的原始 JSON 字符串） */
    List<Map<String, Object>> getRecentAlarms(int limit);

    PageResult<DeviceDailyStats> getDeviceHistory(String deviceId, LocalDate startDate, LocalDate endDate,
                                                  Integer pageNum, Integer pageSize);

    /** 单设备剩余寿命（规则计算：设计寿命 - 已服役天数 - 异常折减） */
    DeviceRULResultDTO getDeviceRUL(String deviceId);

    /** 批量：一次 pipeline 读取所有设备的 anomaly_score 并计算 RUL */
    List<DeviceRULResultDTO> getAllDevicesRUL();

    List<AlarmStatsDTO> getAlarmStatsByDevice(Integer days);

    ModelVersionDTO getCurrentModelVersion(String modelType);

    List<ModelVersionDTO> getModelVersionHistory();

    ModelMetrics getLatestModelMetrics(Integer modelId);

    List<ModelMetrics> getModelMetricsHistory(Integer modelId);
}
