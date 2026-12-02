async function apiRequest(url, options) {
  const resp = await fetch(url, options);
  if (!resp.ok) {
    const text = await resp.text().catch(() => "");
    let msg = text || resp.statusText;
    try {
      const parsed = JSON.parse(text);
      if (parsed && (parsed.message || parsed.error)) {
        msg = parsed.message || parsed.error;
      }
    } catch (_) {
      // keep raw text
    }
    throw new Error(`HTTP ${resp.status}: ${msg}`);
  }
  const ct = resp.headers.get("content-type") || "";
  return ct.includes("application/json") ? resp.json() : resp.text();
}

export function fetchHealth() {
  return apiRequest("/api/v1/health");
}

export function fetchTasks(limit = 50) {
  return apiRequest(`/api/v1/reviews?limit=${limit}`);
}

export function submitReviewAsync(payload) {
  return apiRequest("/api/v1/reviews/async", {
    method: "POST",
    headers: { "Content-Type": "application/json; charset=utf-8" },
    body: JSON.stringify(payload)
  });
}

export function cancelReview(taskId) {
  return apiRequest(`/api/v1/reviews/${taskId}/cancel`, {
    method: "POST"
  });
}

export function batchDeleteReviews(taskIds) {
  return apiRequest("/api/v1/reviews", {
    method: "DELETE",
    headers: { "Content-Type": "application/json; charset=utf-8" },
    body: JSON.stringify({ taskIds })
  });
}

export function fetchTaskDetail(taskId) {
  return apiRequest(`/api/v1/reviews/${taskId}`);
}

export function fetchTaskChunks(taskId) {
  return apiRequest(`/api/v1/reviews/${taskId}/chunks`);
}

export function fetchTaskFindings(taskId) {
  return apiRequest(`/api/v1/reviews/${taskId}/findings`);
}

export function fetchTaskConflicts(taskId) {
  return apiRequest(`/api/v1/reviews/${taskId}/conflicts`);
}

export function fetchTaskTelemetry(taskId) {
  return apiRequest(`/api/v1/reviews/${taskId}/telemetry`);
}

export function fetchTaskReport(taskId) {
  return apiRequest(`/api/v1/reviews/${taskId}/report`);
}

export function subscribeReviewEvents(taskId) {
  return new EventSource(`/api/v1/reviews/${taskId}/events`);
}
