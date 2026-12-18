package com.reviewboard.orchestrator;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.reviewboard.api.dto.*;
import com.reviewboard.api.dto.ReviewDtos.*;
import com.reviewboard.config.ReviewBoardProperties;
import com.reviewboard.conflict.*;
import com.reviewboard.domain.enums.*;
import com.reviewboard.domain.model.*;
import com.reviewboard.infrastructure.budget.SoftHardTokenBudget;
import com.reviewboard.infrastructure.persistence.entity.*;
import com.reviewboard.infrastructure.persistence.mapper.*;
import com.reviewboard.infrastructure.util.ReviewUtils;
import com.reviewboard.pipeline.s1.S1ParseResult;
import com.reviewboard.pipeline.s2.*;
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
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

@Slf4j
@Service
public class ReviewTaskService {

    private static final int MAX_DOC_NAME_LEN = 255;
    private static final int MAX_REPO_PATH_LEN = 500;
    private static final int MAX_CLAIM_LEN = 1000;
    private static final int MAX_ENTITY_ID_LEN = 30;
    private static final TypeReference<List<CanonicalEntity>> ENTITY_LIST_TYPE = new TypeReference<>() {};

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
            ReviewTaskMapper reviewTaskMapper, DocChunkMapper docChunkMapper,
            ReviewFindingMapper reviewFindingMapper, ReviewConflictMapper reviewConflictMapper,
            LlmTelemetryLogMapper llmTelemetryLogMapper, S1PreparationService s1PreparationService,
            S2ParallelReviewService s2ParallelReviewService, SlidingWindowVerifier slidingWindowVerifier,
            ConflictClusterService conflictClusterService, CrossChallengeService crossChallengeService,
            MarkdownReportRenderer markdownReportRenderer, ReviewProgressPublisher progressPublisher,
            ReviewBoardProperties properties, ObjectMapper objectMapper,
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
        PreparedTask p = prepareOrReuseTask(request);
        if (p.reusedResponse() != null) return p.reusedResponse();
        return executePipeline(p.task(), request.content(), p.effectiveMode(), p.validatedRepoRoot(),
                p.initialDegradeNotes(), new AtomicBoolean(false));
    }

    public SubmitReviewResponse submitReviewAsync(SubmitReviewRequest request) {
        PreparedTask p = prepareOrReuseTask(request);
        if (p.reusedResponse() != null) return p.reusedResponse();
        ReviewTaskEntity task = p.task();
        RunningTaskHandle handle = new RunningTaskHandle();
        runningTasks.put(task.getId(), handle);
        handle.future = virtualThreadExecutor.submit(() -> {
            try {
                executePipeline(task, request.content(), p.effectiveMode(), p.validatedRepoRoot(),
                        p.initialDegradeNotes(), handle.cancelled);
            } catch (Exception ex) {
                if (!isCancelled(handle.cancelled)) log.error("异步评审任务执行失败, taskId={}: {}", task.getId(), ex.getMessage(), ex);
            } finally {
                runningTasks.remove(task.getId(), handle);
            }
        });
        String notes = p.initialDegradeNotes().isEmpty() ? null : String.join("；", p.initialDegradeNotes());
        return new SubmitReviewResponse(task.getId(), task.getDocName(), task.getDocHash(), task.getRunVersion(),
                task.getRunMode(), TaskStatus.RUNNING.name(), ReviewStage.S1_PARSE.name(),
                false, false, 0, 0, 0, 0, 0, List.of(), notes);
    }

    public CancelReviewResponse cancelTask(Long taskId) {
        ReviewTaskEntity task = requireTask(taskId);
        if (TaskStatus.CANCELLED.name().equals(task.getStatus())) {
            return new CancelReviewResponse(taskId, TaskStatus.CANCELLED.name(), "任务已中止");
        }
        if (TaskStatus.isTerminal(task.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "任务已结束，无法中止: " + task.getStatus());
        }
        RunningTaskHandle handle = runningTasks.get(taskId);
        if (handle != null) {
            handle.cancelled.set(true);
            if (handle.future != null) handle.future.cancel(true);
        }
        updateTask(taskId, u -> {
            u.setStatus(TaskStatus.CANCELLED.name());
            u.setDegradeNotes("已手动中止评审");
            u.setFinishedAt(LocalDateTime.now());
        });
        emitEvent(taskId, "TASK_CANCELLED", task.getCurrentStage(), null, TaskStatus.CANCELLED.name(), "评审已被手动中止", null, Map.of());
        if (progressPublisher != null) progressPublisher.complete(taskId);
        return new CancelReviewResponse(taskId, TaskStatus.CANCELLED.name(), "已中止评审");
    }

    @Transactional
    public BatchDeleteTasksResponse deleteTasks(List<Long> rawTaskIds) {
        if (rawTaskIds == null || rawTaskIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "taskIds 不能为空");
        }
        List<Long> ids = rawTaskIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "taskIds 不能为空");
        if (ids.size() > 100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单次最多删除 100 条任务");

        List<ReviewTaskEntity> existing = reviewTaskMapper.selectBatchIds(ids);
        for (ReviewTaskEntity task : existing) {
            if (TaskStatus.isActive(task.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "包含正在评审中的任务（#" + task.getId() + "），请先中止后再删除");
            }
        }
        List<Long> existingIds = existing.stream().map(ReviewTaskEntity::getId).toList();
        if (!existingIds.isEmpty()) {
            llmTelemetryLogMapper.delete(new LambdaQueryWrapper<LlmTelemetryLogEntity>().in(LlmTelemetryLogEntity::getTaskId, existingIds));
            reviewConflictMapper.delete(new LambdaQueryWrapper<ReviewConflictEntity>().in(ReviewConflictEntity::getTaskId, existingIds));
            reviewFindingMapper.delete(new LambdaQueryWrapper<ReviewFindingEntity>().in(ReviewFindingEntity::getTaskId, existingIds));
            docChunkMapper.delete(new LambdaQueryWrapper<DocChunkEntity>().in(DocChunkEntity::getTaskId, existingIds));
            reviewTaskMapper.deleteBatchIds(existingIds);
            if (progressPublisher != null) existingIds.forEach(progressPublisher::clearHistory);
        }
        return new BatchDeleteTasksResponse(existingIds.size(), existingIds);
    }

    public SseEmitter subscribeTaskEvents(Long taskId) {
        return progressPublisher.subscribe(taskId, TaskStatus.isTerminal(requireTask(taskId).getStatus()));
    }

    private PreparedTask prepareOrReuseTask(SubmitReviewRequest req) {
        String docHash = sha256Hex(req.content());
        ReviewTaskEntity latest = reviewTaskMapper.selectOne(new LambdaQueryWrapper<ReviewTaskEntity>()
                .eq(ReviewTaskEntity::getDocHash, docHash)
                .orderByDesc(ReviewTaskEntity::getRunVersion).last("LIMIT 1"));

        List<String> notes = new ArrayList<>();
        RunMode effectiveMode = req.runMode() != null ? req.runMode() : RunMode.DOC_ONLY;
        Path validatedRepoRoot = null;
        if (effectiveMode == RunMode.DOC_WITH_REPO) {
            if (req.repoPath() == null || req.repoPath().isBlank()) {
                effectiveMode = RunMode.DOC_ONLY;
                notes.add("未提供 repoPath，已自动降级为 DOC_ONLY 纯设计评审模式");
            } else {
                Path candidate = Path.of(req.repoPath().trim()).toAbsolutePath().normalize();
                if (!Files.isDirectory(candidate)) {
                    effectiveMode = RunMode.DOC_ONLY;
                    notes.add("关联仓库路径不存在或不是目录（" + candidate + "），已自动降级为 DOC_ONLY");
                } else {
                    validatedRepoRoot = candidate;
                }
            }
        }
        String effectiveRepoPath = ReviewUtils.truncate(
                validatedRepoRoot != null ? validatedRepoRoot.toString() : ReviewUtils.blankToNull(req.repoPath()), MAX_REPO_PATH_LEN);

        boolean canReuse = latest != null && !req.force()
                && (TaskStatus.DONE.name().equals(latest.getStatus()) || TaskStatus.DEGRADED_DONE.name().equals(latest.getStatus()))
                && Objects.equals(latest.getRunMode(), effectiveMode.name())
                && (effectiveMode != RunMode.DOC_WITH_REPO || Objects.equals(latest.getRepoPath(), effectiveRepoPath));
        if (canReuse) {
            Long id = latest.getId();
            SubmitReviewResponse reused = new SubmitReviewResponse(
                    id, latest.getDocName(), latest.getDocHash(), latest.getRunVersion(), latest.getRunMode(),
                    latest.getStatus(), latest.getCurrentStage(), true, countEmbeddedChunks(id) > 0,
                    (int) countChunks(id), (int) countFindings(id), (int) countConflicts(id), (int) countContradicts(id),
                    nvl(latest.getTotalTokens()), parseEntities(latest.getCanonicalEntities()), latest.getDegradeNotes());
            return new PreparedTask(null, null, null, List.of(), reused);
        }

        ReviewTaskEntity task = new ReviewTaskEntity();
        task.setDocName(ReviewUtils.truncate(req.docName().trim(), MAX_DOC_NAME_LEN));
        task.setDocHash(docHash);
        task.setRunVersion(latest == null ? 1 : latest.getRunVersion() + 1);
        task.setRunMode(effectiveMode.name());
        task.setRepoPath(effectiveRepoPath);
        task.setStatus(TaskStatus.RUNNING.name());
        task.setCurrentStage(ReviewStage.S1_PARSE.name());
        task.setTotalTokens(0);
        task.setDroppedFindingCount(0);
        reviewTaskMapper.insert(task);
        return new PreparedTask(task, effectiveMode, validatedRepoRoot, notes, null);
    }

    private SubmitReviewResponse executePipeline(
            ReviewTaskEntity task, String content, RunMode mode, Path repoRoot,
            List<String> initialNotes, AtomicBoolean cancelFlag) {
        List<String> notes = new ArrayList<>(initialNotes);
        SoftHardTokenBudget budget = new SoftHardTokenBudget(properties.getBudget().getSoftLimit(), properties.getBudget().getHardLimit());
        Long taskId = task.getId();

        try {
            checkCancelled(cancelFlag);
            emitEvent(taskId, "STAGE_CHANGED", ReviewStage.S1_PARSE.name(), null, "RUNNING",
                    "S1：正在进行 Markdown AST 分块、向量索引与标准实体抽取...", budget, Map.of());
            S1ParseResult s1 = s1PreparationService.execute(taskId, content, budget);
            notes.addAll(s1.degradeNotes());
            checkCancelled(cancelFlag);
            emitEvent(taskId, "STAGE_CHANGED", ReviewStage.S1_PARSE.name(), null, "DONE",
                    String.format("S1 完成：生成 %d 个分块，抽取 %d 个标准实体", s1.chunks().size(), s1.entities().size()),
                    budget, Map.of("chunkCount", s1.chunks().size(), "entityCount", s1.entities().size(), "vectorEnabled", s1.vectorEnabled()));

            checkCancelled(cancelFlag);
            advanceStage(taskId, ReviewStage.S2_REVIEW, "S2：四角色智能体已在虚拟线程并发启动取证评审...", budget);
            ReviewContext ctx = new ReviewContext(taskId, mode, repoRoot, s1.searchIndex(), s1.entities(), budget);
            S2ReviewResult s2 = s2ParallelReviewService.execute(ctx, u -> {
                if (!isCancelled(cancelFlag)) {
                    emitEvent(taskId, "ROLE_STATUS", ReviewStage.S2_REVIEW.name(), u.role().name(),
                            u.status(), u.note(), budget, Map.of("findingCount", u.findingCount()));
                }
            });
            checkCancelled(cancelFlag);
            notes.addAll(s2.degradeNotes());

            advanceStage(taskId, ReviewStage.S3_VERIFY,
                    "S3：正在对 " + s2.findings().size() + " 条原始发现执行滑动窗口证据回读校验...", budget);
            S3VerifyResult s3 = slidingWindowVerifier.verifyAll(s2.findings(), ctx);
            checkCancelled(cancelFlag);
            List<ReviewFinding> persistedFindings = persistFindings(taskId, s3.keptFindings());
            if (s3.downgradedCount() > 0 || s3.droppedCount() > 0) {
                notes.add(String.format("证据回读校验：共 %d 条，核验通过 %d 条，降级 %d 条，丢弃低优幻觉 %d 条",
                        s3.totalInput(), s3.verifiedCount(), s3.downgradedCount(), s3.droppedCount()));
            }
            emitEvent(taskId, "VERIFY_SUMMARY", ReviewStage.S3_VERIFY.name(), null, "DONE",
                    String.format("S3 完成：通过 %d 条，降级 %d 条，丢弃 %d 条", s3.verifiedCount(), s3.downgradedCount(), s3.droppedCount()),
                    budget, Map.of("verified", s3.verifiedCount(), "downgraded", s3.downgradedCount(), "dropped", s3.droppedCount()));

            checkCancelled(cancelFlag);
            advanceStage(taskId, ReviewStage.S4_CLUSTER, "S4：正在按标准实体锚点进行跨角色冲突聚类...", budget);
            S4ClusterResult s4 = conflictClusterService.clusterAndJudge(persistedFindings, ctx);
            checkCancelled(cancelFlag);
            if (s4.degradeNote() != null) notes.add(s4.degradeNote());
            emitEvent(taskId, "CONFLICT_SUMMARY", ReviewStage.S4_CLUSTER.name(), null,
                    s4.skippedBySoftLimit() ? "SKIPPED" : "DONE",
                    s4.skippedBySoftLimit() ? "已触发 Soft Limit，跳过 S4/S5 冲突质询"
                            : String.format("S4 完成：比对 %d 对，DUPLICATE=%d，COMPLEMENT=%d，CONTRADICT=%d",
                                    s4.totalPairsEvaluated(), s4.duplicateCount(), s4.complementCount(), s4.contradictCount()),
                    budget, Map.of("conflictCount", s4.allRelations().size(), "contradictCount", s4.contradictCount()));

            List<ConflictPairResult> finalConflicts = s4.allRelations();
            if (!s4.skippedBySoftLimit() && s4.contradictCount() > 0) {
                checkCancelled(cancelFlag);
                advanceStage(taskId, ReviewStage.S5_CHALLENGE,
                        "S5：正在针对 " + s4.contradictCount() + " 对互斥分歧发起无状态单轮交叉质询...", budget);
                S5ChallengeResult s5 = crossChallengeService.challenge(finalConflicts, ctx);
                checkCancelled(cancelFlag);
                finalConflicts = s5.allRelations();
                notes.addAll(s5.degradeNotes());
            }
            checkCancelled(cancelFlag);
            persistConflicts(taskId, finalConflicts);

            checkCancelled(cancelFlag);
            advanceStage(taskId, ReviewStage.S6_RENDER, "S6：正在执行共识去重合并并渲染最终评审报告...", budget);
            int totalTokens = budget.getUsedTokens();
            String reportMd = markdownReportRenderer.render(new ReportContext(
                    taskId, task.getDocName(), task.getRunVersion(), mode, task.getRepoPath(),
                    s1.entities(), persistedFindings, finalConflicts, totalTokens, List.copyOf(notes), s4.skippedBySoftLimit()));

            checkCancelled(cancelFlag);
            String finalStatus = notes.isEmpty() ? TaskStatus.DONE.name() : TaskStatus.DEGRADED_DONE.name();
            String joinedNotes = notes.isEmpty() ? null : String.join("；", notes);
            updateTask(taskId, u -> {
                u.setStatus(finalStatus);
                u.setTotalTokens(totalTokens);
                u.setDroppedFindingCount(s3.droppedCount());
                u.setDegradeNotes(joinedNotes);
                u.setReportMarkdown(reportMd);
                u.setFinishedAt(LocalDateTime.now());
            });

            long contradictCount = finalConflicts.stream()
                    .filter(c -> c.verdict() != null && c.verdict().relation() == ConflictRelation.CONTRADICT).count();
            emitEvent(taskId, "TASK_COMPLETED", ReviewStage.S6_RENDER.name(), null, finalStatus, "六阶段评审全部完成，报告已生成",
                    budget, Map.of("findingCount", persistedFindings.size(), "conflictCount", finalConflicts.size(), "contradictCount", contradictCount));

            return new SubmitReviewResponse(taskId, task.getDocName(), task.getDocHash(), task.getRunVersion(),
                    mode.name(), finalStatus, ReviewStage.S6_RENDER.name(), false, s1.vectorEnabled(),
                    s1.chunks().size(), persistedFindings.size(), finalConflicts.size(), (int) contradictCount,
                    totalTokens, s1.entities(), joinedNotes);
        } catch (TaskCancelledException ex) {
            log.info("评审任务已中止, taskId={}", taskId);
            return null;
        } catch (RuntimeException ex) {
            if (isCancelled(cancelFlag)) {
                log.info("评审任务已中止并退出异常分支, taskId={}", taskId);
                return null;
            }
            updateTask(taskId, u -> {
                u.setStatus(TaskStatus.FAILED.name());
                u.setDegradeNotes(ex.getMessage());
                u.setFinishedAt(LocalDateTime.now());
            });
            emitEvent(taskId, "TASK_FAILED", null, null, TaskStatus.FAILED.name(), "评审执行失败: " + ex.getMessage(), budget, Map.of());
            throw ex;
        } finally {
            if (progressPublisher != null) progressPublisher.complete(taskId);
        }
    }

    private void advanceStage(Long taskId, ReviewStage stage, String msg, SoftHardTokenBudget budget) {
        updateTask(taskId, u -> u.setCurrentStage(stage.name()));
        emitEvent(taskId, "STAGE_CHANGED", stage.name(), null, "RUNNING", msg, budget, Map.of());
    }

    private void updateTask(Long taskId, Consumer<ReviewTaskEntity> mutator) {
        ReviewTaskEntity u = new ReviewTaskEntity();
        u.setId(taskId);
        mutator.accept(u);
        reviewTaskMapper.updateById(u);
    }

    private void checkCancelled(AtomicBoolean flag) {
        if (isCancelled(flag)) throw new TaskCancelledException();
    }

    private boolean isCancelled(AtomicBoolean flag) {
        return (flag != null && flag.get()) || Thread.currentThread().isInterrupted();
    }

    private void emitEvent(Long taskId, String type, String stage, String role, String status, String msg,
                           SoftHardTokenBudget budget, Map<String, Object> data) {
        if (progressPublisher == null) return;
        progressPublisher.publish(new ReviewProgressEvent(
                taskId, type, stage, role, status, msg,
                budget != null ? budget.getUsedTokens() : 0,
                budget != null ? budget.getSoftLimit() : properties.getBudget().getSoftLimit(),
                budget != null ? budget.getHardLimit() : properties.getBudget().getHardLimit(),
                data != null ? data : Map.of(), System.currentTimeMillis()));
    }

    public List<ReviewTaskSummaryResponse> listTasks(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        return reviewTaskMapper.selectList(new LambdaQueryWrapper<ReviewTaskEntity>()
                        .orderByDesc(ReviewTaskEntity::getId).last("LIMIT " + safeLimit))
                .stream().map(t -> new ReviewTaskSummaryResponse(
                        t.getId(), t.getDocName(), t.getRunVersion() != null ? t.getRunVersion() : 1,
                        t.getRunMode(), t.getStatus(), t.getCurrentStage(), nvl(t.getTotalTokens()),
                        t.getCreatedAt(), t.getFinishedAt()))
                .toList();
    }

    public ReviewTaskDetailResponse getTaskDetail(Long taskId) {
        ReviewTaskEntity t = requireTask(taskId);
        return new ReviewTaskDetailResponse(
                t.getId(), t.getDocName(), t.getDocHash(), t.getRunVersion(), t.getRunMode(), t.getRepoPath(),
                t.getStatus(), t.getCurrentStage(), (int) countChunks(taskId), (int) countFindings(taskId),
                (int) countConflicts(taskId), (int) countContradicts(taskId), nvl(t.getDroppedFindingCount()),
                nvl(t.getTotalTokens()), parseEntities(t.getCanonicalEntities()), t.getDegradeNotes(),
                t.getReportMarkdown(), t.getCreatedAt(), t.getFinishedAt());
    }

    public List<DocChunkResponse> getTaskChunks(Long taskId) {
        requireTask(taskId);
        return docChunkMapper.selectList(new LambdaQueryWrapper<DocChunkEntity>()
                        .eq(DocChunkEntity::getTaskId, taskId).orderByAsc(DocChunkEntity::getSeq))
                .stream().map(c -> new DocChunkResponse(c.getId(), c.getSeq(), c.getHeadingPath(), c.getContent(),
                        c.getCharStart(), c.getCharEnd(), c.getEmbeddingJson() != null && !c.getEmbeddingJson().isBlank()))
                .toList();
    }

    public List<ReviewFindingResponse> getTaskFindings(Long taskId) {
        requireTask(taskId);
        return reviewFindingMapper.selectList(new LambdaQueryWrapper<ReviewFindingEntity>()
                        .eq(ReviewFindingEntity::getTaskId, taskId).orderByAsc(ReviewFindingEntity::getId))
                .stream().map(e -> new ReviewFindingResponse(
                        e.getId(), e.getRole(), e.getEntityId(), e.getRawSeverity(), e.getFinalSeverity(),
                        e.getClaim(), e.getRationale(), e.getSuggestion(), readJsonOrNull(e.getEvidence(), Evidence.class),
                        Boolean.TRUE.equals(e.getEvidenceVerified()), e.getConfidence(), e.getCreatedAt()))
                .sorted(Comparator.comparingInt((ReviewFindingResponse r) -> Severity.rank(r.finalSeverity()))
                        .thenComparingLong(ReviewFindingResponse::id))
                .toList();
    }

    public List<ReviewConflictResponse> getTaskConflicts(Long taskId) {
        requireTask(taskId);
        return reviewConflictMapper.selectList(new LambdaQueryWrapper<ReviewConflictEntity>()
                        .eq(ReviewConflictEntity::getTaskId, taskId).orderByAsc(ReviewConflictEntity::getId))
                .stream().map(e -> new ReviewConflictResponse(
                        e.getId(), e.getEntityId(), e.getFindingAId(), e.getFindingBId(), e.getRelation(),
                        e.getJudgeReason(), e.getResStatus(), readJsonOrNull(e.getDebateSummary(), DebateRecord.class), e.getCreatedAt()))
                .toList();
    }

    public List<LlmTelemetryResponse> getTaskTelemetry(Long taskId) {
        requireTask(taskId);
        return llmTelemetryLogMapper.selectList(new LambdaQueryWrapper<LlmTelemetryLogEntity>()
                        .eq(LlmTelemetryLogEntity::getTaskId, taskId).orderByAsc(LlmTelemetryLogEntity::getId))
                .stream().map(l -> new LlmTelemetryResponse(
                        l.getId(), l.getRole(), l.getStage(), l.getModelName(), nvl(l.getPromptTokens()),
                        nvl(l.getOutputTokens()), nvl(l.getToolCallsCount()), nvl(l.getLatencyMs()), l.getStatus(), l.getCreatedAt()))
                .toList();
    }

    public String getTaskReport(Long taskId) {
        String report = requireTask(taskId).getReportMarkdown();
        if (report == null || report.isBlank()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "任务尚未生成评审报告: " + taskId);
        }
        return report;
    }

    private List<ReviewFinding> persistFindings(Long taskId, List<ReviewFinding> findings) {
        List<ReviewFinding> persisted = new ArrayList<>(findings.size());
        for (ReviewFinding f : findings) {
            ReviewFindingEntity e = new ReviewFindingEntity();
            e.setTaskId(taskId);
            e.setRole(f.role().name());
            e.setEntityId(ReviewUtils.truncate(f.entityId(), MAX_ENTITY_ID_LEN));
            e.setRawSeverity(f.rawSeverity().name());
            e.setFinalSeverity(f.finalSeverity().name());
            e.setClaim(ReviewUtils.truncate(f.claim(), MAX_CLAIM_LEN));
            String rationale = f.rationale();
            if (f.verificationNote() != null && !f.verificationNote().isBlank()) {
                rationale = (rationale == null || rationale.isBlank()) ? f.verificationNote() : f.verificationNote() + "\n" + rationale;
            }
            e.setRationale(rationale);
            e.setSuggestion(f.suggestion());
            e.setEvidence(toJsonOrNull(f.evidence()));
            e.setEvidenceVerified(f.evidenceVerified());
            e.setConfidence(BigDecimal.valueOf(f.confidence()).setScale(2, RoundingMode.HALF_UP));
            reviewFindingMapper.insert(e);
            persisted.add(f.withId(e.getId()));
        }
        return List.copyOf(persisted);
    }

    private void persistConflicts(Long taskId, List<ConflictPairResult> conflicts) {
        for (ConflictPairResult c : conflicts) {
            if (c.findingA().id() == null || c.findingB().id() == null) continue;
            ReviewConflictEntity e = new ReviewConflictEntity();
            e.setTaskId(taskId);
            e.setEntityId(c.entityId());
            e.setFindingAId(c.findingA().id());
            e.setFindingBId(c.findingB().id());
            e.setRelation(c.verdict().relation().name());
            e.setJudgeReason(c.verdict().reason());
            e.setResStatus(c.resolutionStatus() != null ? c.resolutionStatus().name() : null);
            e.setDebateSummary(toJsonOrNull(c.debateRecord()));
            reviewConflictMapper.insert(e);
        }
    }

    private String toJsonOrNull(Object value) {
        if (value == null) return null;
        try { return objectMapper.writeValueAsString(value); }
        catch (JsonProcessingException ex) { log.warn("序列化 JSON 失败: {}", ex.getMessage()); return null; }
    }

    private <T> T readJsonOrNull(String json, Class<T> type) {
        if (json == null || json.isBlank()) return null;
        try { return objectMapper.readValue(json, type); }
        catch (Exception ex) { log.warn("解析 {} JSON 失败: {}", type.getSimpleName(), ex.getMessage()); return null; }
    }

    private List<CanonicalEntity> parseEntities(String json) {
        if (json == null || json.isBlank()) return List.of();
        try { return objectMapper.readValue(json, ENTITY_LIST_TYPE); }
        catch (Exception ex) { log.warn("解析 canonical_entities JSON 失败: {}", ex.getMessage()); return List.of(); }
    }

    private ReviewTaskEntity requireTask(Long taskId) {
        ReviewTaskEntity task = reviewTaskMapper.selectById(taskId);
        if (task == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "评审任务不存在: " + taskId);
        return task;
    }

    private long countChunks(Long taskId) {
        return docChunkMapper.selectCount(new LambdaQueryWrapper<DocChunkEntity>().eq(DocChunkEntity::getTaskId, taskId));
    }

    private long countEmbeddedChunks(Long taskId) {
        return docChunkMapper.selectCount(new LambdaQueryWrapper<DocChunkEntity>()
                .eq(DocChunkEntity::getTaskId, taskId).isNotNull(DocChunkEntity::getEmbeddingJson));
    }

    private long countFindings(Long taskId) {
        return reviewFindingMapper.selectCount(new LambdaQueryWrapper<ReviewFindingEntity>().eq(ReviewFindingEntity::getTaskId, taskId));
    }

    private long countConflicts(Long taskId) {
        return reviewConflictMapper.selectCount(new LambdaQueryWrapper<ReviewConflictEntity>().eq(ReviewConflictEntity::getTaskId, taskId));
    }

    private long countContradicts(Long taskId) {
        return reviewConflictMapper.selectCount(new LambdaQueryWrapper<ReviewConflictEntity>()
                .eq(ReviewConflictEntity::getTaskId, taskId).eq(ReviewConflictEntity::getRelation, ConflictRelation.CONTRADICT.name()));
    }

    private int nvl(Integer val) { return val != null ? val : 0; }

    static String sha256Hex(String content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    private record PreparedTask(ReviewTaskEntity task, RunMode effectiveMode, Path validatedRepoRoot,
                                List<String> initialDegradeNotes, SubmitReviewResponse reusedResponse) {}

    private static final class RunningTaskHandle {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        volatile Future<?> future;
    }

    private static final class TaskCancelledException extends RuntimeException {}
}
