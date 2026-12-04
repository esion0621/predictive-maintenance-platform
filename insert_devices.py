#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
初始化设备信息：生成 100 台设备写入 MySQL device_info。
- install_date 过去 1~3 年
- design_life_days 按设备类型给定（后端 RUL = 设计寿命 - 已服役天数，见 DeviceServiceImpl）
连接信息从环境变量读取：MYSQL_HOST / MYSQL_USER / MYSQL_PASSWORD
"""

import os
import random
import pymysql
from datetime import date, timedelta


def env(key, default=''):
    value = os.environ.get(key, '').strip()
    return value if value else default


conn = pymysql.connect(
    host=env('MYSQL_HOST', 'master'),
    user=env('MYSQL_USER', 'root'),
    password=env('MYSQL_PASSWORD'),
    database='predictive_maintenance'
)

cursor = conn.cursor()

# 各类设备的设计寿命（天）
DESIGN_LIFE_DAYS = {
    'Pump': 730,
    'Compressor': 1095,
    'Fan': 1460,
    'Motor': 1820,
}

# 生成100台设备
devices = []
locations = ['Workshop_A', 'Workshop_B', 'Storage_C']

for i in range(1, 101):
    device_id = f'device_{i:03d}'
    device_type = random.choice(list(DESIGN_LIFE_DAYS.keys()))
    # 安装日期：过去1-3年之间
    install_date = date.today() - timedelta(days=random.randint(365, 1095))
    location = random.choice(locations)
    devices.append((device_id, device_type, install_date, location, DESIGN_LIFE_DAYS[device_type]))

# 插入数据（重复执行时更新，不报主键冲突）
insert_sql = """
    INSERT INTO device_info (device_id, device_type, install_date, location, design_life_days)
    VALUES (%s, %s, %s, %s, %s)
    ON DUPLICATE KEY UPDATE device_type = VALUES(device_type), install_date = VALUES(install_date),
                              location = VALUES(location), design_life_days = VALUES(design_life_days)
"""
cursor.executemany(insert_sql, devices)
conn.commit()

print(f"写入 {len(devices)} 条设备信息成功。")

cursor.close()
conn.close()
