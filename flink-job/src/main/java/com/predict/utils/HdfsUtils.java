package com.predict.utils;

import com.predict.config.JobConfig;
import org.apache.hadoop.conf.Configuration;
import org.apache.hadoop.fs.FileSystem;
import org.apache.hadoop.fs.Path;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

public class HdfsUtils {

    // FileSystem.get() 返回的是 Hadoop 内部缓存实例，关闭它会影响的同 JVM 内其他使用者，因此只取不关。
    private static volatile FileSystem sharedFs;

    private static FileSystem getFileSystem() throws IOException {
        if (sharedFs == null) {
            synchronized (HdfsUtils.class) {
                if (sharedFs == null) {
                    Configuration conf = new Configuration();
                    conf.set("fs.defaultFS", JobConfig.HDFS_NAMENODE);
                    sharedFs = FileSystem.get(conf);
                }
            }
        }
        return sharedFs;
    }

    /** 读取文本文件全文；文件不存在返回 null，其他错误抛出异常。 */
    public static String readFileAsString(String hdfsPath) throws IOException {
        FileSystem fs = getFileSystem();
        Path path = new Path(hdfsPath);
        if (!fs.exists(path)) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(fs.open(path), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line);
            }
        }
        return sb.toString();
    }
}
