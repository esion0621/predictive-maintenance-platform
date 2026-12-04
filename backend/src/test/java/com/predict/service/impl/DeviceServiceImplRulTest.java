package com.predict.service.impl;

import com.predict.dto.DeviceRULResultDTO;
import com.predict.entity.DeviceInfo;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 规则计算 RUL 的边界：新设备 / 接近设计寿命 / 超期 / 异常折减 / 缺省设计寿命。 */
class DeviceServiceImplRulTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 4);

    private static DeviceInfo device(int daysInService, Integer designLifeDays) {
        DeviceInfo d = new DeviceInfo();
        d.setDeviceId("device_001");
        d.setInstallDate(TODAY.minusDays(daysInService));
        d.setDesignLifeDays(designLifeDays);
        return d;
    }

    @Test
    void newDeviceIsHealthy() {
        DeviceRULResultDTO r = DeviceServiceImpl.buildRulResult(device(100, 1095), TODAY, 0.0);
        assertEquals(995, r.getPredictedRul());
        assertEquals(100, r.getDaysInService());
        assertEquals("健康", r.getHealthLevel());
    }

    @Test
    void approachingDesignLifeIsCaution() {
        DeviceRULResultDTO r = DeviceServiceImpl.buildRulResult(device(1050, 1095), TODAY, 0.0);
        assertEquals(45, r.getPredictedRul());
        assertEquals("注意", r.getHealthLevel());
    }

    @Test
    void pastDesignLifeIsDangerAndNeverNegative() {
        DeviceRULResultDTO r = DeviceServiceImpl.buildRulResult(device(1200, 1095), TODAY, 0.0);
        assertEquals(0, r.getPredictedRul());
        assertEquals("危险", r.getHealthLevel());
    }

    @Test
    void highAnomalyScoreReducesRul() {
        double base = 1095 - 500;
        DeviceRULResultDTO r = DeviceServiceImpl.buildRulResult(device(500, 1095), TODAY, 0.9);
        assertEquals((int) (base * (1 - 0.9)), r.getPredictedRul());
        assertEquals("危险", r.getHealthLevel());
    }

    @Test
    void differentDesignLivesGiveDifferentRul() {
        // 同样服役 800 天：Pump(730) 已超期，Motor(1820) 仍有余量
        assertEquals(0, DeviceServiceImpl.buildRulResult(device(800, 730), TODAY, 0.0).getPredictedRul());
        assertEquals(1020, DeviceServiceImpl.buildRulResult(device(800, 1820), TODAY, 0.0).getPredictedRul());
    }

    @Test
    void missingDesignLifeFallsBackToDefault() {
        assertEquals(DeviceServiceImpl.DEFAULT_DESIGN_LIFE_DAYS - 10,
                DeviceServiceImpl.buildRulResult(device(10, null), TODAY, 0.0).getPredictedRul());
    }
}
