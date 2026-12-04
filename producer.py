#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
传感器数据生产者（状态机 + 故障注入版）
- 每台设备维护状态机，数据点之间有时序关联（随机游走 + 均值回归）
- 按概率注入4种故障模式，确保 CEP 规则可触发
- 每秒每台设备发送1条数据，按 device_id 作为 Kafka key，保证同一设备分区内有序
- 消息携带 is_abnormal（故障注入真值），供 Spark 离线训练打标签

连接信息从环境变量读取：KAFKA_BOOTSTRAP_SERVERS / MYSQL_HOST / MYSQL_USER / MYSQL_PASSWORD
"""

import json
import os
import time
from datetime import datetime
from kafka import KafkaProducer
import pymysql

from device_simulator import DeviceState


def env(key, default=''):
    value = os.environ.get(key, '').strip()
    return value if value else default


# ==================== 配置 ====================
KAFKA_SERVERS = [s.strip() for s in env('KAFKA_BOOTSTRAP_SERVERS', 'master,slave1,slave2').split(',')]
KAFKA_TOPIC = env('KAFKA_TOPIC', 'device-sensor')
MYSQL_CONFIG = {
    'host': env('MYSQL_HOST', 'master'),
    'user': env('MYSQL_USER', 'root'),
    'password': env('MYSQL_PASSWORD'),
    'database': 'predictive_maintenance'
}
# =============================================


def load_devices():
    db = pymysql.connect(**MYSQL_CONFIG)
    cursor = db.cursor()
    cursor.execute("SELECT device_id, install_date FROM device_info")
    devices = cursor.fetchall()
    cursor.close()
    db.close()
    return devices


def build_message(device_id, state, sensor_data, timestamp_ms):
    return {
        'device_id': device_id,
        'timestamp': timestamp_ms,
        **sensor_data,
        'is_abnormal': state.is_abnormal,
    }


def main():
    devices = load_devices()
    if not devices:
        raise SystemExit("device_info 表为空，请先执行 insert_devices.py")

    producer = KafkaProducer(
        bootstrap_servers=KAFKA_SERVERS,
        key_serializer=lambda k: k.encode('utf-8'),
        value_serializer=lambda v: json.dumps(v).encode('utf-8')
    )

    # 初始化每台设备的状态机
    device_states = {}
    for device_id, install_date in devices:
        device_states[device_id] = DeviceState(device_id, install_date)

    print(f"已加载 {len(device_states)} 台设备，开始发送数据...")

    try:
        while True:
            timestamp_ms = int(time.time() * 1000)
            for device_id, state in device_states.items():
                sensor_data = state.generate()
                producer.send(
                    KAFKA_TOPIC,
                    key=device_id,
                    value=build_message(device_id, state, sensor_data, timestamp_ms)
                )
            time.sleep(1)  # 每秒一轮，每台设备1条
    except KeyboardInterrupt:
        print("生产者停止")
    finally:
        producer.flush()
        producer.close()


if __name__ == '__main__':
    main()
