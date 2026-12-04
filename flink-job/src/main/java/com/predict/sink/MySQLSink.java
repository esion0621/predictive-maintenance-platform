package com.predict.sink;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.predict.config.JobConfig;
import com.predict.pojo.AnomalyResult;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.streaming.api.functions.sink.RichSinkFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 告警落库。alarm_event.fingerprint 有唯一索引，同一指纹（设备+来源/规则+时间桶）只保留一条，
 * 重复命中只累加 alarm_count，因此作业失败重放时不会重复插入。
 */
public class MySQLSink extends RichSinkFunction<AnomalyResult> {
    private static final Logger LOG = LoggerFactory.getLogger(MySQLSink.class);
    private static final int MAX_RETRIES = 3;

    private static final String INSERT_SQL =
            "INSERT INTO alarm_event (device_id, alarm_time, anomaly_score, feature_values, source, rule_id, fingerprint, alarm_count) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, 1) "
                    + "ON DUPLICATE KEY UPDATE alarm_count = alarm_count + 1, anomaly_score = GREATEST(anomaly_score, VALUES(anomaly_score))";

    private transient Connection connection;
    private transient PreparedStatement preparedStatement;
    private transient ObjectMapper objectMapper;

    @Override
    public void open(Configuration parameters) throws Exception {
        objectMapper = new ObjectMapper();
        Class.forName("com.mysql.cj.jdbc.Driver");
        connection = DriverManager.getConnection(JobConfig.MYSQL_URL, JobConfig.MYSQL_USER, JobConfig.MYSQL_PASSWORD);
        preparedStatement = connection.prepareStatement(INSERT_SQL);
    }

    private void ensureConnection() throws SQLException {
        if (connection == null || !connection.isValid(5)) {
            if (preparedStatement != null) {
                try { preparedStatement.close(); } catch (Exception ignored) {}
            }
            if (connection != null) {
                try { connection.close(); } catch (Exception ignored) {}
            }
            connection = DriverManager.getConnection(JobConfig.MYSQL_URL, JobConfig.MYSQL_USER, JobConfig.MYSQL_PASSWORD);
            preparedStatement = connection.prepareStatement(INSERT_SQL);
        }
    }

    @Override
    public void invoke(AnomalyResult value, Context context) throws Exception {
        if (!value.isAlarm()) {
            return;
        }

        Exception last = null;
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            try {
                ensureConnection();
                insert(value);
                return;
            } catch (SQLIntegrityConstraintViolationException e) {
                // 非指纹冲突（例如主键/外键问题）：重试无意义
                throw e;
            } catch (SQLException e) {
                last = e;
                LOG.warn("MySQL insert attempt {}/{} failed for device {}", attempt, MAX_RETRIES, value.getDeviceId());
            }
        }
        throw last;
    }

    private void insert(AnomalyResult value) throws Exception {
        Map<String, Double> featuresMap = new LinkedHashMap<>();
        double[] features = value.getFeatures();
        if ("CEP".equals(value.getSource())) {
            featuresMap.put("temperature", features[0]);
            featuresMap.put("vibration", features[1]);
            featuresMap.put("current", features[2]);
            featuresMap.put("pressure", features[3]);
        } else {
            featuresMap.put("avg_temperature", features[0]);
            featuresMap.put("max_vibration", features[1]);
            featuresMap.put("current_variance", features[2]);
            featuresMap.put("pressure_change_rate", features[3]);
        }
        String featuresJson = objectMapper.writeValueAsString(featuresMap);

        preparedStatement.setString(1, value.getDeviceId());
        preparedStatement.setTimestamp(2, new Timestamp(value.getTimestamp()));
        preparedStatement.setDouble(3, value.getAnomalyScore());
        preparedStatement.setString(4, featuresJson);
        preparedStatement.setString(5, value.getSource() != null ? value.getSource() : "MODEL");
        preparedStatement.setString(6, value.getRuleId() == null ? "" : value.getRuleId());
        preparedStatement.setString(7, fingerprint(value));
        preparedStatement.executeUpdate();
    }

    /** 告警去重指纹：设备 + 来源/规则 + 时间桶 */
    static String fingerprint(AnomalyResult value) {
        String rule = (value.getSource() == null ? "MODEL" : value.getSource()) + ":"
                + (value.getRuleId() == null ? "" : value.getRuleId());
        return value.getDeviceId() + ":" + rule + ":" + (value.getTimestamp() / JobConfig.ALARM_DEDUP_BUCKET_MS);
    }

    @Override
    public void close() throws Exception {
        if (preparedStatement != null) {
            try { preparedStatement.close(); } catch (Exception e) { /* ignore */ }
        }
        if (connection != null) {
            try { connection.close(); } catch (Exception e) { /* ignore */ }
        }
    }
}
