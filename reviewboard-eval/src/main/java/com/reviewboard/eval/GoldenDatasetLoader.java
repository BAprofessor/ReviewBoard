package com.reviewboard.eval;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 金标数据集加载器：支持加载内置 classpath 基准样本或外部目录下的 *.json 用例集。
 */
public class GoldenDatasetLoader {

    private static final List<String> BUNDLED_RESOURCES = List.of(
            "golden-dataset/case-01-high-concurrency-booking.json",
            "golden-dataset/case-02-payment-billing-reconcile.json",
            "golden-dataset/case-03-rbac-permission-refactor.json",
            "golden-dataset/case-04-flash-sale-coupon.json",
            "golden-dataset/case-05-open-platform-webhook-gateway.json",
            "golden-dataset/case-06-cdc-kafka-es-pipeline.json",
            "golden-dataset/case-07-sharding-online-migration.json",
            "golden-dataset/case-08-im-group-chat-push.json",
            "golden-dataset/case-09-file-import-export-oss.json",
            "golden-dataset/case-10-enterprise-rag-agent-platform.json"
    );

    private final ObjectMapper objectMapper;

    public GoldenDatasetLoader() {
        this(new ObjectMapper());
    }

    public GoldenDatasetLoader(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public List<GoldenCase> loadFromClasspath() throws IOException {
        List<GoldenCase> cases = new ArrayList<>(BUNDLED_RESOURCES.size());
        ClassLoader cl = GoldenDatasetLoader.class.getClassLoader();
        for (String resourcePath : BUNDLED_RESOURCES) {
            try (InputStream in = cl.getResourceAsStream(resourcePath)) {
                if (in == null) {
                    throw new IOException("找不到内置金标用例资源: " + resourcePath);
                }
                cases.add(objectMapper.readValue(in, GoldenCase.class));
            }
        }
        return List.copyOf(cases);
    }

    public List<GoldenCase> loadFromDirectory(Path dir) throws IOException {
        if (dir == null || !Files.isDirectory(dir)) {
            throw new IllegalArgumentException("金标数据集目录不存在: " + dir);
        }
        List<Path> jsonFiles;
        try (var stream = Files.list(dir)) {
            jsonFiles = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        }
        List<GoldenCase> cases = new ArrayList<>(jsonFiles.size());
        for (Path file : jsonFiles) {
            cases.add(objectMapper.readValue(file.toFile(), GoldenCase.class));
        }
        return List.copyOf(cases);
    }
}
