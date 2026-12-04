package com.predict

import java.sql.{Connection, DriverManager, PreparedStatement, SQLException}
import java.time.{LocalDate, LocalDateTime}
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import org.apache.spark.ml.classification.{RandomForestClassificationModel, RandomForestClassifier}
import org.apache.spark.ml.evaluation.{MulticlassClassificationEvaluator, RegressionEvaluator}
import org.apache.spark.ml.feature.{StandardScaler, StandardScalerModel, VectorAssembler}
import org.apache.spark.ml.regression.{GBTRegressionModel, GBTRegressor}
import org.apache.spark.ml.{Pipeline, PipelineModel}
import org.apache.spark.mllib.evaluation.MulticlassMetrics
import org.apache.spark.sql.{DataFrame, SparkSession}
import org.apache.spark.sql.functions._
import com.predict.utils.{HdfsUtils, ModelExportUtils}
import org.slf4j.LoggerFactory

/**
 * 离线训练：
 * - 异常检测（随机森林）：按 30s/10s 滑动窗口聚合特征（与 Flink FeatureExtractor 同口径），
 *   标签来自生产者写入的故障注入标记 is_abnormal；导出 JSON + scaler 到 HDFS 并更新索引，供 Flink 热加载。
 * - 剩余寿命（GBDT）：仅作为离线评估产物写入 MySQL，不进入实时链路（实时侧的 RUL 由后端按设计寿命规则计算）。
 *
 * 凭据从环境变量读取（MYSQL_HOST / MYSQL_USER / MYSQL_PASSWORD）。
 */
object ModelTrainingJob {

  private val logger = LoggerFactory.getLogger(this.getClass)

  private def env(key: String, default: String): String =
    Option(sys.env.get(key)).flatten.filter(_.trim.nonEmpty).getOrElse(default)

  val HDFS_DATA_BASE = env("HDFS_DATA_BASE", "hdfs://master:9000/data/history/sensor")
  val HDFS_MODEL_BASE = env("HDFS_MODEL_BASE", "hdfs://master:9000/models")
  val MYSQL_URL = s"jdbc:mysql://${env("MYSQL_HOST", "master")}:3306/predictive_maintenance?useSSL=false&serverTimezone=Asia/Shanghai&characterEncoding=utf-8"
  val MYSQL_USER = env("MYSQL_USER", "root")
  val MYSQL_PASSWORD = env("MYSQL_PASSWORD", "")

  /** 参与训练的 HDFS 天数（含昨天） */
  val TRAINING_DAYS = env("TRAINING_DAYS", "3").toInt

  // 窗口定义必须与 flink-job 的 JobConfig 完全一致
  val WINDOW_SIZE_MS = 30000L
  val WINDOW_SLIDE_MS = 10000L
  /** 窗口内异常点占比达到该阈值即标记为异常窗口 */
  val ABNORMAL_WINDOW_RATIO = 0.3

  // 模型更新判据：相对提升阈值 + 绝对提升阈值，两者取大
  val REL_IMPROVEMENT_THRESHOLD = 0.02
  val ABS_IMPROVEMENT_THRESHOLD_F1 = 0.005
  val ABS_IMPROVEMENT_THRESHOLD_RMSE_DAYS = 1.0

  val featureCols = Array(
    "avg_temp", "max_vibration", "current_variance", "pressure_change_rate"
  )

  def main(args: Array[String]): Unit = {
    val spark = SparkSession.builder()
      .appName("ModelTrainingJob")
      .config("spark.sql.adaptive.enabled", "true")
      .config("spark.sql.adaptive.coalescePartitions.enabled", "true")
      .config("spark.sql.files.ignoreMissingFiles", "true")
      .config("spark.sql.files.ignoreCorruptFiles", "true")
      .getOrCreate()

    // System.exit 不会执行 finally，所以退出码由 run 返回，spark.stop() 在这里统一保证
    val exitCode =
      try {
        run(spark)
      } catch {
        case e: Exception =>
          logger.error("Model training job failed", e)
          1
      } finally {
        spark.stop()
      }
    if (exitCode != 0) sys.exit(exitCode)
  }

  /** @return 退出码：0 成功或无需更新，1 失败 */
  def run(spark: SparkSession): Int = {
    val endDate = LocalDate.now().minusDays(1)
    val startDate = endDate.minusDays(TRAINING_DAYS - 1L)
    logger.info(s"Training data range: $startDate to $endDate ($TRAINING_DAYS days)")

    val df = readHistoricalData(spark, startDate, endDate)
    if (df.isEmpty) {
      logger.error("No historical data found. Exiting.")
      return 1
    }
    logger.info(s"Loaded ${df.count()} raw records.")

    val featureDF = engineerFeatures(df)
    featureDF.cache()
    logger.info("Feature engineering completed.")

    val labeledDF = buildLabels(featureDF)(spark)
    labeledDF.cache()
    logger.info("Label and RUL construction completed.")

    // 打印标签分布
    labeledDF.groupBy("label").count().show()
    val totalRows = labeledDF.count()
    val abnormalRows = labeledDF.filter(col("label") === 1).count()
    logger.info(s"Label distribution: total=$totalRows, abnormal=$abnormalRows (${abnormalRows.toDouble / totalRows * 100}%.1f%%)")

    // 训练异常检测模型
    logger.info("Training anomaly detection model (Random Forest)...")
    val (anomalyModel, anomalyScaler, anomalyMetrics) = trainAnomalyDetectionModel(labeledDF)

    // 训练RUL模型（离线评估用）
    logger.info("Training RUL prediction model (GBDT, offline evaluation only)...")
    val (rulModel, rulMetrics) = trainRulModel(labeledDF)

    // 与"当前活跃模型"的指标比较，决定是否发布
    val prevAnomalyMetrics = getActiveModelMetrics("anomaly")
    val prevRulMetrics = getActiveModelMetrics("rul")

    val anomalyImproved = shouldUpdateModel(anomalyMetrics.f1Score, prevAnomalyMetrics.f1Score, isLowerBetter = false, ABS_IMPROVEMENT_THRESHOLD_F1)
    val rulImproved = shouldUpdateModel(rulMetrics.rmse, prevRulMetrics.rmse, isLowerBetter = true, ABS_IMPROVEMENT_THRESHOLD_RMSE_DAYS)

    if (!anomalyImproved) {
      logger.warn(s"Anomaly model NOT published: anomaly-class F1 ${anomalyMetrics.f1Score} did not improve enough over active model (${prevAnomalyMetrics.f1Score})")
    }
    if (!rulImproved) {
      logger.warn(s"RUL model NOT published: RMSE ${rulMetrics.rmse} did not improve enough over active model (${prevRulMetrics.rmse})")
    }
    if (!anomalyImproved && !rulImproved) {
      logger.warn("No model improved. Skipping model update.")
      return 0
    }

    val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))

    if (anomalyImproved) {
      val anomalyJsonPath = ModelExportUtils.exportRandomForestToJson(anomalyModel, anomalyScaler, timestamp, HDFS_MODEL_BASE)
      updateModelMetadata("anomaly", timestamp, anomalyJsonPath, anomalyMetrics, spark)
      updateModelIndex("anomaly", anomalyJsonPath)
      logger.info(s"Anomaly model exported (accuracy=${anomalyMetrics.accuracy}, f1=${anomalyMetrics.f1Score})")
    }

    if (rulImproved) {
      val rulJsonPath = ModelExportUtils.exportGbtToJson(rulModel, timestamp, HDFS_MODEL_BASE)
      updateModelMetadata("rul", timestamp, rulJsonPath, rulMetrics, spark)
      logger.info(s"RUL model exported for offline evaluation (rmse=${rulMetrics.rmse}); real-time RUL is rule-based in the backend")
    }

    logger.info("Model training job completed successfully.")
    0
  }

  def readHistoricalData(spark: SparkSession, startDate: LocalDate, endDate: LocalDate): DataFrame = {
    val days = ChronoUnit.DAYS.between(startDate, endDate).toInt + 1
    val paths = (0 until days).map(i => s"$HDFS_DATA_BASE/dt=${startDate.plusDays(i)}").toArray
    spark.read.parquet(paths: _*)
  }

  /**
   * 与 Flink FeatureExtractor 完全一致的滑动窗口特征：
   * - windowEnd 对齐到 WINDOW_SLIDE_MS，窗口为 [windowEnd - WINDOW_SIZE_MS, windowEnd] 两端闭区间；
   * - avg_temp = 窗口平均温度，max_vibration = 窗口最大振动，
   *   current_variance = 窗口内电流的总体方差，pressure_change_rate = 窗口末条压力 - 窗口首条压力（按时间戳）；
   * - abnormal_ratio = 窗口内故障注入标记为真的点占比（用于打标签，不作为模型输入）。
   */
  def engineerFeatures(df: DataFrame): DataFrame = {
    val hasAbnormalFlag = df.schema.fieldNames.contains("isAbnormal")
    if (!hasAbnormalFlag) {
      logger.warn("Historical data has no isAbnormal column; all windows will be labelled 0. Re-generate data with the updated producer.")
    }

    val baseEnd = (floor(col("timestamp") / WINDOW_SLIDE_MS).cast("long") + lit(1L)) * lit(WINDOW_SLIDE_MS)
    val exploded = df
      .withColumn("base_end", baseEnd)
      .withColumn("end_offset", explode(array(lit(0L), lit(WINDOW_SLIDE_MS), lit(2 * WINDOW_SLIDE_MS), lit(WINDOW_SIZE_MS))))
      .withColumn("window_end", col("base_end") + col("end_offset"))
      .where(col("window_end") >= col("timestamp") && col("window_end") - lit(WINDOW_SIZE_MS) <= col("timestamp"))

    val abnormalFlag = if (hasAbnormalFlag) when(col("isAbnormal"), 1.0).otherwise(0.0) else lit(0.0)

    exploded
      .groupBy("deviceId", "window_end")
      .agg(
        avg("temperature").alias("avg_temp"),
        max("vibration").alias("max_vibration"),
        var_pop("current").alias("current_variance"),
        min(struct(col("timestamp"), col("pressure"))).getField("pressure").alias("first_pressure"),
        max(struct(col("timestamp"), col("pressure"))).getField("pressure").alias("last_pressure"),
        avg(abnormalFlag).alias("abnormal_ratio")
      )
      .withColumn("pressure_change_rate", col("last_pressure") - col("first_pressure"))
      .drop("first_pressure", "last_pressure")
  }

  /**
   * 标签 = 窗口内故障注入点占比 >= ABNORMAL_WINDOW_RATIO（真值来自生产者，不再是四个特征的阈值函数）。
   * RUL = 设计寿命 - 已服役天数 - 异常惩罚（按窗口日期计算），作为 GBT 离线评估的目标值。
   */
  def buildLabels(df: DataFrame)(implicit spark: SparkSession): DataFrame = {
    val deviceInfoDF = spark.read
      .format("jdbc")
      .option("url", MYSQL_URL)
      .option("dbtable", "device_info")
      .option("user", MYSQL_USER)
      .option("password", MYSQL_PASSWORD)
      .load()
      .select(col("device_id").alias("deviceId"), col("install_date"), col("design_life_days"))

    val withDeviceInfo = df.join(deviceInfoDF, Seq("deviceId"), "left_outer")
      .withColumn("days_in_service", datediff(to_date(from_unixtime(col("window_end") / 1000)), col("install_date")))

    val withLabel = withDeviceInfo
      .withColumn("label", when(col("abnormal_ratio") >= ABNORMAL_WINDOW_RATIO, 1).otherwise(0))

    val anomalyPenalty = when(col("label") === 1,
      lit(-1) * (col("avg_temp") / 100 + col("max_vibration") / 10 +
        col("current_variance") + abs(col("pressure_change_rate")) / 20)
    ).otherwise(lit(0))

    val withRul = withLabel
      .withColumn("rul", greatest(col("design_life_days") - col("days_in_service") + anomalyPenalty, lit(0)))

    withRul.select(
      col("deviceId"),
      col("avg_temp"), col("max_vibration"), col("current_variance"), col("pressure_change_rate"),
      col("label"), col("rul")
    )
  }

  /** 按 deviceId 分组切分，避免同一设备的数据同时进入训练集与测试集（设备级泄漏）。 */
  def splitByDevice(df: DataFrame, seed: Long): (DataFrame, DataFrame) = {
    val devices = df.select("deviceId").distinct().withColumn("grp", (rand(seed) * 100).cast("int"))
    val trainDevices = devices.where(col("grp") < 80).select("deviceId")
    val testDevices = devices.where(col("grp") >= 80).select("deviceId")
    (df.join(broadcast(trainDevices), Seq("deviceId")), df.join(broadcast(testDevices), Seq("deviceId")))
  }

  /** @return (accuracy, 异常类 F1)。Spark 内置的 f1 是加权 F1，这里按 label=1 单独计算。 */
  def classificationMetrics(predictions: DataFrame): (Double, Double) = {
    val spark = predictions.sparkSession
    import spark.implicits._

    val evaluator = new MulticlassClassificationEvaluator()
      .setLabelCol("label")
      .setPredictionCol("prediction")
    val accuracy = evaluator.setMetricName("accuracy").evaluate(predictions)

    val scoreAndLabels = predictions
      .select(col("prediction").cast("double"), col("label").cast("double"))
      .as[(Double, Double)]
      .rdd
    val metrics = new MulticlassMetrics(scoreAndLabels)
    val precision = metrics.precision(1.0)
    val recall = metrics.recall(1.0)
    val f1 = if (precision + recall > 0) 2 * precision * recall / (precision + recall) else 0.0
    (accuracy, f1)
  }

  /** Pipeline: VectorAssembler -> StandardScaler -> RandomForest。导出的 scaler 就是这里 fit 出来的模型。 */
  def trainAnomalyDetectionModel(df: DataFrame): (RandomForestClassificationModel, StandardScalerModel, ModelMetrics) = {
    val assembler = new VectorAssembler()
      .setInputCols(featureCols)
      .setOutputCol("features")

    val scaler = new StandardScaler()
      .setInputCol("features")
      .setOutputCol("scaledFeatures")
      .setWithMean(true)
      .setWithStd(true)

    val classifier = new RandomForestClassifier()
      .setLabelCol("label")
      .setFeaturesCol("scaledFeatures")
      .setNumTrees(50)
      .setMaxDepth(10)
      .setSeed(42)

    val pipeline = new Pipeline().setStages(Array(assembler, scaler, classifier))
    val (trainData, testData) = splitByDevice(df, seed = 42)

    val model = pipeline.fit(trainData)
    val predictions = model.transform(testData)
    val (accuracy, f1) = classificationMetrics(predictions)

    val scalerModel = model.stages(1).asInstanceOf[StandardScalerModel]
    val rfModel = model.stages(2).asInstanceOf[RandomForestClassificationModel]
    (rfModel, scalerModel, ModelMetrics(rmse = 0.0, accuracy = accuracy, f1Score = f1))
  }

  def trainRulModel(df: DataFrame): (GBTRegressionModel, ModelMetrics) = {
    val assembler = new VectorAssembler()
      .setInputCols(featureCols)
      .setOutputCol("features")

    val gbt = new GBTRegressor()
      .setLabelCol("rul")
      .setFeaturesCol("features")
      .setMaxIter(50)
      .setMaxDepth(10)
      .setSeed(42)

    val pipeline = new Pipeline().setStages(Array(assembler, gbt))
    val (trainData, testData) = splitByDevice(df, seed = 42)

    val model = pipeline.fit(trainData)
    val predictions = model.transform(testData)

    val evaluator = new RegressionEvaluator()
      .setLabelCol("rul")
      .setPredictionCol("prediction")
      .setMetricName("rmse")
    val rmse = evaluator.evaluate(predictions)

    val gbtModel = model.stages(1).asInstanceOf[GBTRegressionModel]
    (gbtModel, ModelMetrics(rmse = rmse, accuracy = 0.0, f1Score = 0.0))
  }

  /** 当前活跃模型的指标；没有活跃模型时返回"必然被超越"的基线。 */
  def getActiveModelMetrics(modelType: String): ModelMetrics = {
    var connection: Connection = null
    var pstmt: PreparedStatement = null
    var rs: java.sql.ResultSet = null
    try {
      Class.forName("com.mysql.cj.jdbc.Driver")
      connection = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD)
      val sql =
        """
          |SELECT m.accuracy, m.f1_score, m.rmse
          |FROM model_version v
          |JOIN model_metrics m ON m.model_id = v.model_id
          |WHERE v.model_type = ? AND v.is_active = 1
          |ORDER BY v.create_time DESC
          |LIMIT 1
        """.stripMargin
      pstmt = connection.prepareStatement(sql)
      pstmt.setString(1, modelType)
      rs = pstmt.executeQuery()
      if (rs.next()) {
        ModelMetrics(
          rmse = rs.getDouble("rmse"),
          accuracy = rs.getDouble("accuracy"),
          f1Score = rs.getDouble("f1_score")
        )
      } else {
        ModelMetrics(rmse = Double.MaxValue, accuracy = 0.0, f1Score = 0.0)
      }
    } catch {
      case e: Exception =>
        logger.warn(s"Failed to get active model metrics for $modelType", e)
        ModelMetrics(rmse = Double.MaxValue, accuracy = 0.0, f1Score = 0.0)
    } finally {
      if (rs != null) rs.close()
      if (pstmt != null) pstmt.close()
      if (connection != null) connection.close()
    }
  }

  /**
   * 发布判据：提升量 >= max(相对阈值 * |旧指标|, 绝对阈值)。
   * 指标持平或变差（delta <= 0）一律不发布；首次训练时旧指标为 0 / Double.MaxValue，必然发布。
   */
  def shouldUpdateModel(current: Double, previous: Double, isLowerBetter: Boolean, absThreshold: Double): Boolean = {
    val delta = if (isLowerBetter) previous - current else current - previous
    delta >= math.max(REL_IMPROVEMENT_THRESHOLD * math.abs(previous), absThreshold)
  }

  /** 单事务内：插入新版本(inactive) -> 停用同类型旧版本 -> 激活新版本 -> 写指标。失败整体回滚。 */
  def updateModelMetadata(modelType: String, version: String, modelPath: String, metrics: ModelMetrics, spark: SparkSession): Unit = {
    var connection: Connection = null
    var pstmt: PreparedStatement = null
    var metricsPstmt: PreparedStatement = null
    try {
      Class.forName("com.mysql.cj.jdbc.Driver")
      connection = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD)
      connection.setAutoCommit(false)

      val insertSql = "INSERT INTO model_version (model_type, version, hdfs_path, create_time, is_active) VALUES (?, ?, ?, ?, 0)"
      pstmt = connection.prepareStatement(insertSql, java.sql.Statement.RETURN_GENERATED_KEYS)
      pstmt.setString(1, modelType)
      pstmt.setString(2, version)
      pstmt.setString(3, modelPath)
      pstmt.setTimestamp(4, java.sql.Timestamp.valueOf(LocalDateTime.now()))
      pstmt.executeUpdate()

      val rs = pstmt.getGeneratedKeys
      var modelId = -1
      if (rs.next()) modelId = rs.getInt(1)
      pstmt.close()

      val deactivateSql = "UPDATE model_version SET is_active = 0 WHERE model_type = ?"
      pstmt = connection.prepareStatement(deactivateSql)
      pstmt.setString(1, modelType)
      pstmt.executeUpdate()
      pstmt.close()

      val activateSql = "UPDATE model_version SET is_active = 1 WHERE model_id = ?"
      pstmt = connection.prepareStatement(activateSql)
      pstmt.setInt(1, modelId)
      pstmt.executeUpdate()
      pstmt.close()

      val metricsSql = "INSERT INTO model_metrics (model_id, rmse, accuracy, f1_score, created_at) VALUES (?, ?, ?, ?, ?)"
      metricsPstmt = connection.prepareStatement(metricsSql)
      metricsPstmt.setInt(1, modelId)
      metricsPstmt.setDouble(2, metrics.rmse)
      metricsPstmt.setDouble(3, metrics.accuracy)
      metricsPstmt.setDouble(4, metrics.f1Score)
      metricsPstmt.setTimestamp(5, java.sql.Timestamp.valueOf(LocalDateTime.now()))
      metricsPstmt.executeUpdate()

      connection.commit()
      logger.info(s"Model metadata updated for $modelType, version: $version (model_id=$modelId)")
    } catch {
      case e: Exception =>
        if (connection != null) {
          try connection.rollback() catch { case re: SQLException => logger.error("Rollback failed", re) }
        }
        logger.error("Failed to update model metadata", e)
        throw e
    } finally {
      if (pstmt != null) pstmt.close()
      if (metricsPstmt != null) metricsPstmt.close()
      if (connection != null) connection.close()
    }
  }

  /** 先写临时文件再 rename，避免 Flink 读到半截内容。 */
  def updateModelIndex(modelType: String, modelJsonPath: String): Unit = {
    val indexFile = s"$HDFS_MODEL_BASE/${modelType}_current_version.txt"
    val fs = HdfsUtils.getFileSystem
    val target = new org.apache.hadoop.fs.Path(indexFile)
    val tmp = new org.apache.hadoop.fs.Path(indexFile + ".tmp")
    val outputStream = fs.create(tmp, true)
    outputStream.write(modelJsonPath.getBytes("UTF-8"))
    outputStream.close()
    if (!fs.rename(tmp, target)) {
      throw new IllegalStateException(s"Failed to rename $tmp to $target")
    }
    logger.info(s"Updated model index: $indexFile -> $modelJsonPath")
  }

  case class ModelMetrics(rmse: Double, accuracy: Double, f1Score: Double)
}
