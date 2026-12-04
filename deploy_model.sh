#!/bin/bash
# 上传初始模型到 HDFS 并更新模型索引文件（Flink 每 60 秒轮询该索引做热加载）。
# 本脚本只负责"部署"，不删除任何历史数据；数据清理见 clean_old_data.sh。
# 用法: ./deploy_model.sh [model_dir]   （model_dir 默认 /home/hadoop/tmp）
set -euo pipefail

MODEL_DIR=${1:-/home/hadoop/tmp}
# 必须与 flink-job JobConfig.HDFS_MODEL_BASE / ModelTrainingJob.HDFS_MODEL_BASE 一致
HDFS_MODEL_BASE=${HDFS_MODEL_BASE:-hdfs://master:9000/models}
INDEX_PATH="${HDFS_MODEL_BASE}/anomaly_current_version.txt"
# 本地保留最近几个模型文件，其余移到 backup 目录（可恢复）
LOCAL_KEEP=3
LOCAL_BACKUP_DIR="${MODEL_DIR}/backup"

echo "===== 1. 查找最新训练模型 ====="
LATEST_MODEL=$(ls -t ${MODEL_DIR}/anomaly_model_*.json 2>/dev/null | head -1 || true)
if [ -z "${LATEST_MODEL}" ]; then
    echo "错误: 未找到模型文件 ${MODEL_DIR}/anomaly_model_*.json"
    exit 1
fi
MODEL_FILENAME=$(basename "$LATEST_MODEL")
echo "最新模型: $LATEST_MODEL"

echo ""
echo "===== 2. 上传模型到 HDFS ====="
hdfs dfs -mkdir -p ${HDFS_MODEL_BASE}/anomaly
hdfs dfs -put -f "$LATEST_MODEL" ${HDFS_MODEL_BASE}/anomaly/
echo "模型已上传: ${HDFS_MODEL_BASE}/anomaly/${MODEL_FILENAME}"

echo ""
echo "===== 3. 更新模型索引文件 ====="
echo "${HDFS_MODEL_BASE}/anomaly/${MODEL_FILENAME}" | hdfs dfs -put -f - "$INDEX_PATH"
echo "索引已更新: $INDEX_PATH -> ${HDFS_MODEL_BASE}/anomaly/${MODEL_FILENAME}"
echo "验证索引内容:"
hdfs dfs -cat "$INDEX_PATH"; echo

echo ""
echo "===== 4. 归档本地旧模型文件（保留最新 ${LOCAL_KEEP} 个） ====="
mkdir -p "$LOCAL_BACKUP_DIR"
archive_old() {
    local pattern=$1
    ls -t ${MODEL_DIR}/${pattern} 2>/dev/null | tail -n +$((LOCAL_KEEP + 1)) | while read -r f; do
        mv "$f" "$LOCAL_BACKUP_DIR/"
    done
}
archive_old "anomaly_model_2*.json" || true
archive_old "anomaly_model_description_*.json" || true
echo "本地旧文件已归档到 ${LOCAL_BACKUP_DIR}"

echo ""
echo "===== 部署完成 ====="
echo "模型路径: ${HDFS_MODEL_BASE}/anomaly/${MODEL_FILENAME}"
echo "索引文件: $INDEX_PATH"
