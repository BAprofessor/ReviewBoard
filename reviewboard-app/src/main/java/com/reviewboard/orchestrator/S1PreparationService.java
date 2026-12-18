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
import com.reviewboard.infrastructure.util.ReviewUtils;
import com.reviewboard.pipeline.s1.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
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

    public S1ParseResult execute(Long taskId, String rawMarkdown, SoftHardTokenBudget budget) {
        List<DocumentChunk> rawChunks = markdownAstChunker.chunk(rawMarkdown);
        List<DocumentChunk> persistedChunks = new ArrayList<>(rawChunks.size());
        for (DocumentChunk raw : rawChunks) {
            DocChunkEntity entity = new DocChunkEntity();
            entity.setTaskId(taskId);
            entity.setSeq(raw.seq());
            entity.setHeadingPath(ReviewUtils.truncate(raw.headingPath(), MAX_HEADING_PATH_CHARS));
            entity.setContent(ReviewUtils.truncateUtf8Bytes(raw.content(), MAX_CHUNK_CONTENT_BYTES));
            entity.setCharStart(raw.charStart());
            entity.setCharEnd(raw.charEnd());
            docChunkMapper.insert(entity);
            persistedChunks.add(raw.withId(entity.getId()));
        }

        var searchIndex = TaskHybridSearchIndex.build(
                persistedChunks, llmClientFactory.createEmbeddingModel().orElse(null), llmClientFactory.getEmbeddingMaxBatchSize());
        if (searchIndex.isVectorEnabled()) {
            searchIndex.getEmbeddingsByChunkId().forEach((chunkId, vec) -> {
                try {
                    DocChunkEntity u = new DocChunkEntity();
                    u.setId(chunkId);
                    u.setEmbeddingJson(objectMapper.writeValueAsString(vec));
                    docChunkMapper.updateById(u);
                } catch (JsonProcessingException ex) {
                    log.warn("序列化分块向量失败，chunkId={}: {}", chunkId, ex.getMessage());
                }
            });
        }

        var extractorModel = llmClientFactory.createChatModel(ENTITY_EXTRACTOR_ROLE, taskId, STAGE_S1_ENTITY, budget);
        EntityExtractionResult entityResult = canonicalEntityExtractor.extract(persistedChunks, extractorModel);

        List<String> notes = new ArrayList<>();
        searchIndex.getDegradeNote().ifPresent(notes::add);
        if (entityResult.degraded() && entityResult.degradeNote() != null) notes.add(entityResult.degradeNote());
        updateTaskEntities(taskId, entityResult.entities(), budget, notes);

        return new S1ParseResult(taskId, List.copyOf(persistedChunks), entityResult.entities(),
                searchIndex, searchIndex.isVectorEnabled(), entityResult.degraded(), List.copyOf(notes));
    }

    private void updateTaskEntities(Long taskId, List<CanonicalEntity> entities, SoftHardTokenBudget budget, List<String> notes) {
        ReviewTaskEntity update = new ReviewTaskEntity();
        update.setId(taskId);
        try { update.setCanonicalEntities(objectMapper.writeValueAsString(entities)); }
        catch (JsonProcessingException ex) {
            log.warn("序列化标准实体词表失败，taskId={}: {}", taskId, ex.getMessage());
            update.setCanonicalEntities("[]");
        }
        update.setTotalTokens(budget != null ? budget.getUsedTokens() : 0);
        if (!notes.isEmpty()) update.setDegradeNotes(String.join("；", notes));
        reviewTaskMapper.updateById(update);
    }
}
