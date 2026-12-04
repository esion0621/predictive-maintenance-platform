#!/bin/bash
# 清理过期数据：MySQL alarm_event 中 RETENTION_DAYS 天前的告警 + HDFS 上 RETENTION_DAYS 天前的分区。
# - 默认试运行（DRY_RUN=true，只打印不删除）；确认无误后 DRY_RUN=false ./clean_old_data.sh
# - HDFS 删除走回收站（不加 -skipTrash），误删可从 /user/<user>/.Trash 恢复
# - MySQL 密码通过环境变量 MYSQL_PASSWORD 传入（mysql 客户端读取 MYSQL_PWD，不出现在命令行/ps）
set -euo pipefail

# ==================== 配置 ====================
MYSQL_HOST=${MYSQL_HOST:-master}
MYSQL_USER=${MYSQL_USER:-root}
MYSQL_PASSWORD=${MYSQL_PASSWORD:-}
MYSQL_DB=${MYSQL_DB:-predictive_maintenance}

# HDFS 原始数据路径
HDFS_DATA_BASE=${HDFS_DATA_BASE:-/data/history/sensor}

# 保留天数（30 天前及更早的数据将被删除）
RETENTION_DAYS=${RETENTION_DAYS:-30}

# 默认试运行；显式 DRY_RUN=false 才真正删除
DRY_RUN=${DRY_RUN:-true}

# 日志目录
LOG_DIR=${LOG_DIR:-/home/hadoop/logs/cleanup}
mkdir -p "$LOG_DIR"
LOG_FILE="$LOG_DIR/cleanup_$(date +%Y%m%d_%H%M%S).log"

export MYSQL_PWD="$MYSQL_PASSWORD"
# =============================================

log() {
    echo "[$(date '+%Y-%m-%d %H:%M:%S')] $1" | tee -a "$LOG_FILE"
}

run_mysql() {
    mysql -h "$MYSQL_HOST" -u "$MYSQL_USER" "$MYSQL_DB" "$@"
}

if [ "$DRY_RUN" = "true" ]; then
    log "[试运行] 只打印将执行的操作，不会删除任何数据（DRY_RUN=false 才真正执行）"
fi

# 计算 RETENTION_DAYS 天前的日期（格式：yyyy-mm-dd）
CLEANUP_DATE=$(date -d "$RETENTION_DAYS days ago" +%Y-%m-%d)
log "清理日期阈值: $CLEANUP_DATE (删除此日期及之前的数据)"

# ==================== 1. 清理 MySQL 告警表 ====================
log "开始清理 MySQL 告警表 (alarm_event)..."
# 用范围条件而不是 DATE(alarm_time)，这样才能走 alarm_time 索引
SQL_DELETE_ALARM="DELETE FROM alarm_event WHERE alarm_time < DATE_ADD('$CLEANUP_DATE', INTERVAL 1 DAY);"
COUNT_SQL="SELECT COUNT(*) FROM alarm_event WHERE alarm_time < DATE_ADD('$CLEANUP_DATE', INTERVAL 1 DAY);"

if [ "$DRY_RUN" = "true" ]; then
    count=$(run_mysql -sN -e "$COUNT_SQL")
    log "[试运行] 将执行 SQL: $SQL_DELETE_ALARM"
    log "[试运行] 预计删除 $count 条告警记录"
else
    run_mysql -e "$SQL_DELETE_ALARM"
    log "已执行告警表清理"
fi

# ==================== 2. 清理 HDFS 原始数据 ====================
log "开始清理 HDFS 原始数据 (路径: $HDFS_DATA_BASE)"

partitions=$(hdfs dfs -ls "$HDFS_DATA_BASE" 2>/dev/null | awk '{print $NF}' | grep 'dt=' || true)

if [ -z "$partitions" ]; then
    log "未找到任何分区目录，跳过 HDFS 清理"
else
    for part in $partitions; do
        # 提取日期部分（dt=2026-03-01 -> 2026-03-01）
        part_date=$(echo "$part" | sed 's/.*dt=//')
        if [[ "$part_date" < "$CLEANUP_DATE" ]] || [[ "$part_date" == "$CLEANUP_DATE" ]]; then
            if [ "$DRY_RUN" = "true" ]; then
                log "[试运行] 将删除 HDFS 分区: $part"
            else
                hdfs dfs -rm -r "$part"
                log "已删除 HDFS 分区（已进回收站）: $part"
            fi
        fi
    done
fi

unset MYSQL_PWD
log "清理任务完成（试运行=$DRY_RUN）"
