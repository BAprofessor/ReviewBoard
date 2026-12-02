package com.reviewboard.pipeline.s1;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.chat.ChatModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class CanonicalEntityExtractorTest {

    private final CanonicalEntityExtractor extractor = new CanonicalEntityExtractor(new ObjectMapper());

    private final List<DocumentChunk> chunks = List.of(
            new DocumentChunk(1L, 1, "1. 下单接口",
                    "提供 `POST /api/bookings` 接口，调用 `BookingService` 创建订单。", 0, 50),
            new DocumentChunk(2L, 2, "2. 表结构设计",
                    "CREATE TABLE booking_order (id BIGINT PRIMARY KEY);", 51, 100)
    );

    @Test
    void shouldParseEntitiesFromFencedJsonResponse() {
        ChatModel stubModel = new ChatModel() {
            @Override
            public String chat(String userMessage) {
                return """
                        ```json
                        [
                          {"entityId":"ENT_01","name":"预订下单接口","aliases":["POST /api/bookings","BookingService"]},
                          {"entityId":"ENT_02","name":"订单主表","aliases":["booking_order"]}
                        ]
                        ```
                        """;
            }
        };

        EntityExtractionResult result = extractor.extract(chunks, Optional.of(stubModel));

        assertThat(result.degraded()).isFalse();
        assertThat(result.entities()).hasSize(2);
        assertThat(result.entities().get(0).entityId()).isEqualTo("ENT_01");
        assertThat(result.entities().get(0).aliases()).contains("POST /api/bookings", "BookingService");
        assertThat(result.entities().get(1).entityId()).isEqualTo("ENT_02");
    }

    @Test
    void shouldFallbackToRegexWhenChatModelIsAbsentOrMalformed() {
        EntityExtractionResult absentResult = extractor.extract(chunks, Optional.empty());
        assertThat(absentResult.degraded()).isTrue();
        assertThat(absentResult.entities()).isNotEmpty();
        assertThat(absentResult.entities().get(0).entityId()).isEqualTo("ENT_01");

        ChatModel badModel = new ChatModel() {
            @Override
            public String chat(String userMessage) {
                return "抱歉，我无法输出 JSON。";
            }
        };
        EntityExtractionResult malformedResult = extractor.extract(chunks, Optional.of(badModel));
        assertThat(malformedResult.degraded()).isTrue();
        assertThat(malformedResult.entities())
                .anySatisfy(e -> assertThat(e.aliases()).contains("booking_order"));
    }
}
