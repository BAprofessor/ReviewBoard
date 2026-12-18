package com.reviewboard.orchestrator;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

@Component
public class ReviewProgressPublisher {

    private static final long SSE_TIMEOUT_MS = 300_000L;
    private static final int MAX_CACHED_TASKS = 50;

    private final Map<Long, CopyOnWriteArrayList<ReviewProgressEvent>> eventHistory = new ConcurrentHashMap<>();
    private final Map<Long, CopyOnWriteArrayList<SseEmitter>> subscribers = new ConcurrentHashMap<>();
    private final Deque<Long> taskOrder = new ArrayDeque<>();
    private final Object evictionLock = new Object();
    private final ScheduledExecutorService heartbeatScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "review-sse-heartbeat");
        t.setDaemon(true);
        return t;
    });

    public ReviewProgressPublisher() {
        heartbeatScheduler.scheduleAtFixedRate(this::sendHeartbeats, 15, 15, TimeUnit.SECONDS);
    }

    public SseEmitter subscribe(Long taskId, boolean alreadyTerminal) {
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        for (ReviewProgressEvent event : eventHistory.getOrDefault(taskId, new CopyOnWriteArrayList<>())) {
            if (!safeSend(emitter, event)) return emitter;
        }
        if (alreadyTerminal) {
            safeSend(emitter, new ReviewProgressEvent(taskId, "SNAPSHOT_TERMINAL", null, null, "TERMINAL",
                    "任务已结束，请通过 REST 接口读取完整结果", 0, 0, 0, Map.of(), System.currentTimeMillis()));
            emitter.complete();
            return emitter;
        }
        subscribers.computeIfAbsent(taskId, k -> new CopyOnWriteArrayList<>()).add(emitter);
        Runnable cleanup = () -> Optional.ofNullable(subscribers.get(taskId)).ifPresent(l -> l.remove(emitter));
        emitter.onCompletion(cleanup);
        emitter.onTimeout(() -> { cleanup.run(); emitter.complete(); });
        emitter.onError(ex -> cleanup.run());
        return emitter;
    }

    public void publish(ReviewProgressEvent event) {
        if (event == null || event.taskId() == null) return;
        Long taskId = event.taskId();
        registerTaskHistory(taskId).add(event);
        CopyOnWriteArrayList<SseEmitter> list = subscribers.get(taskId);
        if (list == null || list.isEmpty()) return;
        list.removeIf(emitter -> !safeSend(emitter, event));
    }

    public void complete(Long taskId) {
        CopyOnWriteArrayList<SseEmitter> list = subscribers.remove(taskId);
        if (list == null) return;
        for (SseEmitter emitter : list) {
            try { emitter.complete(); } catch (Exception ignored) {}
        }
    }

    public List<ReviewProgressEvent> getHistory(Long taskId) {
        return List.copyOf(eventHistory.getOrDefault(taskId, new CopyOnWriteArrayList<>()));
    }

    public void clearHistory(Long taskId) {
        if (taskId == null) return;
        synchronized (evictionLock) {
            eventHistory.remove(taskId);
            taskOrder.remove(taskId);
        }
        complete(taskId);
    }

    private CopyOnWriteArrayList<ReviewProgressEvent> registerTaskHistory(Long taskId) {
        CopyOnWriteArrayList<ReviewProgressEvent> existing = eventHistory.get(taskId);
        if (existing != null) return existing;
        synchronized (evictionLock) {
            var created = eventHistory.computeIfAbsent(taskId, k -> new CopyOnWriteArrayList<>());
            if (!taskOrder.contains(taskId)) {
                taskOrder.addLast(taskId);
                while (taskOrder.size() > MAX_CACHED_TASKS) {
                    Long evicted = taskOrder.pollFirst();
                    if (evicted != null && !subscribers.containsKey(evicted)) eventHistory.remove(evicted);
                }
            }
            return created;
        }
    }

    private boolean safeSend(SseEmitter emitter, ReviewProgressEvent event) {
        try { emitter.send(SseEmitter.event().name(event.eventType()).data(event)); return true; }
        catch (IOException | IllegalStateException ex) { return false; }
    }

    private void sendHeartbeats() {
        subscribers.values().forEach(list -> list.removeIf(emitter -> {
            try { emitter.send(SseEmitter.event().comment("heartbeat")); return false; }
            catch (Exception ex) { return true; }
        }));
    }

    @PreDestroy
    public void shutdown() {
        heartbeatScheduler.shutdownNow();
        new ArrayList<>(subscribers.keySet()).forEach(this::complete);
    }
}
