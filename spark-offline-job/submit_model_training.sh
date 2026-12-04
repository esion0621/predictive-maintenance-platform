#!/bin/bash
# 提交 Spark 模型训练作业到 YARN。
# MySQL 密码从环境变量 MYSQL_PASSWORD 读取，并通过 spark.yarn.appMasterEnv / spark.executorEnv 传给 driver 与 executor
#（YARN cluster 模式下客户端的环境变量不会自动继承）。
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

$SPARK_HOME/bin/spark-submit \
  --master yarn \
  --deploy-mode cluster \
  --class com.predict.ModelTrainingJob \
  --name "ModelTrainingJob_$(date +%Y%m%d)" \
  --driver-memory 2g \
  --executor-memory 3g \
  --executor-cores 2 \
  --num-executors 2 \
  --conf "spark.sql.adaptive.enabled=true" \
  --conf "spark.dynamicAllocation.enabled=false" \
  --conf "spark.memory.fraction=0.8" \
  --conf "spark.yarn.appMasterEnv.MYSQL_HOST=$MYSQL_HOST" \
  --conf "spark.yarn.appMasterEnv.MYSQL_USER=$MYSQL_USER" \
  --conf "spark.yarn.appMasterEnv.MYSQL_PASSWORD=$MYSQL_PASSWORD" \
  --conf "spark.executorEnv.MYSQL_HOST=$MYSQL_HOST" \
  --conf "spark.executorEnv.MYSQL_USER=$MYSQL_USER" \
  --conf "spark.executorEnv.MYSQL_PASSWORD=$MYSQL_PASSWORD" \
  $JAR_PATH \
  >> "$LOG_DIR/model_training_$(date +%Y%m%d_%H%M%S).log" 2>&1
