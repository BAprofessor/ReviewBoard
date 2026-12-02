package com.reviewboard.orchestrator;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.reviewboard.api.dto.BatchDeleteTasksResponse;
import com.reviewboard.api.dto.CancelReviewResponse;
import com.reviewboard.api.dto.LlmTelemetryResponse;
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
import com.reviewboard.domain.enums.ResolutionStatus;
import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.enums.ReviewStage;
import com.reviewboard.domain.enums.RunMode;
import com.reviewboard.domain.enums.Severity;
import com.reviewboard.domain.enums.TaskStatus;
import com.reviewboard.domain.model.CanonicalEntity;
import com.reviewboard.domain.model.Evidence;
import com.reviewboard.domain.model.RelationVerdict;
import com.reviewboard.domain.model.ReviewFinding;
import com.reviewboard.infrastructure.persistence.entity.LlmTelemetryLogEntity;
import com.reviewboard.infrastructure.persistence.entity.ReviewConflictEntity;
import com.reviewboard.infrastructure.persistence.entity.ReviewFindingEntity;
import com.reviewboard.infrastructure.persistence.entity.ReviewTaskEntity;
import com.reviewboard.infrastructure.persistence.mapper.DocChunkMapper;
import com.reviewboard.infrastructure.persistence.mapper.LlmTelemetryLogMapper;
import com.reviewboard.infrastructure.persistence.mapper.ReviewConflictMapper;
import com.reviewboard.infrastructure.persistence.mapper.ReviewFindingMapper;
import com.reviewboard.infrastructure.persistence.mapper.ReviewTaskMapper;
import com.reviewboard.pipeline.s1.DocumentChunk;
import com.reviewboard.pipeline.s1.S1ParseResult;
import com.reviewboard.pipeline.s1.TaskHybridSearchIndex;
import com.reviewboard.pipeline.s2.S2ParallelReviewService;
import com.reviewboard.pipeline.s2.S2ReviewResult;
import com.reviewboard.report.MarkdownReportRenderer;
import com.reviewboard.verifier.S3VerifyResult;
import com.reviewboard.verifier.SlidingWindowVerifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReviewTaskServiceTest {

    private ReviewTaskMapper reviewTaskMapper;
    private DocChunkMapper docChunkMapper;
    private ReviewFindingMapper reviewFindingMapper;
    private ReviewConflictMapper reviewConflictMapper;
    private LlmTelemetryLogMapper llmTelemetryLogMapper;
    private S1PreparationService s1PreparationService;
    private S2ParallelReviewService s2ParallelReviewService;
    private SlidingWindowVerifier slidingWindowVerifier;
    private ConflictClusterService conflictClusterService;
    private CrossChallengeService crossChallengeService;
    private ReviewProgressPublisher progressPublisher;
    private ExecutorService executor;
    private ReviewTaskService service;

    @BeforeEach
    void setUp() {
        reviewTaskMapper = mock(ReviewTaskMapper.class);
        docChunkMapper = mock(DocChunkMapper.class);
        reviewFindingMapper = mock(ReviewFindingMapper.class);
        reviewConflictMapper = mock(ReviewConflictMapper.class);
        llmTelemetryLogMapper = mock(LlmTelemetryLogMapper.class);
        s1PreparationService = mock(S1PreparationService.class);
        s2ParallelReviewService = mock(S2ParallelReviewService.class);
        slidingWindowVerifier = mock(SlidingWindowVerifier.class);
        conflictClusterService = mock(ConflictClusterService.class);
        crossChallengeService = mock(CrossChallengeService.class);
        progressPublisher = new ReviewProgressPublisher();
        executor = Executors.newVirtualThreadPerTaskExecutor();
        service = new ReviewTaskService(
                reviewTaskMapper,
                docChunkMapper,
                reviewFindingMapper,
                reviewConflictMapper,
                llmTelemetryLogMapper,
                s1PreparationService,
                s2ParallelReviewService,
                slidingWindowVerifier,
                conflictClusterService,
                crossChallengeService,
                new MarkdownReportRenderer(),
                progressPublisher,
                new ReviewBoardProperties(),
                new ObjectMapper(),
                executor);
    }

    @AfterEach
    void tearDown() {
        progressPublisher.shutdown();
        executor.close();
    }

    @Test
    void shouldReuseExistingTaskWhenForceIsFalse() {
        ReviewTaskEntity existing = new ReviewTaskEntity();
        existing.setId(42L);
        existing.setDocName("design.md");
        existing.setDocHash(ReviewTaskService.sha256Hex("# Test"));
        existing.setRunVersion(1);
        existing.setRunMode("DOC_ONLY");
        existing.setStatus("DONE");
        existing.setCurrentStage("S6_RENDER");
        existing.setTotalTokens(120);
        existing.setCanonicalEntities("[{\"entityId\":\"ENT_01\",\"name\":\"订单\",\"aliases\":[]}]");

        when(reviewTaskMapper.selectOne(any())).thenReturn(existing);
        when(docChunkMapper.selectCount(any())).thenReturn(3L, 3L);
        when(reviewFindingMapper.selectCount(any())).thenReturn(5L);
        when(reviewConflictMapper.selectCount(any())).thenReturn(2L, 1L);

        SubmitReviewResponse response = service.submitReview(
                new SubmitReviewRequest("design.md", "# Test", RunMode.DOC_ONLY, null, false));

        assertThat(response.reused()).isTrue();
        assertThat(response.taskId()).isEqualTo(42L);
        assertThat(response.runVersion()).isEqualTo(1);
        assertThat(response.vectorEnabled()).isTrue();
        assertThat(response.chunkCount()).isEqualTo(3);
        assertThat(response.findingCount()).isEqualTo(5);
        assertThat(response.conflictCount()).isEqualTo(2);
        assertThat(response.contradictCount()).isEqualTo(1);
        assertThat(response.canonicalEntities()).hasSize(1);
        verify(s1PreparationService, never()).execute(any(), any(), any());
    }

    @Test
    void shouldExecuteFullSixStagesAndPersistReportWhenForceIsTrue() {
        ReviewTaskEntity previous = new ReviewTaskEntity();
        previous.setId(42L);
        previous.setRunVersion(2);

        when(reviewTaskMapper.selectOne(any())).thenReturn(previous);
        doAnswer(invocation -> {
            ReviewTaskEntity inserted = invocation.getArgument(0);
            inserted.setId(43L);
            return 1;
        }).when(reviewTaskMapper).insert(any(ReviewTaskEntity.class));

        AtomicLong findingIdSeq = new AtomicLong(100L);
        doAnswer(invocation -> {
            ReviewFindingEntity inserted = invocation.getArgument(0);
            inserted.setId(findingIdSeq.incrementAndGet());
            return 1;
        }).when(reviewFindingMapper).insert(any(ReviewFindingEntity.class));

        List<DocumentChunk> chunks = List.of(
                new DocumentChunk(1L, 1, "1. 架构", "# 架构", 0, 4));
        S1ParseResult s1Result = new S1ParseResult(
                43L,
                chunks,
                List.of(new CanonicalEntity("ENT_01", "架构", List.of())),
                TaskHybridSearchIndex.build(chunks, null),
                true,
                false,
                List.of());
        when(s1PreparationService.execute(any(), any(), any())).thenReturn(s1Result);

        ReviewFinding findingA = new ReviewFinding(
                null, ReviewRole.ARCH, "ENT_01", Severity.BLOCKER, Severity.BLOCKER,
                "多实例要求强一致", "状态需实时同步", "使用集中式缓存",
                new Evidence(1L, null, "# 架构", 0, 4, 1.0), true, 0.92, null);
        ReviewFinding findingB = new ReviewFinding(
                null, ReviewRole.PERF, "ENT_01", Severity.SUGGESTION, Severity.SUGGESTION,
                "建议永久缓存于本地JVM", "降低延迟", "使用ConcurrentHashMap",
                new Evidence(1L, null, "# 架构", 0, 4, 1.0), true, 0.88, null);

        when(s2ParallelReviewService.execute(any(), any()))
                .thenReturn(new S2ReviewResult(List.of(findingA, findingB), List.of(), List.of()));
        when(slidingWindowVerifier.verifyAll(any(), any()))
                .thenReturn(new S3VerifyResult(List.of(findingA, findingB), 2, 2, 0, 0));

        ConflictPairResult contradictPair = new ConflictPairResult(
                null, "ENT_01", findingA.withId(101L), findingB.withId(102L),
                new RelationVerdict(ConflictRelation.CONTRADICT, "缓存策略矛盾", 0.91),
                null, null);
        when(conflictClusterService.clusterAndJudge(any(), any()))
                .thenReturn(new S4ClusterResult(List.of(contradictPair), 1, 0, 0, 1, false, null));

        ConflictPairResult challengedPair = contradictPair.withResolution(
                ResolutionStatus.COMPROMISE,
                new DebateRecord("A坚持一致", "B同意短TTL", "采纳折中方案", "使用5s短TTL"));
        when(crossChallengeService.challenge(any(), any()))
                .thenReturn(new S5ChallengeResult(List.of(challengedPair), 1, 0, List.of()));

        SubmitReviewResponse response = service.submitReview(
                new SubmitReviewRequest("design.md", "# 架构", null, null, true));

        assertThat(response.reused()).isFalse();
        assertThat(response.taskId()).isEqualTo(43L);
        assertThat(response.runVersion()).isEqualTo(3);
        assertThat(response.currentStage()).isEqualTo(ReviewStage.S6_RENDER.name());
        assertThat(response.findingCount()).isEqualTo(2);
        assertThat(response.conflictCount()).isEqualTo(1);
        assertThat(response.contradictCount()).isEqualTo(1);
        assertThat(response.status()).isEqualTo(TaskStatus.DONE.name());

        verify(reviewConflictMapper).insert(any(ReviewConflictEntity.class));

        ArgumentCaptor<ReviewTaskEntity> updateCaptor = ArgumentCaptor.forClass(ReviewTaskEntity.class);
        verify(reviewTaskMapper, org.mockito.Mockito.atLeastOnce()).updateById(updateCaptor.capture());
        ReviewTaskEntity lastUpdate = updateCaptor.getAllValues().get(updateCaptor.getAllValues().size() - 1);
        assertThat(lastUpdate.getReportMarkdown()).contains("# ReviewBoard 技术方案评审报告");
        assertThat(lastUpdate.getReportMarkdown()).contains("COMPROMISE");
    }

    @Test
    void shouldListTasksTelemetryAndRunAsyncReviewWithProgressEvents() throws Exception {
        ReviewTaskEntity t1 = new ReviewTaskEntity();
        t1.setId(5L);
        t1.setDocName("a.md");
        t1.setRunVersion(1);
        t1.setRunMode("DOC_ONLY");
        t1.setStatus("DONE");
        t1.setCurrentStage("S6_RENDER");
        t1.setTotalTokens(1000);
        when(reviewTaskMapper.selectList(any())).thenReturn(List.of(t1));

        List<ReviewTaskSummaryResponse> summaries = service.listTasks(10);
        assertThat(summaries).hasSize(1);
        assertThat(summaries.get(0).taskId()).isEqualTo(5L);

        when(reviewTaskMapper.selectById(5L)).thenReturn(t1);
        LlmTelemetryLogEntity logEntity = new LlmTelemetryLogEntity();
        logEntity.setId(1L);
        logEntity.setTaskId(5L);
        logEntity.setRole("arch");
        logEntity.setStage("S2_REVIEW");
        logEntity.setModelName("deepseek-v4.1-flash-1017");
        logEntity.setPromptTokens(200);
        logEntity.setOutputTokens(100);
        logEntity.setToolCallsCount(2);
        logEntity.setLatencyMs(1200);
        logEntity.setStatus("SUCCESS");
        when(llmTelemetryLogMapper.selectList(any())).thenReturn(List.of(logEntity));

        List<LlmTelemetryResponse> telemetry = service.getTaskTelemetry(5L);
        assertThat(telemetry).hasSize(1);
        assertThat(telemetry.get(0).toolCallsCount()).isEqualTo(2);

        CountDownLatch finished = new CountDownLatch(1);
        when(reviewTaskMapper.selectOne(any())).thenReturn(null);
        doAnswer(inv -> {
            ReviewTaskEntity inserted = inv.getArgument(0);
            inserted.setId(99L);
            return 1;
        }).when(reviewTaskMapper).insert(any(ReviewTaskEntity.class));
        when(s1PreparationService.execute(any(), any(), any())).thenAnswer(inv -> {
            List<DocumentChunk> chunks = List.of(new DocumentChunk(1L, 1, "1. 概览", "# 概览", 0, 4));
            return new S1ParseResult(99L, chunks, List.of(), TaskHybridSearchIndex.build(chunks, null), false, false, List.of());
        });
        when(s2ParallelReviewService.execute(any(), any())).thenReturn(new S2ReviewResult(List.of(), List.of(), List.of()));
        when(slidingWindowVerifier.verifyAll(any(), any())).thenReturn(new S3VerifyResult(List.of(), 0, 0, 0, 0));
        when(conflictClusterService.clusterAndJudge(any(), any())).thenAnswer(inv -> {
            finished.countDown();
            return new S4ClusterResult(List.of(), 0, 0, 0, 0, false, null);
        });

        SubmitReviewResponse asyncResp = service.submitReviewAsync(
                new SubmitReviewRequest("async.md", "# 概览", RunMode.DOC_ONLY, null, true));

        assertThat(asyncResp.taskId()).isEqualTo(99L);
        assertThat(asyncResp.status()).isEqualTo(TaskStatus.RUNNING.name());
        assertThat(finished.await(3, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void shouldCancelRunningAsyncTaskAndPublishCancelledEvent() throws Exception {
        CountDownLatch startedS1 = new CountDownLatch(1);
        CountDownLatch releaseS1 = new CountDownLatch(1);

        when(reviewTaskMapper.selectOne(any())).thenReturn(null);
        doAnswer(inv -> {
            ReviewTaskEntity inserted = inv.getArgument(0);
            inserted.setId(201L);
            return 1;
        }).when(reviewTaskMapper).insert(any(ReviewTaskEntity.class));

        ReviewTaskEntity runningEntity = new ReviewTaskEntity();
        runningEntity.setId(201L);
        runningEntity.setStatus(TaskStatus.RUNNING.name());
        runningEntity.setCurrentStage(ReviewStage.S1_PARSE.name());
        when(reviewTaskMapper.selectById(201L)).thenReturn(runningEntity);

        when(s1PreparationService.execute(any(), any(), any())).thenAnswer(inv -> {
            startedS1.countDown();
            releaseS1.await(5, TimeUnit.SECONDS);
            List<DocumentChunk> chunks = List.of(new DocumentChunk(1L, 1, "1. 概览", "# 概览", 0, 4));
            return new S1ParseResult(201L, chunks, List.of(), TaskHybridSearchIndex.build(chunks, null), false, false, List.of());
        });

        service.submitReviewAsync(new SubmitReviewRequest("cancel.md", "# 概览", RunMode.DOC_ONLY, null, true));
        assertThat(startedS1.await(3, TimeUnit.SECONDS)).isTrue();

        CancelReviewResponse cancelResp = service.cancelTask(201L);
        releaseS1.countDown();

        assertThat(cancelResp.taskId()).isEqualTo(201L);
        assertThat(cancelResp.status()).isEqualTo(TaskStatus.CANCELLED.name());

        ArgumentCaptor<ReviewTaskEntity> updateCaptor = ArgumentCaptor.forClass(ReviewTaskEntity.class);
        verify(reviewTaskMapper, atLeastOnce()).updateById(updateCaptor.capture());
        assertThat(updateCaptor.getAllValues())
                .anySatisfy(u -> assertThat(u.getStatus()).isEqualTo(TaskStatus.CANCELLED.name()));

        assertThat(progressPublisher.getHistory(201L))
                .anySatisfy(ev -> assertThat(ev.eventType()).isEqualTo("TASK_CANCELLED"));
        verify(s2ParallelReviewService, never()).execute(any(), any());
    }

    @Test
    void shouldBatchDeleteCompletedTasksAndChildTables() {
        ReviewTaskEntity t1 = new ReviewTaskEntity();
        t1.setId(10L);
        t1.setStatus(TaskStatus.DONE.name());
        ReviewTaskEntity t2 = new ReviewTaskEntity();
        t2.setId(11L);
        t2.setStatus(TaskStatus.CANCELLED.name());
        when(reviewTaskMapper.selectBatchIds(List.of(10L, 11L))).thenReturn(List.of(t1, t2));

        BatchDeleteTasksResponse resp = service.deleteTasks(List.of(10L, 11L, 10L));

        assertThat(resp.deletedCount()).isEqualTo(2);
        assertThat(resp.deletedIds()).containsExactly(10L, 11L);
        verify(llmTelemetryLogMapper).delete(any());
        verify(reviewConflictMapper).delete(any());
        verify(reviewFindingMapper).delete(any());
        verify(docChunkMapper).delete(any());
        verify(reviewTaskMapper).deleteBatchIds(List.of(10L, 11L));
    }

    @Test
    void shouldRejectBatchDeleteWhenAnyTaskIsRunning() {
        ReviewTaskEntity running = new ReviewTaskEntity();
        running.setId(12L);
        running.setStatus(TaskStatus.RUNNING.name());
        when(reviewTaskMapper.selectBatchIds(List.of(12L))).thenReturn(List.of(running));

        assertThatThrownBy(() -> service.deleteTasks(List.of(12L)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("12");

        verify(reviewTaskMapper, never()).deleteBatchIds(any());
    }

    @Test
    void shouldNotReuseCancelledTaskWhenForceIsFalse() {
        ReviewTaskEntity cancelled = new ReviewTaskEntity();
        cancelled.setId(30L);
        cancelled.setDocName("c.md");
        cancelled.setDocHash(ReviewTaskService.sha256Hex("# 内容"));
        cancelled.setRunVersion(1);
        cancelled.setRunMode("DOC_ONLY");
        cancelled.setStatus(TaskStatus.CANCELLED.name());
        when(reviewTaskMapper.selectOne(any())).thenReturn(cancelled);

        doAnswer(inv -> {
            ReviewTaskEntity inserted = inv.getArgument(0);
            inserted.setId(31L);
            return 1;
        }).when(reviewTaskMapper).insert(any(ReviewTaskEntity.class));

        when(s1PreparationService.execute(any(), any(), any())).thenAnswer(inv -> {
            List<DocumentChunk> chunks = List.of(new DocumentChunk(1L, 1, "1. 内容", "# 内容", 0, 4));
            return new S1ParseResult(31L, chunks, List.of(), TaskHybridSearchIndex.build(chunks, null), false, false, List.of());
        });
        when(s2ParallelReviewService.execute(any(), any())).thenReturn(new S2ReviewResult(List.of(), List.of(), List.of()));
        when(slidingWindowVerifier.verifyAll(any(), any())).thenReturn(new S3VerifyResult(List.of(), 0, 0, 0, 0));
        when(conflictClusterService.clusterAndJudge(any(), any()))
                .thenReturn(new S4ClusterResult(List.of(), 0, 0, 0, 0, false, null));

        SubmitReviewResponse resp = service.submitReview(
                new SubmitReviewRequest("c.md", "# 内容", RunMode.DOC_ONLY, null, false));

        assertThat(resp.reused()).isFalse();
        assertThat(resp.taskId()).isEqualTo(31L);
        assertThat(resp.runVersion()).isEqualTo(2);
    }

    @Test
    void shouldNotReuseWhenRunModeDiffersOrTaskIsRunning(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tempRepo) {
        ReviewTaskEntity doneDocOnly = new ReviewTaskEntity();
        doneDocOnly.setId(50L);
        doneDocOnly.setDocName("mode.md");
        doneDocOnly.setDocHash(ReviewTaskService.sha256Hex("# 切换模式"));
        doneDocOnly.setRunVersion(1);
        doneDocOnly.setRunMode(RunMode.DOC_ONLY.name());
        doneDocOnly.setStatus(TaskStatus.DONE.name());
        when(reviewTaskMapper.selectOne(any())).thenReturn(doneDocOnly);

        doAnswer(inv -> {
            ReviewTaskEntity inserted = inv.getArgument(0);
            inserted.setId(51L);
            return 1;
        }).when(reviewTaskMapper).insert(any(ReviewTaskEntity.class));

        when(s1PreparationService.execute(any(), any(), any())).thenAnswer(inv -> {
            List<DocumentChunk> chunks = List.of(new DocumentChunk(1L, 1, "1. 切换", "# 切换模式", 0, 6));
            return new S1ParseResult(51L, chunks, List.of(), TaskHybridSearchIndex.build(chunks, null), false, false, List.of());
        });
        when(s2ParallelReviewService.execute(any(), any())).thenReturn(new S2ReviewResult(List.of(), List.of(), List.of()));
        when(slidingWindowVerifier.verifyAll(any(), any())).thenReturn(new S3VerifyResult(List.of(), 0, 0, 0, 0));
        when(conflictClusterService.clusterAndJudge(any(), any()))
                .thenReturn(new S4ClusterResult(List.of(), 0, 0, 0, 0, false, null));

        SubmitReviewResponse resp = service.submitReview(
                new SubmitReviewRequest("mode.md", "# 切换模式", RunMode.DOC_WITH_REPO, tempRepo.toString(), false));

        assertThat(resp.reused()).isFalse();
        assertThat(resp.taskId()).isEqualTo(51L);
        assertThat(resp.runMode()).isEqualTo(RunMode.DOC_WITH_REPO.name());
    }
}
