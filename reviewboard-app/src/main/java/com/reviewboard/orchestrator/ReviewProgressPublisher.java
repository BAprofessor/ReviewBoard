package com.reviewboard.orchestrator;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 任务级 SSE 实时进度发布中心：支持断线重放历史事件、15 秒心跳保活以及终止态快照直退。
 */
@Slf4j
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
        List<ReviewProgressEvent> buffered = eventHistory.getOrDefault(taskId, new CopyOnWriteArrayList<>());
        for (ReviewProgressEvent event : buffered) {
            if (!safeSend(emitter, event)) {
                return emitter;
            }
        }

        if (alreadyTerminal) {
            safeSend(emitter, new ReviewProgressEvent(
                    taskId,
                    "SNAPSHOT_TERMINAL",
                    null,
                    null,
                    "TERMINAL",
                    "任务已结束，请通过 REST 接口读取完整结果",
                    0,
                    0,
                    0,
                    Map.of(),
                    System.currentTimeMillis()));
            emitter.complete();
            return emitter;
        }

        CopyOnWriteArrayList<SseEmitter> list = subscribers.computeIfAbsent(taskId, k -> new CopyOnWriteArrayList<>());
        list.add(emitter);
        emitter.onCompletion(() -> removeSubscriber(taskId, emitter));
        emitter.onTimeout(() -> {
            removeSubscriber(taskId, emitter);
            emitter.complete();
        });
        emitter.onError(ex -> removeSubscriber(taskId, emitter));
        return emitter;
    }

    public void publish(ReviewProgressEvent event) {
        if (event == null || event.taskId() == null) {
            return;
        }
        Long taskId = event.taskId();
        registerTaskHistory(taskId).add(event);

        CopyOnWriteArrayList<SseEmitter> list = subscribers.get(taskId);
        if (list == null || list.isEmpty()) {
            return;
        }
        List<SseEmitter> dead = new ArrayList<>();
        for (SseEmitter emitter : list) {
            if (!safeSend(emitter, event)) {
                dead.add(emitter);
            }
        }
        if (!dead.isEmpty()) {
            list.removeAll(dead);
        }
    }

    public void complete(Long taskId) {
        CopyOnWriteArrayList<SseEmitter> list = subscribers.remove(taskId);
        if (list == null) {
            return;
        }
        for (SseEmitter emitter : list) {
            try {
                emitter.complete();
            } catch (Exception ignored) {
                // ignore already completed emitter
            }
        }
    }

    public List<ReviewProgressEvent> getHistory(Long taskId) {
        return List.copyOf(eventHistory.getOrDefault(taskId, new CopyOnWriteArrayList<>()));
    }

    public void clearHistory(Long taskId) {
        if (taskId == null) {
            return;
        }
        synchronized (evictionLock) {
            eventHistory.remove(taskId);
            taskOrder.remove(taskId);
        }
        complete(taskId);
    }

    private CopyOnWriteArrayList<ReviewProgressEvent> registerTaskHistory(Long taskId) {
        CopyOnWriteArrayList<ReviewProgressEvent> existing = eventHistory.get(taskId);
        if (existing != null) {
            return existing;
        }
        synchronized (evictionLock) {
            CopyOnWriteArrayList<ReviewProgressEvent> created = eventHistory.computeIfAbsent(
                    taskId, k -> new CopyOnWriteArrayList<>());
            if (!taskOrder.contains(taskId)) {
                taskOrder.addLast(taskId);
                while (taskOrder.size() > MAX_CACHED_TASKS) {
                    Long evicted = taskOrder.pollFirst();
                    if (evicted != null && !subscribers.containsKey(evicted)) {
                        eventHistory.remove(evicted);
                    }
                }
            }
            return created;
        }
    }

    private boolean safeSend(SseEmitter emitter, ReviewProgressEvent event) {
        try {
            emitter.send(SseEmitter.event()
                    .name(event.eventType())
                    .data(event));
            return true;
        } catch (IOException | IllegalStateException ex) {
            return false;
        }
    }

    private void removeSubscriber(Long taskId, SseEmitter emitter) {
        CopyOnWriteArrayList<SseEmitter> list = subscribers.get(taskId);
        if (list != null) {
            list.remove(emitter);
        }
    }

    private void sendHeartbeats() {
        for (Map.Entry<Long, CopyOnWriteArrayList<SseEmitter>> entry : subscribers.entrySet()) {
            List<SseEmitter> dead = new ArrayList<>();
            for (SseEmitter emitter : entry.getValue()) {
                try {
                    emitter.send(SseEmitter.event().comment("heartbeat"));
                } catch (Exception ex) {
                    dead.add(emitter);
                }
            }
            if (!dead.isEmpty()) {
                entry.getValue().removeAll(dead);
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        heartbeatScheduler.shutdownNow();
        for (Long taskId : new ArrayList<>(subscribers.keySet())) {
            complete(taskId);
        }
    }
}
