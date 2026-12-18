const JSON_HEADERS = { "Content-Type": "application/json; charset=utf-8" };

async function apiRequest(url, options) {
  const resp = await fetch(url, options);
  if (!resp.ok) {
    const text = await resp.text().catch(() => "");
    let msg = text || resp.statusText;
    try {
      const parsed = JSON.parse(text);
      if (parsed?.message || parsed?.error) msg = parsed.message || parsed.error;
    } catch (_) {}
    throw new Error(`HTTP ${resp.status}: ${msg}`);
  }
  return (resp.headers.get("content-type") || "").includes("application/json") ? resp.json() : resp.text();
}

const jsonReq = (url, method, body) =>
  apiRequest(url, { method, headers: JSON_HEADERS, body: JSON.stringify(body) });

export const fetchHealth = () => apiRequest("/api/v1/health");
export const fetchTasks = (limit = 50) => apiRequest(`/api/v1/reviews?limit=${limit}`);
export const submitReviewAsync = (payload) => jsonReq("/api/v1/reviews/async", "POST", payload);
export const cancelReview = (id) => apiRequest(`/api/v1/reviews/${id}/cancel`, { method: "POST" });
export const batchDeleteReviews = (taskIds) => jsonReq("/api/v1/reviews", "DELETE", { taskIds });
export const fetchTaskDetail = (id) => apiRequest(`/api/v1/reviews/${id}`);
export const fetchTaskChunks = (id) => apiRequest(`/api/v1/reviews/${id}/chunks`);
export const fetchTaskFindings = (id) => apiRequest(`/api/v1/reviews/${id}/findings`);
export const fetchTaskConflicts = (id) => apiRequest(`/api/v1/reviews/${id}/conflicts`);
export const fetchTaskTelemetry = (id) => apiRequest(`/api/v1/reviews/${id}/telemetry`);
export const fetchTaskReport = (id) => apiRequest(`/api/v1/reviews/${id}/report`);
export const subscribeReviewEvents = (id) => new EventSource(`/api/v1/reviews/${id}/events`);
