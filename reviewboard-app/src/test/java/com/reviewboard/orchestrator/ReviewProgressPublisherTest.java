package com.reviewboard.orchestrator;

import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewProgressPublisherTest {

    @Test
    void shouldBufferEventsAndHandleTerminalSubscription() {
        ReviewProgressPublisher publisher = new ReviewProgressPublisher();
        try {
            ReviewProgressEvent event = new ReviewProgressEvent(
                    7L,
                    "STAGE_CHANGED",
                    "S1_PARSE",
                    null,
                    "DONE",
                    "S1 完成",
                    1200,
                    45000,
                    60000,
                    Map.of("chunkCount", 4),
                    System.currentTimeMillis());
            publisher.publish(event);

            assertThat(publisher.getHistory(7L)).hasSize(1);
            assertThat(publisher.getHistory(7L).get(0).stage()).isEqualTo("S1_PARSE");

            SseEmitter terminalEmitter = publisher.subscribe(7L, true);
            assertThat(terminalEmitter).isNotNull();

            SseEmitter activeEmitter = publisher.subscribe(8L, false);
            assertThat(activeEmitter).isNotNull();
            publisher.complete(8L);
        } finally {
            publisher.shutdown();
        }
    }
}
