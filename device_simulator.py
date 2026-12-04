#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
设备状态机仿真器（生产者与初始模型训练共用同一份实现，避免训练/线上分布漂移）。

每台设备维护上一条传感器值，按"随机游走 + 均值回归 + 老化漂移"生成数据，
并按概率注入 4 种故障模式（R1/R2/R3/COMBO），`is_abnormal` 记录当前点是否处于故障注入中。
"""

import random
from datetime import datetime

# 健康基线
BASE_TEMP = 45.0
BASE_VIB = 0.5
BASE_CURR = 1.5
BASE_PRES = 100.0

# 限幅范围（必须与 flink-job JobConfig 中的清洗区间一致）
LIMITS = {
    'temperature': (20, 150),
    'vibration': (0.1, 10),
    'current': (0.5, 5),
    'pressure': (80, 130)
}

# 故障注入概率（每台设备每秒）
FAULT_PROB_R1 = 0.01       # 温度连续上升
FAULT_PROB_R2 = 0.01       # 振动+电流双超
FAULT_PROB_R3 = 0.005      # 压力急降
FAULT_PROB_COMBO = 0.005   # 综合故障


class DeviceState:
    """设备状态机：维护传感器上一条值和故障模式"""

    def __init__(self, device_id, install_date):
        self.device_id = device_id
        self.install_date = install_date

        # 上一条传感器值（从健康基线附近初始化）
        days_in_service = (datetime.now().date() - install_date).days
        aging = min(1.0, days_in_service / 365)
        self.prev_temp = BASE_TEMP + aging * random.uniform(0, 10) + random.gauss(0, 2)
        self.prev_vib = BASE_VIB + aging * random.uniform(0, 0.3) + random.gauss(0, 0.05)
        self.prev_curr = BASE_CURR + aging * random.uniform(0, 0.5) + random.gauss(0, 0.1)
        self.prev_pres = BASE_PRES + random.gauss(0, 2)

        # 故障模式
        self.fault_mode = None       # None / 'R1' / 'R2' / 'R3' / 'COMBO'
        self.fault_remaining = 0     # 故障剩余点数
        self.is_abnormal = False     # 当前点是否处于故障注入中（训练标签的真值）

    def _aging_drift(self):
        """老化漂移：设备越老，传感器值越容易偏高"""
        days_in_service = (datetime.now().date() - self.install_date).days
        aging = min(1.0, days_in_service / 365)
        return {
            'temp': aging * 0.01,
            'vib': aging * 0.002,
            'curr': aging * 0.003,
            'pres': 0.0
        }

    def _mean_revert(self, value, baseline, strength=0.02):
        """均值回归力：偏离基线越远，拉回越强"""
        return (baseline - value) * strength

    def _clamp(self, value, key):
        lo, hi = LIMITS[key]
        return min(max(value, lo), hi)

    def generate(self):
        """生成一条传感器数据，返回 (temp, vib, curr, pres)"""
        # 检查是否需要进入故障模式
        if self.fault_mode is None:
            r = random.random()
            if r < FAULT_PROB_R1:
                self.fault_mode = 'R1'
                self.fault_remaining = random.randint(5, 8)
            elif r < FAULT_PROB_R1 + FAULT_PROB_R2:
                self.fault_mode = 'R2'
                self.fault_remaining = random.randint(3, 5)
            elif r < FAULT_PROB_R1 + FAULT_PROB_R2 + FAULT_PROB_R3:
                self.fault_mode = 'R3'
                self.fault_remaining = random.randint(1, 2)
            elif r < FAULT_PROB_R1 + FAULT_PROB_R2 + FAULT_PROB_R3 + FAULT_PROB_COMBO:
                self.fault_mode = 'COMBO'
                self.fault_remaining = random.randint(5, 10)

        self.is_abnormal = self.fault_mode is not None

        if self.fault_mode == 'R1':
            temp, vib, curr, pres = self._generate_r1()
        elif self.fault_mode == 'R2':
            temp, vib, curr, pres = self._generate_r2()
        elif self.fault_mode == 'R3':
            temp, vib, curr, pres = self._generate_r3()
        elif self.fault_mode == 'COMBO':
            temp, vib, curr, pres = self._generate_combo()
        else:
            temp, vib, curr, pres = self._generate_normal()

        # 更新上一条值
        self.prev_temp = temp
        self.prev_vib = vib
        self.prev_curr = curr
        self.prev_pres = pres

        # 故障计数递减
        if self.fault_mode is not None:
            self.fault_remaining -= 1
            if self.fault_remaining <= 0:
                self.fault_mode = None

        return temp, vib, curr, pres

    def _generate_normal(self):
        """正常随机游走 + 均值回归"""
        drift = self._aging_drift()
        temp = self.prev_temp + random.gauss(0, 0.5) + drift['temp'] + self._mean_revert(self.prev_temp, BASE_TEMP, 0.02)
        vib = self.prev_vib + random.gauss(0, 0.02) + drift['vib'] + self._mean_revert(self.prev_vib, BASE_VIB, 0.03)
        curr = self.prev_curr + random.gauss(0, 0.03) + drift['curr'] + self._mean_revert(self.prev_curr, BASE_CURR, 0.03)
        pres = self.prev_pres + random.gauss(0, 0.3) + self._mean_revert(self.prev_pres, BASE_PRES, 0.02)

        return (
            self._clamp(temp, 'temperature'),
            self._clamp(vib, 'vibration'),
            self._clamp(curr, 'current'),
            self._clamp(pres, 'pressure')
        )

    def _generate_r1(self):
        """R1: 温度连续上升（每点 +3~5°C），其他正常微波动"""
        temp = self.prev_temp + random.uniform(3, 5)
        vib = self.prev_vib + random.gauss(0, 0.02)
        curr = self.prev_curr + random.gauss(0, 0.03)
        pres = self.prev_pres + random.gauss(0, 0.3)

        return (
            self._clamp(temp, 'temperature'),
            self._clamp(vib, 'vibration'),
            self._clamp(curr, 'current'),
            self._clamp(pres, 'pressure')
        )

    def _generate_r2(self):
        """R2: 振动+电流双超阈值，其他正常"""
        temp = self.prev_temp + random.gauss(0, 0.5)
        vib = random.uniform(6, 8)
        curr = random.uniform(3.8, 4.5)
        pres = self.prev_pres + random.gauss(0, 0.3)

        return (
            self._clamp(temp, 'temperature'),
            self._clamp(vib, 'vibration'),
            self._clamp(curr, 'current'),
            self._clamp(pres, 'pressure')
        )

    def _generate_r3(self):
        """R3: 压力急降（一次降 15~25），其他正常"""
        temp = self.prev_temp + random.gauss(0, 0.5)
        vib = self.prev_vib + random.gauss(0, 0.02)
        curr = self.prev_curr + random.gauss(0, 0.03)
        pres = self.prev_pres - random.uniform(15, 25)

        return (
            self._clamp(temp, 'temperature'),
            self._clamp(vib, 'vibration'),
            self._clamp(curr, 'current'),
            self._clamp(pres, 'pressure')
        )

    def _generate_combo(self):
        """综合故障：温度上升 + 振动增大 + 电流增大"""
        temp = self.prev_temp + random.uniform(2, 4)
        vib = self.prev_vib + random.uniform(0.3, 0.8)
        curr = self.prev_curr + random.uniform(0.2, 0.5)
        pres = self.prev_pres + random.gauss(0, 1.0)

        return (
            self._clamp(temp, 'temperature'),
            self._clamp(vib, 'vibration'),
            self._clamp(curr, 'current'),
            self._clamp(pres, 'pressure')
        )
