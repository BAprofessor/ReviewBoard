package com.reviewboard.orchestrator;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.reviewboard.api.dto.BatchDeleteTasksResponse;
import com.reviewboard.api.dto.CancelReviewResponse;
import com.reviewboard.api.dto.DocChunkResponse;
import com.reviewboard.api.dto.LlmTelemetryResponse;
import com.reviewboard.api.dto.ReviewConflictResponse;
import com.reviewboard.api.dto.ReviewFindingResponse;
import com.reviewboard.api.dto.ReviewTaskDetailResponse;
import com.reviewboard.api.dto.ReviewTaskSummaryResponse;
import com.reviewboard.api.dto.SubmitReviewRequest;
import com.reviewboard.api.dto.SubmitReviewResponse;
import com.reviewboard.config.ReviewBoardProperties;
import com.reviewboard.conflict.ConflictClusterService;
import com.reviewboard.conflict.ConflictPairResult;
import com.reviewboard.conflict.CrossChallengeService;
import com.reviewboard.conflict.DebateRecord;
import com.reviewboard.conflict.S4ClusterResult;
import com.reviewboard.conflict.S5ChallengeResult;
import com.reviewboard.domain.enums.ConflictRelation;
import com.reviewboard.domain.enums.ReviewStage;
import com.reviewboard.domain.enums.RunMode;
import com.reviewboard.domain.enums.Severity;
import com.reviewboard.domain.enums.TaskStatus;
import com.reviewboard.domain.model.CanonicalEntity;
import com.reviewboard.domain.model.Evidence;
import com.reviewboard.domain.model.ReviewFinding;
import com.reviewboard.infrastructure.budget.SoftHardTokenBudget;
import com.reviewboard.infrastructure.persistence.entity.DocChunkEntity;
import com.reviewboard.infrastructure.persistence.entity.LlmTelemetryLogEntity;
import com.reviewboard.infrastructure.persistence.entity.ReviewConflictEntity;
import com.reviewboard.infrastructure.persistence.entity.ReviewFindingEntity;
import com.reviewboard.infrastructure.persistence.entity.ReviewTaskEntity;
import com.reviewboard.infrastructure.persistence.mapper.DocChunkMapper;
import com.reviewboard.infrastructure.persistence.mapper.LlmTelemetryLogMapper;
import com.reviewboard.infrastructure.persistence.mapper.ReviewConflictMapper;
import com.reviewboard.infrastructure.persistence.mapper.ReviewFindingMapper;
import com.reviewboard.infrastructure.persistence.mapper.ReviewTaskMapper;
import com.reviewboard.pipeline.s1.S1ParseResult;
import com.reviewboard.pipeline.s2.ReviewContext;
import com.reviewboard.pipeline.s2.S2ParallelReviewService;
import com.reviewboard.pipeline.s2.S2ReviewResult;
import com.reviewboard.report.MarkdownReportRenderer;
import com.reviewboard.report.ReportContext;
import com.reviewboard.verifier.S3VerifyResult;
import com.reviewboard.verifier.SlidingWindowVerifier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 评审任务生命周期管理服务：负责幂等哈希判定、版本递增、SSE 实时进度推送与 S1~S6 调度。
 */
@Slf4j
@Service
public class ReviewTaskService {

    private static final int MAX_DOC_NAME_LEN = 255;
    private static final int MAX_REPO_PATH_LEN = 500;
    private static final int MAX_CLAIM_LEN = 1000;
    private static final int MAX_ENTITY_ID_LEN = 30;

    private final ReviewTaskMapper reviewTaskMapper;
    private final DocChunkMapper docChunkMapper;
    private final ReviewFindingMapper reviewFindingMapper;
    private final ReviewConflictMapper reviewConflictMapper;
    private final LlmTelemetryLogMapper llmTelemetryLogMapper;
    private final S1PreparationService s1PreparationService;
    private final S2ParallelReviewService s2ParallelReviewService;
    private final SlidingWindowVerifier slidingWindowVerifier;
    private final ConflictClusterService conflictClusterService;
    private final CrossChallengeService crossChallengeService;
    private final MarkdownReportRenderer markdownReportRenderer;
    private final ReviewProgressPublisher progressPublisher;
    private final ReviewBoardProperties properties;
    private final ObjectMapper objectMapper;
    private final ExecutorService virtualThreadExecutor;
    private final ConcurrentHashMap<Long, RunningTaskHandle> runningTasks = new ConcurrentHashMap<>();

    public ReviewTaskService(
            ReviewTaskMapper reviewTaskMapper,
            DocChunkMapper docChunkMapper,
            ReviewFindingMapper reviewFindingMapper,
            ReviewConflictMapper reviewConflictMapper,
            LlmTelemetryLogMapper llmTelemetryLogMapper,
            S1PreparationService s1PreparationService,
            S2ParallelReviewService s2ParallelReviewService,
            SlidingWindowVerifier slidingWindowVerifier,
            ConflictClusterService conflictClusterService,
            CrossChallengeService crossChallengeService,
            MarkdownReportRenderer markdownReportRenderer,
            ReviewProgressPublisher progressPublisher,
            ReviewBoardProperties properties,
            ObjectMapper objectMapper,
            @Qualifier("reviewVirtualThreadExecutor") ExecutorService virtualThreadExecutor) {
        this.reviewTaskMapper = reviewTaskMapper;
        this.docChunkMapper = docChunkMapper;
        this.reviewFindingMapper = reviewFindingMapper;
        this.reviewConflictMapper = reviewConflictMapper;
        this.llmTelemetryLogMapper = llmTelemetryLogMapper;
        this.s1PreparationService = s1PreparationService;
        this.s2ParallelReviewService = s2ParallelReviewService;
        this.slidingWindowVerifier = slidingWindowVerifier;
        this.conflictClusterService = conflictClusterService;
        this.crossChallengeService = crossChallengeService;
        this.markdownReportRenderer = markdownReportRenderer;
        this.progressPublisher = progressPublisher;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.virtualThreadExecutor = virtualThreadExecutor;
    }

    public SubmitReviewResponse submitReview(SubmitReviewRequest request) {
        PreparedTask prepared = prepareOrReuseTask(request);
        if (prepared.reusedResponse() != null) {
            return prepared.reusedResponse();
        }
        return executePipeline(
                prepared.task(),
                request.content(),
                prepared.effectiveMode(),
                prepared.validatedRepoRoot(),
                prepared.initialDegradeNotes(),
                new AtomicBoolean(false));
    }

    public SubmitReviewResponse submitReviewAsync(SubmitReviewRequest request) {
        PreparedTask prepared = prepareOrReuseTask(request);
        if (prepared.reusedResponse() != null) {
            return prepared.reusedResponse();
        }
        ReviewTaskEntity task = prepared.task();
        RunningTaskHandle handle = new RunningTaskHandle();
        runningTasks.put(task.getId(), handle);
        handle.future = virtualThreadExecutor.submit(() -> {
            try {
                executePipeline(
                        task,
                        request.content(),
                        prepared.effectiveMode(),
                        prepared.validatedRepoRoot(),
                        prepared.initialDegradeNotes(),
                        handle.cancelled);
            } catch (Exception ex) {
                if (!isCancelled(handle.cancelled)) {
                    log.error("异步评审任务执行失败, taskId={}: {}", task.getId(), ex.getMessage(), ex);
                }
            } finally {
                runningTasks.remove(task.getId(), handle);
            }
        });
        return new SubmitReviewResponse(
                task.getId(),
                task.getDocName(),
                task.getDocHash(),
                task.getRunVersion(),
                task.getRunMode(),
                TaskStatus.RUNNING.name(),
                ReviewStage.S1_PARSE.name(),
                false,
                false,
                0,
                0,
                0,
                0,
                0,
                List.of(),
                prepared.initialDegradeNotes().isEmpty() ? null : String.join("；", prepared.initialDegradeNotes()));
    }

    public CancelReviewResponse cancelTask(Long taskId) {
        ReviewTaskEntity task = requireTask(taskId);
        if (TaskStatus.CANCELLED.name().equals(task.getStatus())) {
            return new CancelReviewResponse(taskId, TaskStatus.CANCELLED.name(), "任务已中止");
        }
        if (isTerminalStatus(task.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "任务已结束，无法中止: " + task.getStatus());
        }

        RunningTaskHandle handle = runningTasks.get(taskId);
        if (handle != null) {
            handle.cancelled.set(true);
            Future<?> future = handle.future;
            if (future != null) {
                future.cancel(true);
            }
        }

        ReviewTaskEntity cancelUpdate = new ReviewTaskEntity();
        cancelUpdate.setId(taskId);
        cancelUpdate.setStatus(TaskStatus.CANCELLED.name());
        cancelUpdate.setDegradeNotes("已手动中止评审");
        cancelUpdate.setFinishedAt(LocalDateTime.now());
        reviewTaskMapper.updateById(cancelUpdate);

        emitEvent(taskId, "TASK_CANCELLED", task.getCurrentStage(), null, TaskStatus.CANCELLED.name(),
                "评审已被手动中止", null, Map.of());
        if (progressPublisher != null) {
            progressPublisher.complete(taskId);
        }
        return new CancelReviewResponse(taskId, TaskStatus.CANCELLED.name(), "已中止评审");
    }

    @Transactional
    public BatchDeleteTasksResponse deleteTasks(List<Long> rawTaskIds) {
        if (rawTaskIds == null || rawTaskIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "taskIds 不能为空");
        }
        List<Long> ids = new ArrayList<>(new LinkedHashSet<>(
                rawTaskIds.stream().filter(Objects::nonNull).toList()));
        if (ids.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "taskIds 不能为空");
        }
        if (ids.size() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单次最多删除 100 条任务");
        }

        List<ReviewTaskEntity> existing = reviewTaskMapper.selectBatchIds(ids);
        for (ReviewTaskEntity task : existing) {
            if (TaskStatus.RUNNING.name().equals(task.getStatus())
                    || TaskStatus.PENDING.name().equals(task.getStatus())) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "包含正在评审中的任务（#" + task.getId() + "），请先中止后再删除");
            }
        }

        List<Long> existingIds = existing.stream().map(ReviewTaskEntity::getId).toList();
        if (!existingIds.isEmpty()) {
            llmTelemetryLogMapper.delete(
                    new LambdaQueryWrapper<LlmTelemetryLogEntity>().in(LlmTelemetryLogEntity::getTaskId, existingIds));
            reviewConflictMapper.delete(
                    new LambdaQueryWrapper<ReviewConflictEntity>().in(ReviewConflictEntity::getTaskId, existingIds));
            reviewFindingMapper.delete(
                    new LambdaQueryWrapper<ReviewFindingEntity>().in(ReviewFindingEntity::getTaskId, existingIds));
            docChunkMapper.delete(
                    new LambdaQueryWrapper<DocChunkEntity>().in(DocChunkEntity::getTaskId, existingIds));
            reviewTaskMapper.deleteBatchIds(existingIds);
            if (progressPublisher != null) {
                existingIds.forEach(progressPublisher::clearHistory);
            }
        }
        return new BatchDeleteTasksResponse(existingIds.size(), existingIds);
    }

    public SseEmitter subscribeTaskEvents(Long taskId) {
        ReviewTaskEntity task = requireTask(taskId);
        return progressPublisher.subscribe(taskId, isTerminalStatus(task.getStatus()));
    }

    private PreparedTask prepareOrReuseTask(SubmitReviewRequest request) {
        String docHash = sha256Hex(request.content());
        ReviewTaskEntity latest = findLatestByHash(docHash);

        List<String> initialDegradeNotes = new ArrayList<>();
        RunMode requestedMode = request.runMode() != null ? request.runMode() : RunMode.DOC_ONLY;
        Path validatedRepoRoot = null;
        RunMode effectiveMode = requestedMode;
        if (requestedMode == RunMode.DOC_WITH_REPO) {
            if (request.repoPath() == null || request.repoPath().isBlank()) {
                effectiveMode = RunMode.DOC_ONLY;
                initialDegradeNotes.add("未提供 repoPath，已自动降级为 DOC_ONLY 纯设计评审模式");
            } else {
                Path candidate = Path.of(request.repoPath().trim()).toAbsolutePath().normalize();
                if (!Files.isDirectory(candidate)) {
                    effectiveMode = RunMode.DOC_ONLY;
                    initialDegradeNotes.add("关联仓库路径不存在或不是目录（" + candidate + "），已自动降级为 DOC_ONLY");
                } else {
                    validatedRepoRoot = candidate;
                }
            }
        }
        String effectiveRepoPath = truncateToLength(
                validatedRepoRoot != null ? validatedRepoRoot.toString() : trimToNull(request.repoPath()),
                MAX_REPO_PATH_LEN);

        boolean latestCompleted = latest != null
                && (TaskStatus.DONE.name().equals(latest.getStatus())
                        || TaskStatus.DEGRADED_DONE.name().equals(latest.getStatus()));
        boolean sameRunMode = latest != null && Objects.equals(latest.getRunMode(), effectiveMode.name());
        boolean sameRepoPath = effectiveMode != RunMode.DOC_WITH_REPO
                || (latest != null && Objects.equals(latest.getRepoPath(), effectiveRepoPath));
        boolean canReuse = latestCompleted
                && !request.force()
                && sameRunMode
                && sameRepoPath;
        if (canReuse) {
            long chunkCount = countChunks(latest.getId());
            long findingCount = countFindings(latest.getId());
            long conflictCount = countConflicts(latest.getId());
            long contradictCount = countContradicts(latest.getId());
            boolean vectorEnabled = countEmbeddedChunks(latest.getId()) > 0;
            SubmitReviewResponse reused = new SubmitReviewResponse(
                    latest.getId(),
                    latest.getDocName(),
                    latest.getDocHash(),
                    latest.getRunVersion(),
                    latest.getRunMode(),
                    latest.getStatus(),
                    latest.getCurrentStage(),
                    true,
                    vectorEnabled,
                    (int) chunkCount,
                    (int) findingCount,
                    (int) conflictCount,
                    (int) contradictCount,
                    latest.getTotalTokens() != null ? latest.getTotalTokens() : 0,
                    parseCanonicalEntities(latest.getCanonicalEntities()),
                    latest.getDegradeNotes());
            return new PreparedTask(null, null, null, List.of(), reused);
        }

        int nextVersion = latest == null ? 1 : latest.getRunVersion() + 1;

        ReviewTaskEntity task = new ReviewTaskEntity();
        task.setDocName(truncateToLength(request.docName().trim(), MAX_DOC_NAME_LEN));
        task.setDocHash(docHash);
        task.setRunVersion(nextVersion);
        task.setRunMode(effectiveMode.name());
        task.setRepoPath(effectiveRepoPath);
        task.setStatus(TaskStatus.RUNNING.name());
        task.setCurrentStage(ReviewStage.S1_PARSE.name());
        task.setTotalTokens(0);
        task.setDroppedFindingCount(0);
        reviewTaskMapper.insert(task);

        return new PreparedTask(task, effectiveMode, validatedRepoRoot, initialDegradeNotes, null);
    }

    private SubmitReviewResponse executePipeline(
            ReviewTaskEntity task,
            String content,
            RunMode effectiveMode,
            Path validatedRepoRoot,
            List<String> initialDegradeNotes,
            AtomicBoolean cancelFlag) {
        List<String> allDegradeNotes = new ArrayList<>(initialDegradeNotes);
        SoftHardTokenBudget budget = new SoftHardTokenBudget(
                properties.getBudget().getSoftLimit(),
                properties.getBudget().getHardLimit());

        try {
            checkCancelled(cancelFlag);
            // S1：AST 分块 + 内存混合索引 + 标准实体词表抽取
            emitEvent(task.getId(), "STAGE_CHANGED", ReviewStage.S1_PARSE.name(), null, "RUNNING",
                    "S1：正在进行 Markdown AST 分块、向量索引与标准实体抽取...", budget, Map.of());
            S1ParseResult s1Result = s1PreparationService.execute(task.getId(), content, budget);
            allDegradeNotes.addAll(s1Result.degradeNotes());
            checkCancelled(cancelFlag);
            emitEvent(task.getId(), "STAGE_CHANGED", ReviewStage.S1_PARSE.name(), null, "DONE",
                    String.format("S1 完成：生成 %d 个分块，抽取 %d 个标准实体", s1Result.chunks().size(), s1Result.entities().size()),
                    budget,
                    Map.of("chunkCount", s1Result.chunks().size(), "entityCount", s1Result.entities().size(), "vectorEnabled", s1Result.vectorEnabled()));

            // S2：虚拟线程四角色并行取证评审
            checkCancelled(cancelFlag);
            updateStage(task.getId(), ReviewStage.S2_REVIEW);
            emitEvent(task.getId(), "STAGE_CHANGED", ReviewStage.S2_REVIEW.name(), null, "RUNNING",
                    "S2：四角色智能体已在虚拟线程并发启动取证评审...", budget, Map.of());
            ReviewContext reviewContext = new ReviewContext(
                    task.getId(),
                    effectiveMode,
                    validatedRepoRoot,
                    s1Result.searchIndex(),
                    s1Result.entities(),
                    budget);
            S2ReviewResult s2Result = s2ParallelReviewService.execute(reviewContext, update -> {
                if (!isCancelled(cancelFlag)) {
                    emitEvent(
                            task.getId(),
                            "ROLE_STATUS",
                            ReviewStage.S2_REVIEW.name(),
                            update.role().name(),
                            update.status(),
                            update.note(),
                            budget,
                            Map.of("findingCount", update.findingCount()));
                }
            });
            checkCancelled(cancelFlag);
            allDegradeNotes.addAll(s2Result.degradeNotes());

            // S3：滑动窗口证据回读校验与严重度降级
            updateStage(task.getId(), ReviewStage.S3_VERIFY);
            emitEvent(task.getId(), "STAGE_CHANGED", ReviewStage.S3_VERIFY.name(), null, "RUNNING",
                    "S3：正在对 " + s2Result.findings().size() + " 条原始发现执行滑动窗口证据回读校验...", budget, Map.of());
            S3VerifyResult s3Result = slidingWindowVerifier.verifyAll(s2Result.findings(), reviewContext);
            checkCancelled(cancelFlag);
            List<ReviewFinding> persistedFindings = persistFindings(task.getId(), s3Result.keptFindings());
            if (s3Result.downgradedCount() > 0 || s3Result.droppedCount() > 0) {
                allDegradeNotes.add(String.format(
                        "证据回读校验：共 %d 条，核验通过 %d 条，降级 %d 条，丢弃低优幻觉 %d 条",
                        s3Result.totalInput(),
                        s3Result.verifiedCount(),
                        s3Result.downgradedCount(),
                        s3Result.droppedCount()));
            }
            emitEvent(task.getId(), "VERIFY_SUMMARY", ReviewStage.S3_VERIFY.name(), null, "DONE",
                    String.format("S3 完成：通过 %d 条，降级 %d 条，丢弃 %d 条",
                            s3Result.verifiedCount(), s3Result.downgradedCount(), s3Result.droppedCount()),
                    budget,
                    Map.of("verified", s3Result.verifiedCount(), "downgraded", s3Result.downgradedCount(), "dropped", s3Result.droppedCount()));

            // S4：基于 Canonical Entity 锚点的冲突聚类与关系判定
            checkCancelled(cancelFlag);
            updateStage(task.getId(), ReviewStage.S4_CLUSTER);
            emitEvent(task.getId(), "STAGE_CHANGED", ReviewStage.S4_CLUSTER.name(), null, "RUNNING",
                    "S4：正在按标准实体锚点进行跨角色冲突聚类...", budget, Map.of());
            S4ClusterResult s4Result = conflictClusterService.clusterAndJudge(persistedFindings, reviewContext);
            checkCancelled(cancelFlag);
            if (s4Result.degradeNote() != null) {
                allDegradeNotes.add(s4Result.degradeNote());
            }
            emitEvent(task.getId(), "CONFLICT_SUMMARY", ReviewStage.S4_CLUSTER.name(), null,
                    s4Result.skippedBySoftLimit() ? "SKIPPED" : "DONE",
                    s4Result.skippedBySoftLimit()
                            ? "已触发 Soft Limit，跳过 S4/S5 冲突质询"
                            : String.format("S4 完成：比对 %d 对，DUPLICATE=%d，COMPLEMENT=%d，CONTRADICT=%d",
                                    s4Result.totalPairsEvaluated(), s4Result.duplicateCount(), s4Result.complementCount(), s4Result.contradictCount()),
                    budget,
                    Map.of("conflictCount", s4Result.allRelations().size(), "contradictCount", s4Result.contradictCount()));

            // S5：针对 CONTRADICT 冲突对发起无状态单轮交叉质询与裁决
            List<ConflictPairResult> finalConflicts = s4Result.allRelations();
            if (!s4Result.skippedBySoftLimit() && s4Result.contradictCount() > 0) {
                checkCancelled(cancelFlag);
                updateStage(task.getId(), ReviewStage.S5_CHALLENGE);
                emitEvent(task.getId(), "STAGE_CHANGED", ReviewStage.S5_CHALLENGE.name(), null, "RUNNING",
                        "S5：正在针对 " + s4Result.contradictCount() + " 对互斥分歧发起无状态单轮交叉质询...", budget, Map.of());
                S5ChallengeResult s5Result = crossChallengeService.challenge(finalConflicts, reviewContext);
                checkCancelled(cancelFlag);
                finalConflicts = s5Result.allRelations();
                allDegradeNotes.addAll(s5Result.degradeNotes());
            }
            checkCancelled(cancelFlag);
            persistConflicts(task.getId(), finalConflicts);

            // S6：共识合并去重与 Markdown 评审报告渲染
            checkCancelled(cancelFlag);
            updateStage(task.getId(), ReviewStage.S6_RENDER);
            emitEvent(task.getId(), "STAGE_CHANGED", ReviewStage.S6_RENDER.name(), null, "RUNNING",
                    "S6：正在执行共识去重合并并渲染最终评审报告...", budget, Map.of());
            int totalTokens = budget.getUsedTokens();
            String reportMarkdown = markdownReportRenderer.render(new ReportContext(
                    task.getId(),
                    task.getDocName(),
                    task.getRunVersion(),
                    effectiveMode,
                    task.getRepoPath(),
                    s1Result.entities(),
                    persistedFindings,
                    finalConflicts,
                    totalTokens,
                    List.copyOf(allDegradeNotes),
                    s4Result.skippedBySoftLimit()));

            checkCancelled(cancelFlag);
            String finalStatus = allDegradeNotes.isEmpty()
                    ? TaskStatus.DONE.name()
                    : TaskStatus.DEGRADED_DONE.name();
            String joinedNotes = allDegradeNotes.isEmpty()
                    ? null
                    : String.join("；", allDegradeNotes);

            ReviewTaskEntity finishUpdate = new ReviewTaskEntity();
            finishUpdate.setId(task.getId());
            finishUpdate.setStatus(finalStatus);
            finishUpdate.setTotalTokens(totalTokens);
            finishUpdate.setDroppedFindingCount(s3Result.droppedCount());
            finishUpdate.setDegradeNotes(joinedNotes);
            finishUpdate.setReportMarkdown(reportMarkdown);
            finishUpdate.setFinishedAt(LocalDateTime.now());
            reviewTaskMapper.updateById(finishUpdate);

            long contradictCount = finalConflicts.stream()
                    .filter(c -> c.verdict() != null && c.verdict().relation() == ConflictRelation.CONTRADICT)
                    .count();

            emitEvent(task.getId(), "TASK_COMPLETED", ReviewStage.S6_RENDER.name(), null, finalStatus,
                    "六阶段评审全部完成，报告已生成", budget,
                    Map.of("findingCount", persistedFindings.size(), "conflictCount", finalConflicts.size(), "contradictCount", contradictCount));

            return new SubmitReviewResponse(
                    task.getId(),
                    task.getDocName(),
                    task.getDocHash(),
                    task.getRunVersion(),
                    effectiveMode.name(),
                    finalStatus,
                    ReviewStage.S6_RENDER.name(),
                    false,
                    s1Result.vectorEnabled(),
                    s1Result.chunks().size(),
                    persistedFindings.size(),
                    finalConflicts.size(),
                    (int) contradictCount,
                    totalTokens,
                    s1Result.entities(),
                    joinedNotes);
        } catch (TaskCancelledException ex) {
            log.info("评审任务已中止, taskId={}", task.getId());
            return null;
        } catch (RuntimeException ex) {
            if (isCancelled(cancelFlag)) {
                log.info("评审任务已中止并退出异常分支, taskId={}", task.getId());
                return null;
            }
            ReviewTaskEntity failUpdate = new ReviewTaskEntity();
            failUpdate.setId(task.getId());
            failUpdate.setStatus(TaskStatus.FAILED.name());
            failUpdate.setDegradeNotes(ex.getMessage());
            failUpdate.setFinishedAt(LocalDateTime.now());
            reviewTaskMapper.updateById(failUpdate);
            emitEvent(task.getId(), "TASK_FAILED", null, null, TaskStatus.FAILED.name(),
                    "评审执行失败: " + ex.getMessage(), budget, Map.of());
            throw ex;
        } finally {
            progressPublisher.complete(task.getId());
        }
    }

    private void checkCancelled(AtomicBoolean cancelFlag) {
        if (isCancelled(cancelFlag)) {
            throw new TaskCancelledException();
        }
    }

    private boolean isCancelled(AtomicBoolean cancelFlag) {
        return (cancelFlag != null && cancelFlag.get()) || Thread.currentThread().isInterrupted();
    }

    private boolean isTerminalStatus(String status) {
        return TaskStatus.DONE.name().equals(status)
                || TaskStatus.DEGRADED_DONE.name().equals(status)
                || TaskStatus.CANCELLED.name().equals(status)
                || TaskStatus.FAILED.name().equals(status);
    }

    private void emitEvent(
            Long taskId,
            String eventType,
            String stage,
            String role,
            String status,
            String message,
            SoftHardTokenBudget budget,
            Map<String, Object> data) {
        if (progressPublisher == null) {
            return;
        }
        progressPublisher.publish(new ReviewProgressEvent(
                taskId,
                eventType,
                stage,
                role,
                status,
                message,
                budget != null ? budget.getUsedTokens() : 0,
                budget != null ? budget.getSoftLimit() : properties.getBudget().getSoftLimit(),
                budget != null ? budget.getHardLimit() : properties.getBudget().getHardLimit(),
                data != null ? data : Map.of(),
                System.currentTimeMillis()));
    }

    public List<ReviewTaskSummaryResponse> listTasks(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        List<ReviewTaskEntity> tasks = reviewTaskMapper.selectList(
                new LambdaQueryWrapper<ReviewTaskEntity>()
                        .orderByDesc(ReviewTaskEntity::getId)
                        .last("LIMIT " + safeLimit));
        return tasks.stream()
                .map(t -> new ReviewTaskSummaryResponse(
                        t.getId(),
                        t.getDocName(),
                        t.getRunVersion() != null ? t.getRunVersion() : 1,
                        t.getRunMode(),
                        t.getStatus(),
                        t.getCurrentStage(),
                        t.getTotalTokens() != null ? t.getTotalTokens() : 0,
                        t.getCreatedAt(),
                        t.getFinishedAt()))
                .toList();
    }

    public ReviewTaskDetailResponse getTaskDetail(Long taskId) {
        ReviewTaskEntity task = requireTask(taskId);
        int chunkCount = (int) countChunks(taskId);
        int findingCount = (int) countFindings(taskId);
        int conflictCount = (int) countConflicts(taskId);
        int contradictCount = (int) countContradicts(taskId);
        return new ReviewTaskDetailResponse(
                task.getId(),
                task.getDocName(),
                task.getDocHash(),
                task.getRunVersion(),
                task.getRunMode(),
                task.getRepoPath(),
                task.getStatus(),
                task.getCurrentStage(),
                chunkCount,
                findingCount,
                conflictCount,
                contradictCount,
                task.getDroppedFindingCount() != null ? task.getDroppedFindingCount() : 0,
                task.getTotalTokens() != null ? task.getTotalTokens() : 0,
                parseCanonicalEntities(task.getCanonicalEntities()),
                task.getDegradeNotes(),
                task.getReportMarkdown(),
                task.getCreatedAt(),
                task.getFinishedAt());
    }

    public List<DocChunkResponse> getTaskChunks(Long taskId) {
        requireTask(taskId);
        List<DocChunkEntity> chunks = docChunkMapper.selectList(
                new LambdaQueryWrapper<DocChunkEntity>()
                        .eq(DocChunkEntity::getTaskId, taskId)
                        .orderByAsc(DocChunkEntity::getSeq));
        return chunks.stream()
                .map(c -> new DocChunkResponse(
                        c.getId(),
                        c.getSeq(),
                        c.getHeadingPath(),
                        c.getContent(),
                        c.getCharStart(),
                        c.getCharEnd(),
                        c.getEmbeddingJson() != null && !c.getEmbeddingJson().isBlank()))
                .toList();
    }

    public List<ReviewFindingResponse> getTaskFindings(Long taskId) {
        requireTask(taskId);
        List<ReviewFindingEntity> entities = reviewFindingMapper.selectList(
                new LambdaQueryWrapper<ReviewFindingEntity>()
                        .eq(ReviewFindingEntity::getTaskId, taskId)
                        .orderByAsc(ReviewFindingEntity::getId));
        return entities.stream()
                .map(e -> new ReviewFindingResponse(
                        e.getId(),
                        e.getRole(),
                        e.getEntityId(),
                        e.getRawSeverity(),
                        e.getFinalSeverity(),
                        e.getClaim(),
                        e.getRationale(),
                        e.getSuggestion(),
                        parseEvidence(e.getEvidence()),
                        Boolean.TRUE.equals(e.getEvidenceVerified()),
                        e.getConfidence(),
                        e.getCreatedAt()))
                .sorted(Comparator
                        .comparingInt((ReviewFindingResponse r) -> severityRank(r.finalSeverity()))
                        .thenComparingLong(ReviewFindingResponse::id))
                .toList();
    }

    public List<ReviewConflictResponse> getTaskConflicts(Long taskId) {
        requireTask(taskId);
        List<ReviewConflictEntity> entities = reviewConflictMapper.selectList(
                new LambdaQueryWrapper<ReviewConflictEntity>()
                        .eq(ReviewConflictEntity::getTaskId, taskId)
                        .orderByAsc(ReviewConflictEntity::getId));
        return entities.stream()
                .map(e -> new ReviewConflictResponse(
                        e.getId(),
                        e.getEntityId(),
                        e.getFindingAId(),
                        e.getFindingBId(),
                        e.getRelation(),
                        e.getJudgeReason(),
                        e.getResStatus(),
                        parseDebate(e.getDebateSummary()),
                        e.getCreatedAt()))
                .toList();
    }

    public List<LlmTelemetryResponse> getTaskTelemetry(Long taskId) {
        requireTask(taskId);
        List<LlmTelemetryLogEntity> logs = llmTelemetryLogMapper.selectList(
                new LambdaQueryWrapper<LlmTelemetryLogEntity>()
                        .eq(LlmTelemetryLogEntity::getTaskId, taskId)
                        .orderByAsc(LlmTelemetryLogEntity::getId));
        return logs.stream()
                .map(l -> new LlmTelemetryResponse(
                        l.getId(),
                        l.getRole(),
                        l.getStage(),
                        l.getModelName(),
                        l.getPromptTokens() != null ? l.getPromptTokens() : 0,
                        l.getOutputTokens() != null ? l.getOutputTokens() : 0,
                        l.getToolCallsCount() != null ? l.getToolCallsCount() : 0,
                        l.getLatencyMs() != null ? l.getLatencyMs() : 0,
                        l.getStatus(),
                        l.getCreatedAt()))
                .toList();
    }

    public String getTaskReport(Long taskId) {
        ReviewTaskEntity task = requireTask(taskId);
        if (task.getReportMarkdown() == null || task.getReportMarkdown().isBlank()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "任务尚未生成评审报告: " + taskId);
        }
        return task.getReportMarkdown();
    }

    private void updateStage(Long taskId, ReviewStage stage) {
        ReviewTaskEntity stageUpdate = new ReviewTaskEntity();
        stageUpdate.setId(taskId);
        stageUpdate.setCurrentStage(stage.name());
        reviewTaskMapper.updateById(stageUpdate);
    }

    private List<ReviewFinding> persistFindings(Long taskId, List<ReviewFinding> findings) {
        List<ReviewFinding> persisted = new ArrayList<>(findings.size());
        for (ReviewFinding finding : findings) {
            ReviewFindingEntity entity = new ReviewFindingEntity();
            entity.setTaskId(taskId);
            entity.setRole(finding.role().name());
            entity.setEntityId(truncateToLength(finding.entityId(), MAX_ENTITY_ID_LEN));
            entity.setRawSeverity(finding.rawSeverity().name());
            entity.setFinalSeverity(finding.finalSeverity().name());
            entity.setClaim(truncateToLength(finding.claim(), MAX_CLAIM_LEN));
            String rationale = finding.rationale();
            if (finding.verificationNote() != null && !finding.verificationNote().isBlank()) {
                rationale = (rationale == null || rationale.isBlank())
                        ? finding.verificationNote()
                        : finding.verificationNote() + "\n" + rationale;
            }
            entity.setRationale(rationale);
            entity.setSuggestion(finding.suggestion());
            entity.setEvidence(serializeJsonOrNull(finding.evidence()));
            entity.setEvidenceVerified(finding.evidenceVerified());
            entity.setConfidence(BigDecimal.valueOf(finding.confidence()).setScale(2, RoundingMode.HALF_UP));
            reviewFindingMapper.insert(entity);
            persisted.add(finding.withId(entity.getId()));
        }
        return List.copyOf(persisted);
    }

    private void persistConflicts(Long taskId, List<ConflictPairResult> conflicts) {
        for (ConflictPairResult conflict : conflicts) {
            if (conflict.findingA().id() == null || conflict.findingB().id() == null) {
                continue;
            }
            ReviewConflictEntity entity = new ReviewConflictEntity();
            entity.setTaskId(taskId);
            entity.setEntityId(conflict.entityId());
            entity.setFindingAId(conflict.findingA().id());
            entity.setFindingBId(conflict.findingB().id());
            entity.setRelation(conflict.verdict().relation().name());
            entity.setJudgeReason(conflict.verdict().reason());
            entity.setResStatus(conflict.resolutionStatus() != null ? conflict.resolutionStatus().name() : null);
            entity.setDebateSummary(serializeJsonOrNull(conflict.debateRecord()));
            reviewConflictMapper.insert(entity);
        }
    }

    private String truncateToLength(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
    }

    private String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private int severityRank(String severity) {
        if (Severity.BLOCKER.name().equals(severity)) {
            return 0;
        }
        if (Severity.SUGGESTION.name().equals(severity)) {
            return 1;
        }
        return 2;
    }

    private String serializeJsonOrNull(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            log.warn("序列化 JSON 失败: {}", ex.getMessage());
            return null;
        }
    }

    private Evidence parseEvidence(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, Evidence.class);
        } catch (Exception ex) {
            log.warn("解析 evidence JSON 失败: {}", ex.getMessage());
            return null;
        }
    }

    private DebateRecord parseDebate(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, DebateRecord.class);
        } catch (Exception ex) {
            log.warn("解析 debate_summary JSON 失败: {}", ex.getMessage());
            return null;
        }
    }

    private ReviewTaskEntity requireTask(Long taskId) {
        ReviewTaskEntity task = reviewTaskMapper.selectById(taskId);
        if (task == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "评审任务不存在: " + taskId);
        }
        return task;
    }

    private ReviewTaskEntity findLatestByHash(String docHash) {
        return reviewTaskMapper.selectOne(
                new LambdaQueryWrapper<ReviewTaskEntity>()
                        .eq(ReviewTaskEntity::getDocHash, docHash)
                        .orderByDesc(ReviewTaskEntity::getRunVersion)
                        .last("LIMIT 1"));
    }

    private long countChunks(Long taskId) {
        return docChunkMapper.selectCount(
                new LambdaQueryWrapper<DocChunkEntity>().eq(DocChunkEntity::getTaskId, taskId));
    }

    private long countFindings(Long taskId) {
        return reviewFindingMapper.selectCount(
                new LambdaQueryWrapper<ReviewFindingEntity>().eq(ReviewFindingEntity::getTaskId, taskId));
    }

    private long countConflicts(Long taskId) {
        return reviewConflictMapper.selectCount(
                new LambdaQueryWrapper<ReviewConflictEntity>().eq(ReviewConflictEntity::getTaskId, taskId));
    }

    private long countContradicts(Long taskId) {
        return reviewConflictMapper.selectCount(
                new LambdaQueryWrapper<ReviewConflictEntity>()
                        .eq(ReviewConflictEntity::getTaskId, taskId)
                        .eq(ReviewConflictEntity::getRelation, ConflictRelation.CONTRADICT.name()));
    }

    private long countEmbeddedChunks(Long taskId) {
        return docChunkMapper.selectCount(
                new LambdaQueryWrapper<DocChunkEntity>()
                        .eq(DocChunkEntity::getTaskId, taskId)
                        .isNotNull(DocChunkEntity::getEmbeddingJson));
    }

    private List<CanonicalEntity> parseCanonicalEntities(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {
            });
        } catch (Exception ex) {
            log.warn("解析 canonical_entities JSON 失败: {}", ex.getMessage());
            return List.of();
        }
    }

    static String sha256Hex(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(content.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private record PreparedTask(
            ReviewTaskEntity task,
            RunMode effectiveMode,
            Path validatedRepoRoot,
            List<String> initialDegradeNotes,
            SubmitReviewResponse reusedResponse
    ) {
    }

    private static final class RunningTaskHandle {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        volatile Future<?> future;
    }

    private static final class TaskCancelledException extends RuntimeException {
    }
}
