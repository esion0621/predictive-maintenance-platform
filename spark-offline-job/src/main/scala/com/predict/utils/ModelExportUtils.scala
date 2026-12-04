package com.predict.utils

import org.apache.hadoop.fs.{FileSystem, Path}
import org.apache.spark.ml.classification.RandomForestClassificationModel
import org.apache.spark.ml.feature.StandardScalerModel
import org.apache.spark.ml.regression.GBTRegressionModel
import org.apache.spark.ml.tree.{ContinuousSplit, InternalNode, LeafNode, Node}
import org.json4s._
import org.json4s.jackson.Serialization
import org.slf4j.LoggerFactory

object ModelExportUtils {

  private val logger = LoggerFactory.getLogger(this.getClass)
  implicit val formats: Formats = Serialization.formats(NoTypeHints)

  private val featureCols = Array("avg_temp", "max_vibration", "current_variance", "pressure_change_rate")

  /**
   * 导出随机森林 JSON。scaler 必须是训练 Pipeline 中实际 fit 出来的 StandardScalerModel，
   * Flink 侧推理时按同一份 mean/std 做标准化。
   */
  def exportRandomForestToJson(model: RandomForestClassificationModel, scaler: StandardScalerModel,
                               version: String, outputBaseDir: String): String = {
    val numClasses = model.numClasses
    val treesData = model.trees.map { tree =>
      flattenClassificationTree(tree.rootNode, numClasses)
    }

    val modelData = Map(
      "model_type" -> "random_forest",
      "version" -> version,
      "n_features" -> featureCols.length,
      "scaler" -> Map("mean" -> scaler.mean.toArray, "scale" -> scaler.std.toArray),
      "trees" -> treesData
    )

    val jsonString = Serialization.write(modelData)
    val outputPath = s"$outputBaseDir/anomaly/json/model_$version.json"
    writeToHdfs(outputPath, jsonString)
    logger.info(s"Exported model scaler: mean=${scaler.mean.toArray.toSeq}, std=${scaler.std.toArray.toSeq}")
    outputPath
  }

  /** GBT 仅用于离线评估，不进入 Flink 实时链路；不写 scaler（无人加载）。 */
  def exportGbtToJson(model: GBTRegressionModel, version: String, outputBaseDir: String): String = {
    val treesData = model.trees.map { tree =>
      flattenRegressionTree(tree.rootNode)
    }

    val modelData = Map(
      "model_type" -> "gbt_regression",
      "version" -> version,
      "n_features" -> featureCols.length,
      "trees" -> treesData
    )

    val jsonString = Serialization.write(modelData)
    val outputPath = s"$outputBaseDir/rul/json/model_$version.json"
    writeToHdfs(outputPath, jsonString)
    outputPath
  }

  private def flattenClassificationTree(rootNode: Node, numClasses: Int): Map[String, Any] = {
    val features      = scala.collection.mutable.ArrayBuffer[Int]()
    val thresholds    = scala.collection.mutable.ArrayBuffer[Double]()
    val leftChildren  = scala.collection.mutable.ArrayBuffer[Int]()
    val rightChildren = scala.collection.mutable.ArrayBuffer[Int]()
    val values        = scala.collection.mutable.ArrayBuffer[Array[Int]]()

    def dfs(node: Node): Int = {
      val idx = features.size
      node match {
        case leaf: LeafNode =>
          features.append(-2)
          thresholds.append(-2.0)
          leftChildren.append(-1)
          rightChildren.append(-1)
          val predictedClass = leaf.prediction.toInt
          val counts = Array.fill(numClasses)(0)
          counts(predictedClass) = 10
          values.append(counts)
        case internal: InternalNode =>
          // 占位，等子节点遍历完后再回填
          features.append(0)
          thresholds.append(0.0)
          leftChildren.append(-1)
          rightChildren.append(-1)
          values.append(Array.fill(numClasses)(0))

          val leftIdx  = dfs(internal.leftChild)
          val rightIdx = dfs(internal.rightChild)

          features(idx) = internal.split.featureIndex
          val thresholdVal = internal.split match {
            case s: ContinuousSplit => s.threshold
            case _ => 0.0
          }
          thresholds(idx) = thresholdVal
          leftChildren(idx) = leftIdx
          rightChildren(idx) = rightIdx
      }
      idx
    }

    dfs(rootNode)

    Map(
      "feature"        -> features.toArray,
      "threshold"      -> thresholds.toArray,
      "children_left"  -> leftChildren.toArray,
      "children_right" -> rightChildren.toArray,
      "value"          -> values.toArray
    )
  }

  private def flattenRegressionTree(rootNode: Node): Map[String, Any] = {
    val features      = scala.collection.mutable.ArrayBuffer[Int]()
    val thresholds    = scala.collection.mutable.ArrayBuffer[Double]()
    val leftChildren  = scala.collection.mutable.ArrayBuffer[Int]()
    val rightChildren = scala.collection.mutable.ArrayBuffer[Int]()
    val values        = scala.collection.mutable.ArrayBuffer[Array[Double]]()

    def dfs(node: Node): Int = {
      val idx = features.size
      node match {
        case leaf: LeafNode =>
          features.append(-2)
          thresholds.append(-2.0)
          leftChildren.append(-1)
          rightChildren.append(-1)
          values.append(Array(leaf.prediction))
        case internal: InternalNode =>
          features.append(0)
          thresholds.append(0.0)
          leftChildren.append(-1)
          rightChildren.append(-1)
          values.append(Array(0.0))

          val leftIdx  = dfs(internal.leftChild)
          val rightIdx = dfs(internal.rightChild)

          features(idx) = internal.split.featureIndex
          val thresholdVal = internal.split match {
            case s: ContinuousSplit => s.threshold
            case _ => 0.0
          }
          thresholds(idx) = thresholdVal
          leftChildren(idx) = leftIdx
          rightChildren(idx) = rightIdx
      }
      idx
    }

    dfs(rootNode)

    Map(
      "feature"        -> features.toArray,
      "threshold"      -> thresholds.toArray,
      "children_left"  -> leftChildren.toArray,
      "children_right" -> rightChildren.toArray,
      "value"          -> values.toArray
    )
  }

  private def writeToHdfs(path: String, content: String): Unit = {
    val fs: FileSystem = HdfsUtils.getFileSystem
    val outputPath = new Path(path)
    val outputStream = fs.create(outputPath, true)
    outputStream.write(content.getBytes("UTF-8"))
    outputStream.close()
    logger.info(s"JSON model written to $path")
  }
}
