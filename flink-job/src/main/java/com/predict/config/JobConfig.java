package com.predict.config;

import java.io.Serializable;

/**
 * 作业配置。连接信息全部从环境变量读取（未设置时使用默认值），不要在代码里写密码。
 *
 * Flink on YARN 不会把客户端的环境变量传给 JobManager/TaskManager，需要在提交时显式传入：
 *   flink run -m yarn-cluster \
 *     -Dcontainerized.master.env.MYSQL_PASSWORD=xxx -Dcontainerized.taskmanager.env.MYSQL_PASSWORD=xxx ...
 */
public class JobConfig implements Serializable {

    private static String env(String key, String defaultValue) {
        String value = System.getenv(key);
        return (value == null || value.trim().isEmpty()) ? defaultValue : value.trim();
    }

    // Kafka配置
    public static final String KAFKA_BOOTSTRAP_SERVERS = env("KAFKA_BOOTSTRAP_SERVERS", "master:9092,slave1:9092,slave2:9092");
    public static final String KAFKA_TOPIC = env("KAFKA_TOPIC", "device-sensor");
    public static final String KAFKA_GROUP_ID = "flink-device-group";

    // MySQL配置
    public static final String MYSQL_HOST = env("MYSQL_HOST", "master");
    public static final String MYSQL_URL = "jdbc:mysql://" + MYSQL_HOST + ":3306/predictive_maintenance?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true";
    public static final String MYSQL_USER = env("MYSQL_USER", "root");
    public static final String MYSQL_PASSWORD = env("MYSQL_PASSWORD", "");

    // Redis配置
    public static final String REDIS_HOST = env("REDIS_HOST", "slave1");
    public static final int REDIS_PORT = Integer.parseInt(env("REDIS_PORT", "6379"));
    public static final String REDIS_PASSWORD = env("REDIS_PASSWORD", "");

    // HDFS路径（必须与 deploy_model.sh / ModelTrainingJob 使用同一个索引文件）
    public static final String HDFS_NAMENODE = env("HDFS_NAMENODE", "hdfs://master:9000");
    public static final String HDFS_MODEL_BASE = HDFS_NAMENODE + "/models";
    public static final String HDFS_MODEL_INDEX_PATH = HDFS_MODEL_BASE + "/anomaly_current_version.txt";
    public static final String HDFS_CHECKPOINT_PATH = "/flink/checkpoints/";
    public static final String HDFS_SENSOR_OUTPUT_PATH = HDFS_NAMENODE + "/data/history/sensor";

    // 窗口配置 (滑动窗口，30秒长度，10秒滑动步长)。ModelTrainingJob 必须使用相同口径。
    public static final long WINDOW_SIZE_MS = 30000;
    public static final long WINDOW_SLIDE_MS = 10000;

    // 告警阈值
    public static final double ALARM_THRESHOLD = 0.8;

    // 模型热更新检查间隔（毫秒）
    public static final long MODEL_RELOAD_INTERVAL_MS = 60000;

    // CEP 规则阈值
    public static final double CEP_TEMP_RISE_THRESHOLD = 2.0;      // 温度单次上升阈值(°C)
    public static final int CEP_TEMP_RISE_COUNT = 3;               // 连续上升次数
    public static final double CEP_VIBRATION_THRESHOLD = 5.0;      // 振动阈值
    public static final double CEP_CURRENT_THRESHOLD = 3.5;        // 电流阈值
    public static final double CEP_PRESSURE_DROP_THRESHOLD = 10.0; // 压力急降阈值

    // 同一设备同一规则的告警冷却期与告警去重时间桶（毫秒）
    public static final long CEP_ALARM_COOLDOWN_MS = 60000;
    public static final long ALARM_DEDUP_BUCKET_MS = 60000;

    // 数据清洗合法区间。必须与 producer.py 的 LIMITS 保持一致，否则故障注入的数据会被当作非法值丢弃。
    public static final double MIN_TEMPERATURE = 20;
    public static final double MAX_TEMPERATURE = 150;
    public static final double MIN_VIBRATION = 0.1;
    public static final double MAX_VIBRATION = 10;
    public static final double MIN_CURRENT = 0.5;
    public static final double MAX_CURRENT = 5;
    public static final double MIN_PRESSURE = 80;
    public static final double MAX_PRESSURE = 130;

    // Redis key（与后端 RedisKeyUtils 保持一致）
    public static final String REDIS_DEVICE_LATEST_PREFIX = "device:latest:";
    public static final String REDIS_ALARM_LIST_KEY = "alarm:list";
    public static final int REDIS_ALARM_LIST_MAX = 100;
}
