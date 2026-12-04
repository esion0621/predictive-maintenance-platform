#!/bin/bash
# 提交 Spark 每日统计作业到 YARN。可接受日期参数，默认为昨天。
# MySQL 密码从环境变量 MYSQL_PASSWORD 读取，并通过 spark.yarn.appMasterEnv / spark.executorEnv 传给 driver 与 executor。
set -euo pipefail

export HADOOP_CONF_DIR=${HADOOP_CONF_DIR:-/home/hadoop/hadoop/etc/hadoop}
export YARN_CONF_DIR=${YARN_CONF_DIR:-/home/hadoop/hadoop/etc/hadoop}
export SPARK_HOME=${SPARK_HOME:-/home/hadoop/spark}

: "${MYSQL_PASSWORD:?MYSQL_PASSWORD 未设置，请先 export MYSQL_PASSWORD=...}"
MYSQL_HOST=${MYSQL_HOST:-master}
MYSQL_USER=${MYSQL_USER:-root}

JAR_PATH="/home/hadoop/job/spark-offline-job/target/spark-offline-job-1.0.0.jar"
LOG_DIR="/home/hadoop/logs/spark-jobs"
mkdir -p "$LOG_DIR"

TARGET_DATE=$1
if [ -z "$TARGET_DATE" ]; then
    TARGET_DATE=$(date -d "yesterday" +%Y-%m-%d)
fi

$SPARK_HOME/bin/spark-submit \
  --master yarn \
  --deploy-mode cluster \
  --class com.predict.DailyStatsJob \
  --name "DailyStatsJob_${TARGET_DATE}" \
  --driver-memory 1g \
  --executor-memory 2g \
  --executor-cores 2 \
  --num-executors 2 \
  --conf "spark.sql.adaptive.enabled=true" \
  --conf "spark.sql.adaptive.coalescePartitions.enabled=true" \
  --conf "spark.dynamicAllocation.enabled=false" \
  --conf "spark.yarn.appMasterEnv.MYSQL_HOST=$MYSQL_HOST" \
  --conf "spark.yarn.appMasterEnv.MYSQL_USER=$MYSQL_USER" \
  --conf "spark.yarn.appMasterEnv.MYSQL_PASSWORD=$MYSQL_PASSWORD" \
  --conf "spark.executorEnv.MYSQL_HOST=$MYSQL_HOST" \
  --conf "spark.executorEnv.MYSQL_USER=$MYSQL_USER" \
  --conf "spark.executorEnv.MYSQL_PASSWORD=$MYSQL_PASSWORD" \
  $JAR_PATH $TARGET_DATE \
  >> "$LOG_DIR/daily_stats_${TARGET_DATE}.log" 2>&1
