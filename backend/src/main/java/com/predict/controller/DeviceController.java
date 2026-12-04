package com.predict.controller;

import com.predict.dto.*;
import com.predict.entity.DeviceDailyStats;
import com.predict.entity.ModelMetrics;
import com.predict.service.DeviceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 统一返回 ApiResponse；HTTP 状态码由 ApiResponseStatusAdvice 设为与 code 一致。
 */
@Slf4j
@RestController
@RequestMapping("/devices")
@RequiredArgsConstructor
public class DeviceController {

    private final DeviceService deviceService;

    @GetMapping("/latest")
    public ApiResponse<List<DeviceLatestStatusDTO>> getDevicesLatest() {
        log.debug("收到请求: GET /devices/latest");
        try {
            return ApiResponse.success(deviceService.getAllDevicesLatestStatus());
        } catch (Exception e) {
            log.error("获取设备最新状态失败", e);
            return ApiResponse.error("获取设备最新状态失败: " + e.getMessage());
        }
    }

    @GetMapping("/info")
    public ApiResponse<List<DeviceInfoDTO>> getDeviceInfo() {
        log.debug("收到请求: GET /devices/info");
        try {
            return ApiResponse.success(deviceService.getAllDeviceInfo());
        } catch (Exception e) {
            log.error("获取设备信息失败", e);
            return ApiResponse.error("获取设备信息失败: " + e.getMessage());
        }
    }

    @GetMapping("/alarms")
    public ApiResponse<List<Map<String, Object>>> getRecentAlarms(@RequestParam(defaultValue = "10") int limit) {
        log.debug("收到请求: GET /devices/alarms?limit={}", limit);
        try {
            if (limit > 100) limit = 100;
            return ApiResponse.success(deviceService.getRecentAlarms(limit));
        } catch (Exception e) {
            log.error("获取告警列表失败", e);
            return ApiResponse.error("获取告警列表失败: " + e.getMessage());
        }
    }

    @GetMapping("/{id}/history")
    public ApiResponse<PageResult<DeviceDailyStats>> getDeviceHistory(
            @PathVariable("id") String deviceId,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate endDate,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        log.debug("收到请求: GET /devices/{}/history, startDate={}, endDate={}, page={}, size={}",
                deviceId, startDate, endDate, pageNum, pageSize);
        try {
            return ApiResponse.success(deviceService.getDeviceHistory(deviceId, startDate, endDate, pageNum, pageSize));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        } catch (Exception e) {
            log.error("获取设备历史数据失败", e);
            return ApiResponse.error("获取设备历史数据失败: " + e.getMessage());
        }
    }

    /** 单设备剩余寿命 */
    @GetMapping("/{id}/rul")
    public ApiResponse<DeviceRULResultDTO> getDeviceRUL(@PathVariable("id") String deviceId) {
        log.debug("收到请求: GET /devices/{}/rul", deviceId);
        try {
            return ApiResponse.success(deviceService.getDeviceRUL(deviceId));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        } catch (Exception e) {
            log.error("获取设备RUL失败", e);
            return ApiResponse.error("获取设备RUL失败: " + e.getMessage());
        }
    }

    /** 批量：所有设备的剩余寿命（一次 pipeline 读取，替代前端逐台请求） */
    @GetMapping("/rul")
    public ApiResponse<List<DeviceRULResultDTO>> getAllDevicesRUL() {
        log.debug("收到请求: GET /devices/rul");
        try {
            return ApiResponse.success(deviceService.getAllDevicesRUL());
        } catch (Exception e) {
            log.error("批量获取设备RUL失败", e);
            return ApiResponse.error("批量获取设备RUL失败: " + e.getMessage());
        }
    }

    @GetMapping("/reports/alarm-stats")
    public ApiResponse<List<AlarmStatsDTO>> getAlarmStats(@RequestParam(defaultValue = "7") Integer days) {
        log.debug("收到请求: GET /devices/reports/alarm-stats?days={}", days);
        try {
            return ApiResponse.success(deviceService.getAlarmStatsByDevice(days));
        } catch (Exception e) {
            log.error("获取告警统计失败", e);
            return ApiResponse.error("获取告警统计失败: " + e.getMessage());
        }
    }

    @GetMapping("/models/version")
    public ApiResponse<ModelVersionDTO> getCurrentModelVersion(@RequestParam(defaultValue = "anomaly") String modelType) {
        log.debug("收到请求: GET /devices/models/version?modelType={}", modelType);
        try {
            ModelVersionDTO data = deviceService.getCurrentModelVersion(modelType);
            if (data == null) {
                return ApiResponse.error(404, "未找到当前激活的模型版本");
            }
            return ApiResponse.success(data);
        } catch (Exception e) {
            log.error("获取模型版本失败", e);
            return ApiResponse.error("获取模型版本失败: " + e.getMessage());
        }
    }

    @GetMapping("/models/versions")
    public ApiResponse<List<ModelVersionDTO>> getModelVersionHistory() {
        log.debug("收到请求: GET /devices/models/versions");
        try {
            return ApiResponse.success(deviceService.getModelVersionHistory());
        } catch (Exception e) {
            log.error("获取模型版本历史失败", e);
            return ApiResponse.error("获取模型版本历史失败: " + e.getMessage());
        }
    }

    // ========== model_metrics 相关接口 ==========
    @GetMapping("/models/{modelId}/metrics/latest")
    public ApiResponse<ModelMetrics> getLatestModelMetrics(@PathVariable Integer modelId) {
        log.debug("收到请求: GET /devices/models/{}/metrics/latest", modelId);
        try {
            ModelMetrics data = deviceService.getLatestModelMetrics(modelId);
            if (data == null) {
                return ApiResponse.error(404, "未找到该模型的指标数据");
            }
            return ApiResponse.success(data);
        } catch (Exception e) {
            log.error("获取模型最新指标失败", e);
            return ApiResponse.error("获取失败: " + e.getMessage());
        }
    }

    @GetMapping("/models/{modelId}/metrics/history")
    public ApiResponse<List<ModelMetrics>> getModelMetricsHistory(@PathVariable Integer modelId) {
        log.debug("收到请求: GET /devices/models/{}/metrics/history", modelId);
        try {
            return ApiResponse.success(deviceService.getModelMetricsHistory(modelId));
        } catch (Exception e) {
            log.error("获取模型历史指标失败", e);
            return ApiResponse.error("获取失败: " + e.getMessage());
        }
    }
}
