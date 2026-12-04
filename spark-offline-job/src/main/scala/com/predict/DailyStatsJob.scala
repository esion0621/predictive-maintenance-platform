package com.predict

import java.sql.{Connection, DriverManager, PreparedStatement}
import java.time.LocalDate
import java.util.Properties

import org.apache.spark.sql.{DataFrame, SaveMode, SparkSession}
import org.apache.spark.sql.functions._
import com.predict.utils.HdfsUtils
import org.slf4j.LoggerFactory

/**
 * 每日设备统计：读 HDFS 当天 Parquet -> 聚合 -> 写 MySQL device_daily_stats。
 * 先写 staging 表，再在一个事务内"删当天 + 插入"，避免中途失败丢失当天数据。
 */
object DailyStatsJob {

  private val logger = LoggerFactory.getLogger(this.getClass)

  private def env(key: String, default: String): String =
    Option(sys.env.get(key)).flatten.filter(_.trim.nonEmpty).getOrElse(default)

  val HDFS_DATA_BASE = env("HDFS_DATA_BASE", "hdfs://master:9000/data/history/sensor")
  val MYSQL_URL = s"jdbc:mysql://${env("MYSQL_HOST", "master")}:3306/predictive_maintenance?useSSL=false&serverTimezone=Asia/Shanghai&characterEncoding=utf-8"
  val MYSQL_USER = env("MYSQL_USER", "root")
  val MYSQL_PASSWORD = env("MYSQL_PASSWORD", "")
  val TARGET_TABLE = "device_daily_stats"
  val STAGING_TABLE = "device_daily_stats_staging"

  def main(args: Array[String]): Unit = {
    val spark = SparkSession.builder()
      .appName("DeviceDailyStatsJob")
      .config("spark.sql.adaptive.enabled", "true")
      .config("spark.sql.adaptive.coalescePartitions.enabled", "true")
      .config("spark.sql.files.ignoreMissingFiles", "true")
      .config("spark.sql.files.ignoreCorruptFiles", "true")
      .getOrCreate()

    // System.exit 不会执行 finally，所以退出码由 run 返回，spark.stop() 在这里统一保证
    val exitCode =
      try {
        run(spark, args)
      } catch {
        case e: Exception =>
          logger.error("Daily stats job failed", e)
          1
      } finally {
        spark.stop()
      }
    if (exitCode != 0) sys.exit(exitCode)
  }

  /** @return 退出码：0 成功（含无数据可处理），1 失败 */
  def run(spark: SparkSession, args: Array[String]): Int = {
    val targetDate = if (args.length > 0) LocalDate.parse(args(0)) else LocalDate.now().minusDays(1)
    val targetDateStr = targetDate.toString
    logger.info(s"Processing date: $targetDateStr")

    val hdfsPath = s"$HDFS_DATA_BASE/dt=$targetDateStr"
    logger.info(s"Reading HDFS path: $hdfsPath")

    if (!HdfsUtils.exists(hdfsPath)) {
      logger.warn(s"Directory $hdfsPath does not exist. No data to process. Exiting gracefully.")
      return 0
    }

    val rawDF = spark.read.parquet(hdfsPath)

    if (rawDF.isEmpty) {
      logger.warn(s"No data found for date $targetDateStr. Exiting.")
      return 0
    }

    val df = rawDF.withColumnRenamed("deviceId", "device_id")

    val dailyStatsDF = df
      .groupBy("device_id")
      .agg(
        avg("temperature").alias("avg_temp"),
        max("vibration").alias("max_vibration"),
        avg("current").alias("avg_current"),
        avg("pressure").alias("avg_pressure")
      )
      // stat_date 直接用 DATE 类型写入，不依赖 JDBC 对字符串的隐式转换
      .withColumn("stat_date", to_date(lit(targetDateStr)))

    dailyStatsDF.show(20, truncate = false)
    logger.info(s"Calculated daily stats for ${dailyStatsDF.count()} devices.")

    truncateStagingTable()
    writeToStaging(dailyStatsDF)
    swapIntoTarget(java.sql.Date.valueOf(targetDate))

    logger.info(s"Daily stats job completed successfully for date $targetDateStr.")
    0
  }

  def truncateStagingTable(): Unit = {
    var connection: Connection = null
    var pstmt: PreparedStatement = null
    try {
      Class.forName("com.mysql.cj.jdbc.Driver")
      connection = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD)
      pstmt = connection.prepareStatement(s"TRUNCATE TABLE $STAGING_TABLE")
      pstmt.executeUpdate()
    } finally {
      if (pstmt != null) pstmt.close()
      if (connection != null) connection.close()
    }
  }

  def writeToStaging(df: DataFrame): Unit = {
    val props = new Properties()
    props.setProperty("user", MYSQL_USER)
    props.setProperty("password", MYSQL_PASSWORD)
    props.setProperty("driver", "com.mysql.cj.jdbc.Driver")
    df.write.mode(SaveMode.Append).jdbc(MYSQL_URL, STAGING_TABLE, props)
  }

  /** 单事务：删除目标表中当天数据，再把 staging 表数据搬入；任一步失败则回滚。 */
  def swapIntoTarget(statDate: java.sql.Date): Unit = {
    var connection: Connection = null
    var pstmt: PreparedStatement = null
    try {
      Class.forName("com.mysql.cj.jdbc.Driver")
      connection = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD)
      connection.setAutoCommit(false)

      pstmt = connection.prepareStatement(s"DELETE FROM $TARGET_TABLE WHERE stat_date = ?")
      pstmt.setDate(1, statDate)
      val deletedCount = pstmt.executeUpdate()
      pstmt.close()

      pstmt = connection.prepareStatement(
        s"""
           |INSERT INTO $TARGET_TABLE (device_id, stat_date, avg_temp, max_vibration, avg_current, avg_pressure)
           |SELECT device_id, stat_date, avg_temp, max_vibration, avg_current, avg_pressure
           |FROM $STAGING_TABLE
         """.stripMargin)
      val insertedCount = pstmt.executeUpdate()
      pstmt.close()

      connection.commit()
      logger.info(s"Replaced $deletedCount old records with $insertedCount records for $statDate")
    } catch {
      case e: Exception =>
        if (connection != null) {
          try connection.rollback() catch { case re: Exception => logger.error("Rollback failed", re) }
        }
        logger.error(s"Failed to swap daily stats for $statDate", e)
        throw e
    } finally {
      if (pstmt != null) pstmt.close()
      if (connection != null) connection.close()
    }
  }
}
