package com.reviewboard.pipeline.s1;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TaskHybridSearchIndexTest {

    private final List<DocumentChunk> sampleChunks = List.of(
            new DocumentChunk(101L, 1, "1. 架构概览", "系统采用 Spring Boot 与 MySQL 8 单库部署。", 0, 30),
            new DocumentChunk(102L, 2, "2. 下单接口", "POST /api/bookings 扣减库存并写入 booking_order。", 31, 70),
            new DocumentChunk(103L, 3, "3. 缓存与MQ", "使用 Redis 预扣减库存，通过 RocketMQ 异步落单。", 71, 110)
    );

    @Test
    void shouldFallbackToKeywordSearchWhenEmbeddingModelIsNull() {
        TaskHybridSearchIndex index = TaskHybridSearchIndex.build(sampleChunks, null);

        assertThat(index.isVectorEnabled()).isFalse();
        assertThat(index.getDegradeNote()).isPresent();

        List<SearchHit> hits = index.search("Redis RocketMQ 库存", 2);
        assertThat(hits).isNotEmpty();
        assertThat(hits.get(0).chunk().id()).isEqualTo(103L);
        assertThat(hits.get(0).vectorUsed()).isFalse();
    }

    @Test
    void shouldUseHybridRrfSearchWhenEmbeddingModelSucceeds() {
        EmbeddingModel stubEmbeddingModel = new EmbeddingModel() {
            @Override
            public Response<List<Embedding>> embedAll(List<TextSegment> textSegments) {
                List<Embedding> vectors = textSegments.stream()
                        .map(seg -> toVector(seg.text()))
                        .toList();
                return Response.from(vectors);
            }

            @Override
            public Response<Embedding> embed(String text) {
                return Response.from(toVector(text));
            }

            private Embedding toVector(String text) {
                float orderSignal = text.contains("booking") || text.contains("下单") ? 1.0f : 0.0f;
                float cacheSignal = text.contains("Redis") || text.contains("缓存") ? 1.0f : 0.0f;
                float archSignal = text.contains("架构") ? 1.0f : 0.0f;
                return Embedding.from(new float[]{orderSignal, cacheSignal, archSignal});
            }
        };

        TaskHybridSearchIndex index = TaskHybridSearchIndex.build(sampleChunks, stubEmbeddingModel);

        assertThat(index.isVectorEnabled()).isTrue();
        assertThat(index.getEmbeddingsByChunkId()).hasSize(3);

        List<SearchHit> hits = index.search("下单 booking_order", 2);
        assertThat(hits).isNotEmpty();
        assertThat(hits.get(0).chunk().id()).isEqualTo(102L);
        assertThat(hits.get(0).vectorUsed()).isTrue();
    }

    @Test
    void shouldDegradeGracefullyWhenEmbeddingModelThrows() {
        EmbeddingModel failingModel = new EmbeddingModel() {
            @Override
            public Response<List<Embedding>> embedAll(List<TextSegment> textSegments) {
                throw new IllegalStateException("simulated 429 rate limit");
            }
        };

        TaskHybridSearchIndex index = TaskHybridSearchIndex.build(sampleChunks, failingModel);

        assertThat(index.isVectorEnabled()).isFalse();
        assertThat(index.getDegradeNote()).isPresent();
        assertThat(index.search("booking_order", 2))
                .extracting(h -> h.chunk().id())
                .containsExactly(102L);
    }

    @Test
    void shouldReturnAdjacentChunksAtBoundaries() {
        TaskHybridSearchIndex index = TaskHybridSearchIndex.build(sampleChunks, null);

        assertThat(index.getAdjacentChunks(101L))
                .extracting(DocumentChunk::id)
                .containsExactly(101L, 102L);
        assertThat(index.getAdjacentChunks(102L))
                .extracting(DocumentChunk::id)
                .containsExactly(101L, 102L, 103L);
        assertThat(index.getAdjacentChunks(103L))
                .extracting(DocumentChunk::id)
                .containsExactly(102L, 103L);
        assertThat(index.getAdjacentChunks(999L)).isEmpty();
    }
}
