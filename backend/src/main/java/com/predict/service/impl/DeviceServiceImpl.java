package com.predict.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.predict.dto.*;
import com.predict.entity.*;
import com.predict.mapper.*;
import com.predict.service.DeviceService;
import com.predict.utils.RedisKeyUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class DeviceServiceImpl implements DeviceService {

    /** device_info.design_life_days 缺失时的兜底值 */
    static final int DEFAULT_DESIGN_LIFE_DAYS = 1095;
    private static final String ANOMALY_SCORE_FIELD = "anomaly_score";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final DeviceInfoMapper deviceInfoMapper;
    private final AlarmEventMapper alarmEventMapper;
    private final DeviceDailyStatsMapper deviceDailyStatsMapper;
    private final ModelVersionMapper modelVersionMapper;
    private final ModelMetricsMapper modelMetricsMapper;
    private final StringRedisTemplate stringRedisTemplate;

    @Override
    public List<DeviceLatestStatusDTO> getAllDevicesLatestStatus() {
        log.debug("获取所有设备最新状态");
        List<DeviceInfo> allDevices = deviceInfoMapper.selectList(null);
        if (allDevices == null || allDevices.isEmpty()) {
            log.info("没有找到任何设备信息");
            return Collections.emptyList();
        }

        List<String> keys = allDevices.stream()
                .map(d -> RedisKeyUtils.deviceLatestKey(d.getDeviceId()))
                .collect(Collectors.toList());

        // 使用 StringRedisTemplate Pipeline 批量获取（Flink 写入的是纯字符串，非 JSON）
        List<Object> results = stringRedisTemplate.executePipelined((RedisCallback<Object>) connection -> {
            for (String key : keys) {
                connection.hashCommands().hGetAll(key.getBytes());
            }
            return null;
        });

        List<DeviceLatestStatusDTO> list = new ArrayList<>();
        for (int i = 0; i < allDevices.size(); i++) {
            DeviceInfo device = allDevices.get(i);
            @SuppressWarnings("unchecked")
            Map<Object, Object> entries = (Map<Object, Object>) results.get(i);

            DeviceLatestStatusDTO dto = new DeviceLatestStatusDTO();
            dto.setDeviceId(device.getDeviceId());
            if (entries != null && !entries.isEmpty()) {
                dto.setOnline(true);
                dto.setTemperature(toDouble(entries.get("temperature")));
                dto.setVibration(toDouble(entries.get("vibration")));
                dto.setCurrent(toDouble(entries.get("current")));
                dto.setPressure(toDouble(entries.get("pressure")));
                dto.setAnomalyScore(toDouble(entries.get(ANOMALY_SCORE_FIELD)));
                dto.setUpdateTime(toLong(entries.get("update_time")));
            } else {
                // 没有数据就是没有数据：不要用 0 伪装成真实读数
                dto.setOnline(false);
            }
            list.add(dto);
        }
        log.debug("共获取到 {} 条设备状态", list.size());
        return list;
    }

    private static Double toDouble(Object obj) {
        return obj == null ? 0.0 : Double.parseDouble(obj.toString());
    }

    private static Long toLong(Object obj) {
        return obj == null ? 0L : Long.parseLong(obj.toString());
    }

    @Override
    public List<DeviceInfoDTO> getAllDeviceInfo() {
        log.debug("获取所有设备基础信息");
        List<DeviceInfo> devices = deviceInfoMapper.selectList(null);
        if (devices == null || devices.isEmpty()) {
            log.info("没有找到设备信息");
            return Collections.emptyList();
        }
        return devices.stream().map(device -> {
            DeviceInfoDTO dto = new DeviceInfoDTO();
            dto.setDeviceId(device.getDeviceId());
            dto.setDeviceType(device.getDeviceType());
            dto.setInstallDate(device.getInstallDate());
            dto.setLocation(device.getLocation());
            return dto;
        }).collect(Collectors.toList());
    }

    @Override
    public List<Map<String, Object>> getRecentAlarms(int limit) {
        log.debug("获取最近 {} 条告警", limit);
        List<String> alarms = stringRedisTemplate.opsForList().range(RedisKeyUtils.ALARM_LIST_KEY, 0, limit - 1);
        if (alarms == null || alarms.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> result = new ArrayList<>(alarms.size());
        for (String alarm : alarms) {
            try {
                result.add(OBJECT_MAPPER.readValue(alarm, new TypeReference<Map<String, Object>>() {}));
            } catch (Exception e) {
                log.warn("跳过无法解析的告警记录: {}", alarm);
            }
        }
        return result;
    }

    @Override
    public PageResult<DeviceDailyStats> getDeviceHistory(String deviceId, LocalDate startDate, LocalDate endDate,
                                                          Integer pageNum, Integer pageSize) {
        log.debug("查询设备历史数据: deviceId={}, startDate={}, endDate={}, page={}, size={}",
                deviceId, startDate, endDate, pageNum, pageSize);
        if (!StringUtils.hasText(deviceId)) {
            throw new IllegalArgumentException("设备ID不能为空");
        }
        LocalDate start = startDate != null ? startDate : LocalDate.now().minusDays(7);
        LocalDate end = endDate != null ? endDate : LocalDate.now();
        int pageNumFinal = (pageNum == null || pageNum <= 0) ? 1 : pageNum;
        int pageSizeFinal = (pageSize == null || pageSize <= 0) ? 20 : pageSize;

        Page<DeviceDailyStats> page = new Page<>(pageNumFinal, pageSizeFinal);
        LambdaQueryWrapper<DeviceDailyStats> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(DeviceDailyStats::getDeviceId, deviceId)
                .ge(DeviceDailyStats::getStatDate, start)
                .le(DeviceDailyStats::getStatDate, end)
                .orderByAsc(DeviceDailyStats::getStatDate);
        Page<DeviceDailyStats> result = deviceDailyStatsMapper.selectPage(page, wrapper);
        log.debug("查询到 {} 条记录，总记录数 {}", result.getRecords().size(), result.getTotal());
        return new PageResult<>(result.getTotal(), result.getRecords(), pageNumFinal, pageSizeFinal);
    }

    @Override
    public DeviceRULResultDTO getDeviceRUL(String deviceId) {
        if (!StringUtils.hasText(deviceId)) {
            throw new IllegalArgumentException("设备ID不能为空");
        }
        DeviceInfo device = deviceInfoMapper.selectById(deviceId);
        if (device == null) {
            throw new IllegalArgumentException("设备不存在: " + deviceId);
        }
        String anomalyScoreStr = (String) stringRedisTemplate.opsForHash()
                .get(RedisKeyUtils.deviceLatestKey(deviceId), ANOMALY_SCORE_FIELD);
        return buildRulResult(device, LocalDate.now(), parseScore(anomalyScoreStr));
    }

    @Override
    public List<DeviceRULResultDTO> getAllDevicesRUL() {
        List<DeviceInfo> devices = deviceInfoMapper.selectList(null);
        if (devices == null || devices.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> keys = devices.stream()
                .map(d -> RedisKeyUtils.deviceLatestKey(d.getDeviceId()))
                .collect(Collectors.toList());
        // 一次 pipeline 读出所有设备的 anomaly_score，避免前端 N+1 请求
        List<Object> scores = stringRedisTemplate.executePipelined((RedisCallback<Object>) connection -> {
            byte[] field = ANOMALY_SCORE_FIELD.getBytes(StandardCharsets.UTF_8);
            for (String key : keys) {
                connection.hashCommands().hGet(key.getBytes(), field);
            }
            return null;
        });

        LocalDate today = LocalDate.now();
        List<DeviceRULResultDTO> list = new ArrayList<>(devices.size());
        for (int i = 0; i < devices.size(); i++) {
            Object score = scores.get(i);
            list.add(buildRulResult(devices.get(i), today, parseScore(score == null ? null : score.toString())));
        }
        return list;
    }

    private static double parseScore(String anomalyScoreStr) {
        if (anomalyScoreStr == null || anomalyScoreStr.isEmpty()) {
            return 0.0;
        }
        try {
            return Double.parseDouble(anomalyScoreStr);
        } catch (NumberFormatException e) {
            return 0.0;
        }
    }

    /**
     * 实时 RUL 为规则计算（不是模型）：
     *   predictedRul = design_life_days - daysInService，异常分数 >= 0.8 时按 (1 - score) 折减。
     * GBDT 模型只做离线评估（见 ModelTrainingJob.trainRulModel）。
     */
    static DeviceRULResultDTO buildRulResult(DeviceInfo device, LocalDate today, double anomalyScore) {
        long daysInService = Math.max(0, ChronoUnit.DAYS.between(device.getInstallDate(), today));
        int designLife = (device.getDesignLifeDays() != null && device.getDesignLifeDays() > 0)
                ? device.getDesignLifeDays() : DEFAULT_DESIGN_LIFE_DAYS;

        int predictedRul = (int) (designLife - daysInService);
        if (anomalyScore >= 0.8) {
            predictedRul = (int) (predictedRul * (1 - anomalyScore));
        }
        predictedRul = Math.max(0, predictedRul);

        String healthLevel;
        if (anomalyScore >= 0.8 || predictedRul < 30) healthLevel = "危险";
        else if (anomalyScore > 0.5 || predictedRul < 90) healthLevel = "注意";
        else healthLevel = "健康";

        DeviceRULResultDTO result = new DeviceRULResultDTO();
        result.setDeviceId(device.getDeviceId());
        result.setDaysInService((int) daysInService);
        result.setPredictedRul(predictedRul);
        result.setHealthLevel(healthLevel);
        return result;
    }

    @Override
    public List<AlarmStatsDTO> getAlarmStatsByDevice(Integer days) {
        int range = (days == null || days <= 0) ? 7 : days;
        log.debug("获取最近 {} 天的告警统计", range);
        LocalDateTime startTime = LocalDateTime.now().minusDays(range);
        List<AlarmStatsDTO> result = alarmEventMapper.getAlarmStatsByDevice(startTime);
        log.debug("共获取到 {} 条设备告警统计", result.size());
        return result;
    }

    @Override
    public ModelVersionDTO getCurrentModelVersion(String modelType) {
        log.debug("查询当前激活的模型版本: modelType={}", modelType);
        ModelVersion entity = modelVersionMapper.selectActiveModelByType(modelType);
        if (entity == null) {
            log.info("未找到激活的模型版本: modelType={}", modelType);
            return null;
        }
        return convertToDTO(entity);
    }

    @Override
    public List<ModelVersionDTO> getModelVersionHistory() {
        log.debug("查询模型版本历史");
        List<ModelVersion> entities = modelVersionMapper.selectLatestVersions();
        if (entities == null || entities.isEmpty()) {
            log.info("没有模型版本记录");
            return Collections.emptyList();
        }
        return entities.stream().map(this::convertToDTO).collect(Collectors.toList());
    }

    private ModelVersionDTO convertToDTO(ModelVersion entity) {
        ModelVersionDTO dto = new ModelVersionDTO();
        dto.setModelId(entity.getModelId());
        dto.setModelType(entity.getModelType());
        dto.setVersion(entity.getVersion());
        dto.setHdfsPath(entity.getHdfsPath());
        dto.setCreateTime(entity.getCreateTime());
        dto.setIsActive(entity.getIsActive() != null && entity.getIsActive() == 1);
        return dto;
    }

    @Override
    public ModelMetrics getLatestModelMetrics(Integer modelId) {
        log.debug("查询模型最新指标: modelId={}", modelId);
        ModelMetrics metrics = modelMetricsMapper.selectLatestByModelId(modelId);
        if (metrics == null) {
            log.info("未找到模型指标: modelId={}", modelId);
        }
        return metrics;
    }

    @Override
    public List<ModelMetrics> getModelMetricsHistory(Integer modelId) {
        log.debug("查询模型历史指标: modelId={}", modelId);
        return modelMetricsMapper.selectByModelId(modelId);
    }
}
