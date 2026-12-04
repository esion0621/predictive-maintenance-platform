package com.predict.process;

import com.predict.config.JobConfig;
import com.predict.model.RandomForestModel;
import com.predict.pojo.AnomalyResult;
import com.predict.pojo.FeatureWindow;
import com.predict.utils.HdfsUtils;
import org.apache.flink.api.common.functions.RichMapFunction;
import org.apache.flink.configuration.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 模型推理 + 每 MODEL_RELOAD_INTERVAL_MS 轮询一次 HDFS 索引文件做热更新。
 * 启动时若索引/模型文件不存在或无法解析，直接让作业启动失败，避免"看起来正常但从未推理"的静默失效。
 */
public class ModelLoader extends RichMapFunction<FeatureWindow, AnomalyResult> {
    private static final Logger LOG = LoggerFactory.getLogger(ModelLoader.class);

    // 由调度线程写、Task 线程读，必须保证可见性
    private volatile transient RandomForestModel model;
    private volatile transient String currentModelPath;
    private transient ScheduledExecutorService scheduler;

    @Override
    public void open(Configuration parameters) throws Exception {
        super.open(parameters);
        String loadedPath = loadModelFromIndex();
        if (loadedPath == null) {
            throw new IllegalStateException(
                    "Model index not found or unreadable: " + JobConfig.HDFS_MODEL_INDEX_PATH
                            + ". Train and deploy a model before starting the job.");
        }

        // 启动定时器，定期检查模型更新
        scheduler = Executors.newSingleThreadScheduledExecutor();
        scheduler.scheduleAtFixedRate(this::checkAndReloadModel,
                JobConfig.MODEL_RELOAD_INTERVAL_MS,
                JobConfig.MODEL_RELOAD_INTERVAL_MS,
                TimeUnit.MILLISECONDS);
    }

    /** @return 成功加载/已是最新时返回索引内容；索引不存在或为空返回 null。 */
    private String loadModelFromIndex() {
        try {
            String indexContent = HdfsUtils.readFileAsString(JobConfig.HDFS_MODEL_INDEX_PATH);
            if (indexContent == null || indexContent.trim().isEmpty()) {
                LOG.error("Model index file is empty or not found: {}", JobConfig.HDFS_MODEL_INDEX_PATH);
                return null;
            }
            String newModelPath = indexContent.trim();
            if (newModelPath.equals(currentModelPath)) {
                return newModelPath;
            }
            LOG.info("Loading new model from: {}", newModelPath);
            RandomForestModel newModel = RandomForestModel.loadFromHdfs(newModelPath);
            this.model = newModel;
            this.currentModelPath = newModelPath;
            LOG.info("Model loaded successfully: {}", newModelPath);
            return newModelPath;
        } catch (Exception e) {
            LOG.error("Failed to load model from HDFS", e);
            return null;
        }
    }

    private void checkAndReloadModel() {
        try {
            loadModelFromIndex();
        } catch (Exception e) {
            LOG.error("Error during model reload check", e);
        }
    }

    @Override
    public AnomalyResult map(FeatureWindow featureWindow) {
        double anomalyScore = model.predict(featureWindow.getFeatures());
        boolean isAlarm = anomalyScore >= JobConfig.ALARM_THRESHOLD;
        return new AnomalyResult(featureWindow.getDeviceId(), featureWindow.getWindowEndTime(),
                featureWindow.getFeatures(), featureWindow.getLastSensor(), anomalyScore, isAlarm, "MODEL", null);
    }

    @Override
    public void close() throws Exception {
        if (scheduler != null) {
            scheduler.shutdown();
        }
        super.close();
    }
}
