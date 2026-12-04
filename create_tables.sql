-- 创建数据库
CREATE DATABASE IF NOT EXISTS predictive_maintenance;
USE predictive_maintenance;

-- 设备维度表
CREATE TABLE IF NOT EXISTS device_info (
    device_id VARCHAR(20) PRIMARY KEY,
    device_type VARCHAR(50) NOT NULL,
    install_date DATE NOT NULL,
    location VARCHAR(100),
    -- 设计寿命（天），按设备类型给定；RUL = design_life_days - 已服役天数
    design_life_days INT NOT NULL DEFAULT 1095
);

-- 告警事件表
CREATE TABLE IF NOT EXISTS alarm_event (
    alarm_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    device_id VARCHAR(20) NOT NULL,
    alarm_time DATETIME NOT NULL,
    anomaly_score DECIMAL(5,4) NOT NULL,
    feature_values JSON,
    source VARCHAR(10) DEFAULT 'MODEL',
    rule_id VARCHAR(10) DEFAULT NULL,
    is_handled TINYINT DEFAULT 0,
    -- 去重指纹：设备 + 来源/规则 + 时间桶(分钟)。Flink MySQLSink 按 ON DUPLICATE KEY UPDATE 累加 alarm_count
    fingerprint VARCHAR(80) NOT NULL,
    alarm_count INT NOT NULL DEFAULT 1,
    UNIQUE KEY uk_fingerprint (fingerprint),
    INDEX idx_device_time (device_id, alarm_time),
    -- 按 alarm_time 范围查询 / 按 source 统计
    INDEX idx_alarm_time (alarm_time),
    INDEX idx_alarm_source_time (source, alarm_time)
);

-- 模型版本表
CREATE TABLE IF NOT EXISTS model_version (
    model_id INT AUTO_INCREMENT PRIMARY KEY,
    model_type VARCHAR(20) NOT NULL, -- 'anomaly' or 'rul'
    version VARCHAR(50) NOT NULL,
    hdfs_path VARCHAR(255) NOT NULL,
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP,
    is_active TINYINT DEFAULT 0,
    UNIQUE KEY uniq_version_type (version, model_type)
);

-- 模型指标表
CREATE TABLE IF NOT EXISTS model_metrics (
    metric_id INT AUTO_INCREMENT PRIMARY KEY,
    model_id INT NOT NULL,
    rmse DECIMAL(10,6),
    accuracy DECIMAL(5,4),
    -- anomaly 模型：异常类(label=1) F1；rul 模型：0
    f1_score DECIMAL(5,4),
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (model_id) REFERENCES model_version(model_id)
);

-- 设备每日统计表
CREATE TABLE IF NOT EXISTS device_daily_stats (
    stat_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    device_id VARCHAR(20) NOT NULL,
    stat_date DATE NOT NULL,
    avg_temp DECIMAL(6,2),
    max_vibration DECIMAL(6,2),
    avg_current DECIMAL(6,2),
    avg_pressure DECIMAL(8,2),
    UNIQUE KEY uniq_device_date (device_id, stat_date)
);

-- 每日统计的中转表：DailyStatsJob 先写这里，再在一个事务内"删当天 + 搬入" device_daily_stats
CREATE TABLE IF NOT EXISTS device_daily_stats_staging (
    device_id VARCHAR(20) NOT NULL,
    stat_date DATE NOT NULL,
    avg_temp DECIMAL(6,2),
    max_vibration DECIMAL(6,2),
    avg_current DECIMAL(6,2),
    avg_pressure DECIMAL(8,2)
);

-- ============================================================================
-- 以下为需要 MySQL 8.0.13+ 的约束（函数索引）：保证每个 model_type 只有一行 is_active = 1。
-- MySQL 5.7 请跳过本条语句，依赖 ModelTrainingJob / register_model.py 的事务保证。
-- ============================================================================
CREATE UNIQUE INDEX uk_active_type ON model_version ((CASE WHEN is_active = 1 THEN model_type END));

-- ============================================================================
-- 已有库升级脚本（在本次修改之前建好的库，按顺序执行一次；新库可忽略）
-- ----------------------------------------------------------------------------
-- ALTER TABLE device_info ADD COLUMN design_life_days INT NOT NULL DEFAULT 1095;
-- UPDATE device_info SET design_life_days = CASE device_type
--     WHEN 'Pump' THEN 730 WHEN 'Compressor' THEN 1095 WHEN 'Fan' THEN 1460 WHEN 'Motor' THEN 1820 ELSE 1095 END;
-- ALTER TABLE alarm_event ADD COLUMN alarm_count INT NOT NULL DEFAULT 1;
-- ALTER TABLE alarm_event ADD COLUMN fingerprint VARCHAR(80) NOT NULL DEFAULT '';
-- UPDATE alarm_event SET fingerprint = CONCAT(device_id, ':', source, ':', IFNULL(rule_id, ''), ':', FLOOR(UNIX_TIMESTAMP(alarm_time) / 60), ':', alarm_id);
-- ALTER TABLE alarm_event MODIFY COLUMN fingerprint VARCHAR(80) NOT NULL;
-- ALTER TABLE alarm_event ADD UNIQUE KEY uk_fingerprint (fingerprint);
-- ALTER TABLE alarm_event ADD INDEX idx_alarm_time (alarm_time), ADD INDEX idx_alarm_source_time (source, alarm_time);
-- CREATE TABLE IF NOT EXISTS device_daily_stats_staging (...同上...);
-- CREATE UNIQUE INDEX uk_active_type ON model_version ((CASE WHEN is_active = 1 THEN model_type END));
-- ============================================================================
