package com.reviewboard.api;

import com.reviewboard.api.dto.BatchDeleteTasksRequest;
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
import com.reviewboard.orchestrator.ReviewTaskService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

/**
 * 评审任务提交、实时 SSE 进度订阅及全量数据查询 REST API。
 */
@RestController
@RequestMapping("/api/v1/reviews")
public class ReviewController {

    private final ReviewTaskService reviewTaskService;

    public ReviewController(ReviewTaskService reviewTaskService) {
        this.reviewTaskService = reviewTaskService;
    }

    @GetMapping
    public List<ReviewTaskSummaryResponse> listTasks(@RequestParam(defaultValue = "30") int limit) {
        return reviewTaskService.listTasks(limit);
    }

    @PostMapping
    public SubmitReviewResponse submitReview(@Valid @RequestBody SubmitReviewRequest request) {
        return reviewTaskService.submitReview(request);
    }

    @PostMapping("/async")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public SubmitReviewResponse submitReviewAsync(@Valid @RequestBody SubmitReviewRequest request) {
        return reviewTaskService.submitReviewAsync(request);
    }

    @PostMapping("/{taskId}/cancel")
    public CancelReviewResponse cancelReview(@PathVariable Long taskId) {
        return reviewTaskService.cancelTask(taskId);
    }

    @DeleteMapping
    public BatchDeleteTasksResponse deleteReviews(@Valid @RequestBody BatchDeleteTasksRequest request) {
        return reviewTaskService.deleteTasks(request.taskIds());
    }

    @GetMapping(value = "/{taskId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter subscribeTaskEvents(@PathVariable Long taskId) {
        return reviewTaskService.subscribeTaskEvents(taskId);
    }

    @GetMapping("/{taskId}")
    public ReviewTaskDetailResponse getTaskDetail(@PathVariable Long taskId) {
        return reviewTaskService.getTaskDetail(taskId);
    }

    @GetMapping("/{taskId}/chunks")
    public List<DocChunkResponse> getTaskChunks(@PathVariable Long taskId) {
        return reviewTaskService.getTaskChunks(taskId);
    }

    @GetMapping("/{taskId}/findings")
    public List<ReviewFindingResponse> getTaskFindings(@PathVariable Long taskId) {
        return reviewTaskService.getTaskFindings(taskId);
    }

    @GetMapping("/{taskId}/conflicts")
    public List<ReviewConflictResponse> getTaskConflicts(@PathVariable Long taskId) {
        return reviewTaskService.getTaskConflicts(taskId);
    }

    @GetMapping("/{taskId}/telemetry")
    public List<LlmTelemetryResponse> getTaskTelemetry(@PathVariable Long taskId) {
        return reviewTaskService.getTaskTelemetry(taskId);
    }

    @GetMapping(value = "/{taskId}/report", produces = "text/markdown; charset=UTF-8")
    public String getTaskReport(@PathVariable Long taskId) {
        return reviewTaskService.getTaskReport(taskId);
    }
}
