# 工业设备预测维护平台

<img width="1612" height="752" alt="批注 2026-06-13 150045" src="https://github.com/user-attachments/assets/bf1c6a8f-b169-4376-bf5f-0b5f53ca52aa" />

<img width="1618" height="761" alt="批注 2026-06-13 150102" src="https://github.com/user-attachments/assets/99e3c26d-06e4-4ce9-969f-2ed31a05eba0" />

<img width="1622" height="777" alt="批注 2026-06-13 150250" src="https://github.com/user-attachments/assets/c1e0116f-a1e4-4b21-8c42-9b7a37a47a8f" />

<img width="1627" height="775" alt="批注 2026-06-13 150326" src="https://github.com/user-attachments/assets/43419388-ea15-42d9-b42d-b04cf4361103" />

<img width="1628" height="760" alt="批注 2026-06-13 150338" src="https://github.com/user-attachments/assets/aa305eaa-9d4c-457b-afb6-46142045b4b2" />

---

基于 Lambda 架构的工业物联网预测维护系统（学习/演示项目）。平台模拟 100 台设备的传感器数据流，通过 Flink CEP 规则匹配 + 随机森林模型实时检测异常，利用 Spark 离线训练模型并热更新，提供后端 API 与前端可视化界面。

> 本项目运行在**自带的状态机仿真数据**上，用于验证端到端链路与架构设计，不代表真实工业传感器数据上的效果，也不是生产级 SLA。

## 核心特性

- **CEP 与模型双通道告警**：Flink 消费 Kafka 后，CEP 规则（温度连续上升 R1、振动+电流双超 R2、压力急降 R3）与随机森林模型推理**并行**（`union` 合并），两条流独立写入 Redis/MySQL，前端按 `source` 区分 `CEP` / `MODEL`。同一 `(deviceId, ruleId)` 60 秒冷却期内只告警一次；落库按"设备 + 来源/规则 + 分钟桶"指纹去重。
- **模型实时推理**：手写 `KeyedProcessFunction` 的 **30 秒窗口 / 10 秒滑动**提取 4 个特征，随机森林模型每 60 秒**轮询 HDFS 索引文件**做热加载。启动时索引或模型文件不存在会直接失败，不会"静默不推理"。
- **训练/推理同一特征空间**：Spark 离线训练使用与 Flink **完全相同的窗口定义与特征公式**（两端闭区间、窗口末条 − 首条压力、总体方差），训练 Pipeline 中的 `StandardScaler` 随模型一起导出，Flink 推理按同一份 mean/std 标准化。
- **标签来自故障注入真值**：生产者把 `is_abnormal` 写入 Kafka 与 HDFS，训练直接用它打标签（窗口内异常点占比 ≥ 30% 为异常窗口），模型指标不再是用阈值规则自证。
- **状态机模拟数据生成**：`device_simulator.py` 被生产者和初始模型训练共用（随机游走 + 均值回归 + 概率故障注入），避免训练/线上分布漂移。
- **剩余寿命（RUL）**：实时侧为**规则计算**（`设计寿命 − 已服役天数 − 异常折减`，设计寿命按设备类型配置）；Spark 训练的 GBDT 仅作为离线评估产物，不进入实时链路。
- **完整数据服务与可视化**：Spring Boot REST API（HTTP 状态码与业务码一致），React + ECharts 三个页面；无数据时显示"离线 / 暂无数据"，不用随机数或示例值填充。

## 系统架构

- **数据模拟层**：Python 状态机模拟 100 台设备，每秒 1 条，按 `device_id` 作为 Kafka key 保证设备内有序；支持 R1/R2/R3/综合故障注入。
- **消息队列**：Kafka，主题 `device-sensor`，2 分区 2 副本。
- **实时处理层**：Flink 1.15.4 on YARN，并行度 2：Kafka 消费 → 数据清洗 → （CEP 规则检测 ‖ 窗口特征 → 模型推理）→ Redis/MySQL 告警与状态、HDFS Parquet 落盘。
- **离线训练层**：Spark 3.1.3 on YARN：每日统计（`DailyStatsJob`）；每周训练（`ModelTrainingJob`）按设备切分训练/测试、按异常类 F1 决定是否发布，导出 JSON 并更新 HDFS 索引。
- **存储层**：HDFS（原始 Parquet + 模型文件），MySQL（设备信息、告警、统计、模型元数据与指标），Redis（设备实时状态、最近 100 条告警）。
- **服务层**：Spring Boot 3.x，统一 `ApiResponse`。
- **可视化层**：React 18 + Vite + ECharts：实时监控、预测维护、报表分析。

## 技术栈

| 组件 | 技术 | 版本 |
|------|------|------|
| 数据模拟 | Python + kafka-python + pymysql + scikit-learn | 3.8+ |
| 消息队列 | Kafka（本地联调可用 docker-compose） | 3.x |
| 实时计算 | Flink on YARN | 1.15.4 (Java 8+) |
| 离线计算 | Spark on YARN | 3.1.3 (Scala 2.12, Java 8) |
| 存储 | HDFS (Hadoop 3.2.4) + MySQL 8.0.13+ + Redis 5 | |
| 后端 | Spring Boot 3 + MyBatis Plus + RedisTemplate | Java 17 |
| 前端 | React 18 + Vite 5 + ECharts + Axios | Node 18+ |
| 部署 | 三节点虚拟机 (master, slave1, slave2) | Ubuntu 20.04 |

## 项目目录结构

```
.
├── backend/                    # Spring Boot 后端 (Java 17)
│   ├── pom.xml
│   └── src/
│       ├── main/java/com/predict/
│       │   ├── config/         # MybatisPlus, Redis, CORS, ApiResponse 状态码映射
│       │   ├── controller/     # DeviceController (11 个接口)
│       │   ├── dto/ entity/ mapper/ service/ utils/
│       └── test/               # RUL 规则边界、HTTP 状态码映射 单元测试
├── flink-job/                  # Flink 实时作业 (Java, Maven)
│   ├── pom.xml
│   └── src/
│       ├── main/java/com/predict/
│       │   ├── FlinkJob.java   # 主入口：Kafka消费→清洗→(CEP ‖ 特征→推理)→Redis/MySQL/HDFS
│       │   ├── config/JobConfig.java          # 全部配置项（环境变量可覆盖）
│       │   ├── pojo/             # SensorData, FeatureWindow, AnomalyResult
│       │   ├── source/           # Kafka 反序列化（坏消息不致作业失败）
│       │   ├── process/          # CEPRuleDetector, FeatureExtractor, ModelLoader(热加载)
│       │   ├── model/            # RandomForestModel (JSON 解析与推理)
│       │   ├── sink/             # RedisSink, MySQLSink(指纹去重)
│       │   └── utils/HdfsUtils
│       └── test/                 # CEP 冷却、窗口特征、模型推理、指纹 契约测试
├── spark-offline-job/          # Spark 离线作业 (Scala, Maven)
│   ├── pom.xml
│   ├── submit_daily_stats.sh
│   ├── submit_model_training.sh
│   └── src/main/scala/com/predict/
│       ├── DailyStatsJob.scala       # 每日设备统计 → MySQL（staging 表 + 事务）
│       ├── ModelTrainingJob.scala    # 30s 窗口特征 + 真值标签 + RF(含 scaler) + GBT(离线)
│       └── utils/                    # HdfsUtils, ModelExportUtils
├── frontend/                   # React 前端 (Vite)
│   ├── package.json
│   ├── vite.config.js          # 端口 2005，/api 代理到 master:2006
│   └── src/
│       ├── api/client.js
│       ├── pages/              # Dashboard, Predictive, Report
│       ├── components/         # KpiCard, DeviceCardGrid, TemperatureDistributionChart, AlarmList,
│       │                       # HealthPieChart, RulTable, DeviceHistoryChart, AlarmBarChart, ModelMetricsCard, DeviceTypeChart
│       └── utils/formatter.js
├── device_simulator.py         # 设备状态机仿真器（生产者 / 初始模型训练共用）
├── producer.py                 # Kafka 数据生产者（带 is_abnormal、按 device_id 分区）
├── insert_devices.py           # 初始化 100 台设备（含设计寿命）
├── train_init_model.py         # 初始模型训练（仿真数据，按设备内时间切分）
├── register_model.py           # 注册模型到 MySQL (model_version + model_metrics)
├── deploy_model.sh             # 上传初始模型 + 更新 HDFS 索引（不删任何数据）
├── create_tables.sql           # MySQL 建表语句 + 已有库升级脚本
├── clean_old_data.sh           # 清理过期告警与 HDFS 数据（默认 dry-run，走回收站）
├── docker-compose.yml          # 本地联调基础设施：Kafka + MySQL + Redis
├── .env.example                # 环境变量模板
├── .github/workflows/ci.yml    # CI：三个 Maven 模块 + 前端构建
└── LICENSE                     # MIT
```

## 快速开始

### 0. 配置环境变量

所有连接信息通过环境变量注入，**不要把密码写进代码、脚本或命令行**。

```bash
cp .env.example .env && vim .env
set -a && source .env && set +a     # 导出当前 shell
```

| 变量 | 默认值 | 使用方 |
|------|--------|--------|
| `MYSQL_HOST` / `MYSQL_USER` / `MYSQL_PASSWORD` | master / root / (空) | 全部组件 |
| `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` | slave1 / 6379 / (空) | Flink 作业、后端 |
| `KAFKA_BOOTSTRAP_SERVERS` | master:9092,slave1:9092,slave2:9092 | 生产者、Flink |
| `KAFKA_TOPIC` | device-sensor | 生产者、Flink |
| `HDFS_NAMENODE` | hdfs://master:9000 | Flink |
| `HDFS_DATA_BASE` / `HDFS_MODEL_BASE` | hdfs://master:9000/data/history/sensor, .../models | Flink、Spark、deploy_model.sh |
| `TRAINING_DAYS` | 3 | Spark 训练（参与训练的天数，含昨天） |
| `CORS_ALLOWED_ORIGINS` | http://master:2005,http://localhost:2005 | 后端 CORS 白名单 |
| `RETENTION_DAYS` | 30 | clean_old_data.sh |
| `DRY_RUN` | true | clean_old_data.sh（`false` 才真正删除） |

本地联调（没有集群）可用 `docker compose up -d` 拉起 Kafka/MySQL/Redis（自动建表），然后设置 `KAFKA_BOOTSTRAP_SERVERS=localhost:9092 MYSQL_HOST=localhost REDIS_HOST=localhost MYSQL_PASSWORD=changeme REDIS_PASSWORD=changeme`。

### 1. 环境准备（三节点）

| 节点 | IP | 部署组件 |
|------|----|----------|
| master | 192.168.1.10 | Hadoop NameNode/DataNode, YARN RM/NM, ZooKeeper, Kafka Broker, MySQL, Spring Boot, Node.js |
| slave1 | 192.168.1.11 | Hadoop DataNode, YARN NM, ZooKeeper, Kafka Broker, Redis |
| slave2 | 192.168.1.12 | Hadoop DataNode, YARN NM, ZooKeeper, Kafka Broker |

所有服务安装完毕，Hadoop、Spark、Flink 配置 YARN 模式。

### 2. 数据库初始化

```bash
mysql -h master -u root -p < create_tables.sql      # 交互输入密码
python3 insert_devices.py
```

> 已有库升级（本次修改前建的库）：`create_tables.sql` 末尾有按顺序执行的 `ALTER` 语句。

### 3. 启动基础服务并创建 Topic

- ZooKeeper, Kafka, HDFS, YARN, MySQL, Redis

```bash
kafka-topics.sh --create \
  --bootstrap-server master:9092,slave1:9092,slave2:9092 \
  --topic device-sensor \
  --partitions 2 \
  --replication-factor 2 \
  --config retention.ms=604800000
```

### 4. 训练初始模型、注册并上传 HDFS（首次部署一次即可）

集群刚搭好时 HDFS 还没有历史数据，先用仿真数据训练一个初始模型，否则 Flink 作业会因找不到模型而拒绝启动。

```bash
python3 train_init_model.py      # 仿真 7 天数据，按设备内时间切分训练/测试
python3 register_model.py        # 写入 model_version / model_metrics
./deploy_model.sh                # 上传模型 + 更新 hdfs://master:9000/models/anomaly_current_version.txt
```

### 5. 启动 Flink 作业

YARN cluster 模式不会继承客户端环境变量，密码要通过 `-Dcontainerized.*.env.*` 传给 JM/TM：

```bash
flink run -m yarn-cluster -yjm 1024m -ytm 2048m -ys 1 -p 2 \
  -Dcontainerized.master.env.MYSQL_PASSWORD="$MYSQL_PASSWORD" \
  -Dcontainerized.taskmanager.env.MYSQL_PASSWORD="$MYSQL_PASSWORD" \
  -Dcontainerized.master.env.REDIS_PASSWORD="$REDIS_PASSWORD" \
  -Dcontainerized.taskmanager.env.REDIS_PASSWORD="$REDIS_PASSWORD" \
  -c com.predict.FlinkJob /home/hadoop/job/flink-job/target/flink-job-1.0-SNAPSHOT.jar
```

（主机/端口不是默认值时，同样方式传 `MYSQL_HOST`、`REDIS_HOST`、`KAFKA_BOOTSTRAP_SERVERS`、`HDFS_NAMENODE`。）

启动后日志应出现 `Model loaded successfully`；若出现 `Model index not found or unreadable`，说明第 4 步未完成。

### 6. 启动数据生产者

```bash
python3 producer.py
```

### 7. 启动后端服务

```bash
cd backend
mvn clean package
java -jar target/predictive-maintenance-backend-1.0.0.jar
# 监听 http://master:2006/api
```

### 8. 启动前端

```bash
cd frontend
npm install
npm run dev   # 访问 http://master:2005 （vite 把 /api 代理到 master:2006）
```

### 9. 配置定时任务

```bash
crontab -e

# 每日凌晨1点：每日统计（先 export MYSQL_PASSWORD，见 .env）
0 1 * * * . /home/hadoop/.env && /home/hadoop/job/spark-offline-job/submit_daily_stats.sh

# 每周日凌晨3点：Spark 模型训练（读取 HDFS 真实数据，指标达门槛才发布并更新索引）
0 3 * * 0 . /home/hadoop/.env && /home/hadoop/job/spark-offline-job/submit_model_training.sh

# 每月：清理过期数据（默认 dry-run，只打印；确认后 DRY_RUN=false 执行）
0 4 1 * * . /home/hadoop/.env && cd /home/hadoop && ./clean_old_data.sh
```

> 初始模型脚本（第 4 步）**不要**放进每日 cron：它会覆盖 Spark 训练出来的模型，并且两者的指标评估集不同，会干扰发布判据。

## 接口清单（前缀 `/api`）

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | /devices/latest | 所有设备最新状态；`online=false` 表示 Redis 无数据，字段为 `null` |
| GET | /devices/info | 设备基础信息 |
| GET | /devices/alarms?limit=20 | 最近告警（对象数组，最多 100 条） |
| GET | /devices/{id}/history?startDate&endDate&pageNum&pageSize | 设备每日统计（分页） |
| GET | /devices/{id}/rul | 单设备剩余寿命（规则） |
| GET | /devices/rul | 所有设备剩余寿命（批量，一次 pipeline） |
| GET | /devices/reports/alarm-stats?days=7 | 按设备统计告警（含 `alarm_count`） |
| GET | /devices/models/version?modelType=anomaly | 当前活跃模型版本（无则 404） |
| GET | /devices/models/versions | 最近 10 个模型版本 |
| GET | /devices/models/{modelId}/metrics/latest | 模型最新指标 |
| GET | /devices/models/{modelId}/metrics/history | 模型历史指标 |

错误时 HTTP 状态码与 `code` 一致（400 / 404 / 500），`message` 为原因。

## 数据模型要点

- `device_info.design_life_days`：按设备类型（Pump 730 / Compressor 1095 / Fan 1460 / Motor 1820）。
- `alarm_event.fingerprint`（唯一）+ `alarm_count`：同一分钟内同设备同规则的重复命中只累加计数；`alarm_stats` 按 `alarm_count` 求和。
- `model_version`：每个 `model_type` 仅一行 `is_active = 1`（MySQL 8.0.13+ 函数索引保证）；发布流程在单事务内完成。
- `model_metrics.f1_score`：anomaly 模型记录**异常类 F1**（label = 1），Spark 的发布判据使用同一指标。

## 测试与验证

```bash
cd backend && mvn test          # RUL 规则边界、HTTP 状态码映射
cd flink-job && mvn test        # CEP 冷却/命中、窗口特征与边界、模型推理与标准化、指纹去重
cd spark-offline-job && mvn package
cd frontend && npm run build
```

CI（`.github/workflows/ci.yml`）会在 push / PR 时执行以上构建。

手工验收（部署后）：

| 检查项 | 方法 | 通过标准 |
|---|---|---|
| 模型已加载 | Flink 日志 | `Model loaded successfully` |
| 特征对齐 | 同设备同时段比对 Spark 窗口与 Flink `FeatureWindow` | 4 个字段误差 < 1e-6 |
| Redis 语义 | `redis-cli hgetall device:latest:device_001` | temperature/current/pressure 落在生产者限幅内 |
| RUL 分布 | 预测维护页 | 三档健康等级都有样本，不再全 0 |
| CEP 去重 | 注入一次 R1（6 个点） | `alarm_event` 只新增 1 条 |
| R3 可触发 | 注入一次 R3 | 出现 `source=CEP, rule_id=R3` |
| 无数据表现 | 停掉 Flink/生产者刷新页面 | 卡片显示"离线"，图表显示"暂无数据" |

> 模型指标以 `model_metrics` 表和"报表分析 → 模型效果指标"为准（异常类 F1 / 准确率 / RMSE，按留出设备评估），本项目不预设任何"准确率 ≥ x%"的承诺数字。

## 已知边界

- 仿真器假设传感器持续上报、设备之间无耦合；接入真实数据前需按 `device_id` 分区（生产者已按 key 发送）、调整 watermark（当前 5 秒）与清洗区间（`JobConfig` 必须与 `producer` 的 `LIMITS` 一致）。
- 迟到超过 watermark 的记录仍会被处理，但不会进入已触发的窗口。
- RUL 为设计寿命规则，不是退化模型预测；GBT 仅离线评估。
- 后端无认证，CORS 为白名单；生产环境请前置网关认证。

## 注意事项

- Flink 模型热更新间隔为 60 秒（`JobConfig.MODEL_RELOAD_INTERVAL_MS`）。
- CEP 冷却期 / 告警去重时间桶：`JobConfig.CEP_ALARM_COOLDOWN_MS` / `ALARM_DEDUP_BUCKET_MS`。
- 前端默认代理后端 `http://master:2006`，可在 `vite.config.js` 修改；CORS 白名单用 `CORS_ALLOWED_ORIGINS` 调整。
- 生产环境建议开启 Kerberos 认证，并使用密钥管理服务注入密码。

## 贡献与许可

MIT License，见 [LICENSE](LICENSE)。欢迎提 Issue 或 PR。

## 联系方式

项目作者：esion
如有问题，欢迎提 Issue 或邮件联系。
