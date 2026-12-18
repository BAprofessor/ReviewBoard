package com.reviewboard.eval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.reviewboard.api.dto.ReviewConflictResponse;
import com.reviewboard.api.dto.ReviewFindingResponse;
import com.reviewboard.api.dto.ReviewTaskDetailResponse;
import com.reviewboard.api.dto.SubmitReviewRequest;
import com.reviewboard.api.dto.SubmitReviewResponse;
import com.reviewboard.domain.enums.RunMode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 独立 HTTP 基准评测运行器：针对运行中的 reviewboard-app 批量提交 Golden Dataset 并生成量化评测报告。
 * 用法：--base-url=http://localhost:8083 [--dataset=./my-cases] [--out=eval-report.md] [--force=true] [--limit=3]
 */
public class HttpReviewBoardEvalRunner {

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final GoldenDatasetLoader datasetLoader;
    private final EvalMetricsCalculator calculator;
    private final EvalReportFormatter formatter;

    public HttpReviewBoardEvalRunner() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        this.objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        this.datasetLoader = new GoldenDatasetLoader(this.objectMapper);
        this.calculator = new EvalMetricsCalculator();
        this.formatter = new EvalReportFormatter();
    }

    public static void main(String[] args) throws Exception {
        String baseUrl = parseArg(args, "base-url", "http://localhost:8083").replaceAll("/+$", "");
        String datasetDir = parseArg(args, "dataset", null);
        String outPath = parseArg(args, "out", null);
        boolean force = Boolean.parseBoolean(parseArg(args, "force", "true"));
        Integer limit = parsePositiveInt(parseArg(args, "limit", null));

        HttpReviewBoardEvalRunner runner = new HttpReviewBoardEvalRunner();
        String report = runner.run(baseUrl, datasetDir, force, limit);
        if (outPath != null && !outPath.isBlank()) {
            Path target = Path.of(outPath).toAbsolutePath().normalize();
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            Files.writeString(target, report, StandardCharsets.UTF_8);
            System.out.println("评测报告已输出至: " + target);
        } else {
            System.out.println(report);
        }
    }

    public String run(String baseUrl, String datasetDir, boolean force) throws IOException, InterruptedException {
        return run(baseUrl, datasetDir, force, null);
    }

    public String run(String baseUrl, String datasetDir, boolean force, Integer limit) throws IOException, InterruptedException {
        List<GoldenCase> loaded = (datasetDir != null && !datasetDir.isBlank())
                ? datasetLoader.loadFromDirectory(Path.of(datasetDir))
                : datasetLoader.loadFromClasspath();
        List<GoldenCase> cases = (limit != null && limit > 0 && limit < loaded.size())
                ? loaded.subList(0, limit)
                : loaded;

        List<EvalCaseOutcome> outcomes = new ArrayList<>(cases.size());
        for (GoldenCase goldenCase : cases) {
            long startNanos = System.nanoTime();
            SubmitReviewRequest req = new SubmitReviewRequest(
                    goldenCase.docName(), goldenCase.markdownContent(), RunMode.DOC_ONLY, null, force);
            SubmitReviewResponse submitResp = postJson(baseUrl + "/api/v1/reviews", req, SubmitReviewResponse.class);
            long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;

            Long taskId = submitResp.taskId();
            ReviewTaskDetailResponse detail = getJson(
                    baseUrl + "/api/v1/reviews/" + taskId, new TypeReference<>() {
                    });
            List<ReviewFindingResponse> findings = getJson(
                    baseUrl + "/api/v1/reviews/" + taskId + "/findings", new TypeReference<>() {
                    });
            List<ReviewConflictResponse> conflicts = getJson(
                    baseUrl + "/api/v1/reviews/" + taskId + "/conflicts", new TypeReference<>() {
                    });

            outcomes.add(calculator.evaluate(
                    goldenCase,
                    findings,
                    conflicts,
                    detail.droppedFindingCount(),
                    elapsedMs,
                    detail.totalTokens()));
        }
        EvalSummary summary = calculator.summarize(outcomes);
        return formatter.formatMarkdown(summary);
    }

    private <T> T postJson(String url, Object body, Class<T> responseType) throws IOException, InterruptedException {
        String json = objectMapper.writeValueAsString(body);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofMinutes(5))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("HTTP " + response.statusCode() + " from " + url + ": " + response.body());
        }
        return objectMapper.readValue(response.body(), responseType);
    }

    private <T> T getJson(String url, TypeReference<T> typeRef) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .GET()
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("HTTP " + response.statusCode() + " from " + url + ": " + response.body());
        }
        return objectMapper.readValue(response.body(), typeRef);
    }

    private static String parseArg(String[] args, String key, String defaultVal) {
        String prefix = "--" + key + "=";
        for (String arg : args) {
            if (arg != null && arg.startsWith(prefix)) {
                return arg.substring(prefix.length());
            }
        }
        return defaultVal;
    }

    private static Integer parsePositiveInt(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        int parsed = Integer.parseInt(raw.trim());
        if (parsed <= 0) {
            throw new IllegalArgumentException("--limit 必须为正整数，当前值: " + raw);
        }
        return parsed;
    }
}
