#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
初始模型训练脚本（状态机 + 故障驱动标签版）
用途：在集群刚搭好、HDFS 还没有历史数据时，用一个可用的模型把 Flink 作业跑起来。
之后的模型迭代走 Spark ModelTrainingJob（真实 HDFS 数据 + 同口径窗口特征）。

- 复用 device_simulator.DeviceState 生成训练数据
- 标签由故障注入标记 is_abnormal 驱动（ground truth），窗口内 ≥30% 异常点则标记为异常窗口
- 特征口径与 Flink FeatureExtractor 一致（30s 窗口 / 10s 滑动）
- 训练/测试按"每台设备内的时间"切分：前 80% 时间段训练，后 20% 测试，避免重叠窗口泄漏
- class_weight='balanced' 自动平衡样本
- 导出 JSON（含 StandardScaler 的 mean/scale），供 Flink RandomForestModel 加载

连接信息从环境变量读取：MYSQL_HOST / MYSQL_USER / MYSQL_PASSWORD
"""

import json
import os
import random
import numpy as np
from datetime import datetime
from sklearn.ensemble import RandomForestClassifier
from sklearn.preprocessing import StandardScaler
from sklearn.metrics import classification_report
import pymysql

from device_simulator import DeviceState


def env(key, default=''):
    value = os.environ.get(key, '').strip()
    return value if value else default


# ==================== 配置 ====================
MYSQL_CONFIG = {
    'host': env('MYSQL_HOST', 'master'),
    'user': env('MYSQL_USER', 'root'),
    'password': env('MYSQL_PASSWORD'),
    'database': 'predictive_maintenance'
}
OUTPUT_DIR = env('MODEL_OUTPUT_DIR', '/home/hadoop/tmp')
MODEL_TYPE = 'anomaly'
WINDOW_SIZE_SEC = 30       # 与 flink-job JobConfig.WINDOW_SIZE_MS 一致
WINDOW_SLIDE_SEC = 10      # 与 flink-job JobConfig.WINDOW_SLIDE_MS 一致
DAYS_BACK = 7
ABNORMAL_WINDOW_RATIO = 0.3  # 窗口内异常点占比阈值（与 ModelTrainingJob 一致）
TRAIN_RATIO = 0.8            # 每台设备前 80% 时间段做训练，后 20% 做测试
# =============================================

random.seed(42)
np.random.seed(42)


# ==================== 数据生成与特征提取 ====================

def get_devices():
    conn = pymysql.connect(**MYSQL_CONFIG)
    cursor = conn.cursor()
    cursor.execute("SELECT device_id, install_date FROM device_info")
    devices = cursor.fetchall()
    cursor.close()
    conn.close()
    return devices


def generate_raw_ts(device_id, install_date, duration_seconds):
    """
    使用状态机生成原始时间序列（每秒一个点）
    返回: list of (temp, vib, curr, pres, is_abnormal)
    """
    state = DeviceState(device_id, install_date)
    ts_data = []
    for _ in range(duration_seconds):
        temp, vib, curr, pres = state.generate()
        ts_data.append((temp, vib, curr, pres, state.is_abnormal))
    return ts_data


def extract_window_features_and_labels(ts_data):
    """
    从原始时间序列中提取滑动窗口特征 + 故障驱动标签
    窗口内 ≥30% 的点标记为异常，则窗口标签为 1
    """
    features = []
    labels = []
    for start in range(0, len(ts_data) - WINDOW_SIZE_SEC + 1, WINDOW_SLIDE_SEC):
        window = ts_data[start:start + WINDOW_SIZE_SEC]
        temps = [p[0] for p in window]
        vibs = [p[1] for p in window]
        currents = [p[2] for p in window]
        pressures = [p[3] for p in window]
        abnormal_flags = [p[4] for p in window]

        avg_temp = np.mean(temps)
        max_vib = np.max(vibs)
        curr_var = np.var(currents)  # 总体方差，与 Flink/Spark 的 var_pop 一致
        press_change_rate = pressures[-1] - pressures[0]

        # 故障驱动标签：窗口内异常点占比 ≥ 阈值
        abnormal_ratio = sum(abnormal_flags) / len(abnormal_flags)
        window_label = 1 if abnormal_ratio >= ABNORMAL_WINDOW_RATIO else 0

        features.append([avg_temp, max_vib, curr_var, press_change_rate])
        labels.append(window_label)
    return features, labels


def generate_all_data(devices, days_back):
    """逐设备生成特征和标签；返回 (train_X, train_y, test_X, test_y)，按设备内时间切分"""
    total_seconds = days_back * 24 * 3600
    X_train, y_train, X_test, y_test = [], [], [], []
    for device_id, install_date in devices:
        print(f"处理设备 {device_id}...")
        raw_ts = generate_raw_ts(device_id, install_date, total_seconds)
        feats, labs = extract_window_features_and_labels(raw_ts)
        split = int(len(feats) * TRAIN_RATIO)
        X_train.extend(feats[:split])
        y_train.extend(labs[:split])
        X_test.extend(feats[split:])
        y_test.extend(labs[split:])
    return X_train, y_train, X_test, y_test


# ==================== 模型导出 ====================

def export_model_to_json(model, scaler, output_path):
    model_data = {
        'model_type': 'random_forest',
        'n_features': model.n_features_in_,
        'classes': model.classes_.tolist(),
        'scaler': {
            'mean': scaler.mean_.tolist(),
            'scale': scaler.scale_.tolist()
        },
        'trees': []
    }

    for tree in model.estimators_:
        tree_obj = tree.tree_
        tree_data = {
            'feature': tree_obj.feature.tolist(),
            'threshold': tree_obj.threshold.tolist(),
            'children_left': tree_obj.children_left.tolist(),
            'children_right': tree_obj.children_right.tolist(),
            'value': [tree_obj.value[i][0].tolist() for i in range(tree_obj.node_count)]
        }
        model_data['trees'].append(tree_data)

    with open(output_path, 'w') as f:
        json.dump(model_data, f, indent=2)


# ==================== 主流程 ====================

def main():
    print("开始初始化模型训练（状态机 + 故障驱动标签版）...")
    devices = get_devices()
    print(f"从MySQL读取到 {len(devices)} 台设备")

    X_train, y_train, X_test, y_test = generate_all_data(devices, DAYS_BACK)
    X_train = np.array(X_train, dtype=np.float32)
    y_train = np.array(y_train, dtype=np.int32)
    X_test = np.array(X_test, dtype=np.float32)
    y_test = np.array(y_test, dtype=np.int32)
    print(f"训练窗口样本数: {X_train.shape[0]}, 测试窗口样本数: {X_test.shape[0]}, 训练集异常比例: {y_train.mean():.2%}")

    if y_train.mean() < 0.01:
        print("警告: 异常样本比例过低 (<1%)，模型可能无法有效学习异常模式")

    # 标准化（scaler 随模型一起导出，Flink 推理时用同一份 mean/scale）
    scaler = StandardScaler()
    X_train_scaled = scaler.fit_transform(X_train)
    X_test_scaled = scaler.transform(X_test)

    # 训练随机森林（class_weight='balanced' 自动平衡样本）
    print("训练随机森林模型 (n_estimators=50, max_depth=12, class_weight=balanced)...")
    model = RandomForestClassifier(
        n_estimators=50,
        max_depth=12,
        min_samples_leaf=5,
        class_weight='balanced',
        random_state=42,
        n_jobs=1
    )
    model.fit(X_train_scaled, y_train)
    print("训练完成")

    # 验证指标
    y_pred = model.predict(X_test_scaled)
    report = classification_report(y_test, y_pred, target_names=['正常', '异常'], digits=4, output_dict=True)
    print("\n===== 分类报告 =====")
    print(classification_report(y_test, y_pred, target_names=['正常', '异常'], digits=4))

    # 提取关键指标
    accuracy = report['accuracy']
    f1_anomaly = report['异常']['f1-score']
    precision_anomaly = report['异常']['precision']
    recall_anomaly = report['异常']['recall']

    # 保存模型
    timestamp = datetime.now().strftime("%Y%m%d_%H%M%S")
    model_filename = f"{MODEL_TYPE}_model_{timestamp}.json"
    model_path = os.path.join(OUTPUT_DIR, model_filename)
    os.makedirs(OUTPUT_DIR, exist_ok=True)
    export_model_to_json(model, scaler, model_path)
    print(f"模型已保存至: {model_path}")

    # 生成描述文件（register_model.py 读取）
    description = {
        'version': timestamp,
        'model_type': MODEL_TYPE,
        'created_at': datetime.now().isoformat(),
        'hdfs_path': f"/models/anomaly/{model_filename}",
        'local_path': model_path,
        'training_samples': int(X_train.shape[0]),
        'abnormal_ratio': float(y_train.mean()),
        'n_estimators': 50,
        'max_depth': 12,
        'class_weight': 'balanced',
        'feature_names': ['avg_temperature', 'max_vibration', 'current_variance', 'pressure_change_rate'],
        'metrics': {
            'accuracy': float(accuracy),
            'f1_score': float(f1_anomaly),          # 异常类 F1，与 ModelTrainingJob 的发布判据同口径
            'precision': float(precision_anomaly),
            'recall': float(recall_anomaly)
        }
    }
    desc_path = os.path.join(OUTPUT_DIR, f"{MODEL_TYPE}_model_description_{timestamp}.json")
    with open(desc_path, 'w') as f:
        json.dump(description, f, indent=2)
    print(f"模型描述文件已保存至: {desc_path}")


if __name__ == '__main__':
    main()
