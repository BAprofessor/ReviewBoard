package com.reviewboard.orchestrator;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.reviewboard.domain.model.CanonicalEntity;
import com.reviewboard.infrastructure.budget.SoftHardTokenBudget;
import com.reviewboard.infrastructure.llm.LlmClientFactory;
import com.reviewboard.infrastructure.persistence.entity.DocChunkEntity;
import com.reviewboard.infrastructure.persistence.entity.ReviewTaskEntity;
import com.reviewboard.infrastructure.persistence.mapper.DocChunkMapper;
import com.reviewboard.infrastructure.persistence.mapper.ReviewTaskMapper;
import com.reviewboard.pipeline.s1.CanonicalEntityExtractor;
import com.reviewboard.pipeline.s1.DocumentChunk;
import com.reviewboard.pipeline.s1.EntityExtractionResult;
import com.reviewboard.pipeline.s1.MarkdownAstChunker;
import com.reviewboard.pipeline.s1.S1ParseResult;
import com.reviewboard.pipeline.s1.TaskHybridSearchIndex;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * S1 准备阶段编排服务：AST 分块落库 + 构建任务级内存混合检索索引 + 前置标准实体抽取。
 */
@Slf4j
@Service
public class S1PreparationService {

    private static final String ENTITY_EXTRACTOR_ROLE = "entity-extractor";
    private static final String STAGE_S1_ENTITY = "S1_ENTITY";
    private static final int MAX_HEADING_PATH_CHARS = 500;
    private static final int MAX_CHUNK_CONTENT_BYTES = 60_000;

    private final MarkdownAstChunker markdownAstChunker;
    private final CanonicalEntityExtractor canonicalEntityExtractor;
    private final LlmClientFactory llmClientFactory;
    private final DocChunkMapper docChunkMapper;
    private final ReviewTaskMapper reviewTaskMapper;
    private final ObjectMapper objectMapper;

    public S1PreparationService(
            MarkdownAstChunker markdownAstChunker,
            CanonicalEntityExtractor canonicalEntityExtractor,
            LlmClientFactory llmClientFactory,
            DocChunkMapper docChunkMapper,
            ReviewTaskMapper reviewTaskMapper,
            ObjectMapper objectMapper) {
        this.markdownAstChunker = markdownAstChunker;
        this.canonicalEntityExtractor = canonicalEntityExtractor;
        this.llmClientFactory = llmClientFactory;
        this.docChunkMapper = docChunkMapper;
        this.reviewTaskMapper = reviewTaskMapper;
        this.objectMapper = objectMapper;
    }

    public S1ParseResult execute(Long taskId, String rawMarkdown, SoftHardTokenBudget budget) {
        List<DocumentChunk> rawChunks = markdownAstChunker.chunk(rawMarkdown);
        List<DocumentChunk> persistedChunks = new ArrayList<>(rawChunks.size());

        for (DocumentChunk raw : rawChunks) {
            DocChunkEntity entity = new DocChunkEntity();
            entity.setTaskId(taskId);
            entity.setSeq(raw.seq());
            entity.setHeadingPath(truncateChars(raw.headingPath(), MAX_HEADING_PATH_CHARS));
            entity.setContent(truncateUtf8Bytes(raw.content(), MAX_CHUNK_CONTENT_BYTES));
            entity.setCharStart(raw.charStart());
            entity.setCharEnd(raw.charEnd());
            docChunkMapper.insert(entity);
            persistedChunks.add(raw.withId(entity.getId()));
        }

        EmbeddingModel embeddingModel = llmClientFactory.createEmbeddingModel().orElse(null);
        TaskHybridSearchIndex searchIndex = TaskHybridSearchIndex.build(
                persistedChunks, embeddingModel, llmClientFactory.getEmbeddingMaxBatchSize());

        if (searchIndex.isVectorEnabled()) {
            persistChunkEmbeddings(searchIndex.getEmbeddingsByChunkId());
        }

        Optional<ChatModel> extractorModel = llmClientFactory.createChatModel(
                ENTITY_EXTRACTOR_ROLE, taskId, STAGE_S1_ENTITY, budget);
        EntityExtractionResult entityResult = canonicalEntityExtractor.extract(persistedChunks, extractorModel);

        List<String> degradeNotes = new ArrayList<>();
        searchIndex.getDegradeNote().ifPresent(degradeNotes::add);
        if (entityResult.degraded() && entityResult.degradeNote() != null) {
            degradeNotes.add(entityResult.degradeNote());
        }

        updateTaskEntities(taskId, entityResult.entities(), budget, degradeNotes);

        return new S1ParseResult(
                taskId,
                List.copyOf(persistedChunks),
                entityResult.entities(),
                searchIndex,
                searchIndex.isVectorEnabled(),
                entityResult.degraded(),
                List.copyOf(degradeNotes));
    }

    private void persistChunkEmbeddings(Map<Long, float[]> embeddingsByChunkId) {
        for (Map.Entry<Long, float[]> entry : embeddingsByChunkId.entrySet()) {
            try {
                DocChunkEntity update = new DocChunkEntity();
                update.setId(entry.getKey());
                update.setEmbeddingJson(objectMapper.writeValueAsString(entry.getValue()));
                docChunkMapper.updateById(update);
            } catch (JsonProcessingException ex) {
                log.warn("序列化分块向量失败，chunkId={}: {}", entry.getKey(), ex.getMessage());
            }
        }
    }

    private void updateTaskEntities(
            Long taskId,
            List<CanonicalEntity> entities,
            SoftHardTokenBudget budget,
            List<String> degradeNotes) {
        ReviewTaskEntity update = new ReviewTaskEntity();
        update.setId(taskId);
        try {
            update.setCanonicalEntities(objectMapper.writeValueAsString(entities));
        } catch (JsonProcessingException ex) {
            log.warn("序列化标准实体词表失败，taskId={}: {}", taskId, ex.getMessage());
            update.setCanonicalEntities("[]");
        }
        update.setTotalTokens(budget != null ? budget.getUsedTokens() : 0);
        if (!degradeNotes.isEmpty()) {
            update.setDegradeNotes(String.join("；", degradeNotes));
        }
        reviewTaskMapper.updateById(update);
    }

    private String truncateChars(String value, int maxChars) {
        if (value == null || value.length() <= maxChars) {
            return value;
        }
        return value.substring(0, maxChars);
    }

    private String truncateUtf8Bytes(String value, int maxBytes) {
        if (value == null) {
            return null;
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return value;
        }
        int end = maxBytes;
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) {
            end--;
        }
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }
}
