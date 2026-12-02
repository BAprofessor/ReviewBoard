package com.reviewboard.pipeline.s1;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 任务级短生命周期内存混合检索索引（InMemoryEmbeddingStore 余弦相似度 + 关键词 RRF 融合）。
 * 当 EmbeddingModel 不可用或调用失败时，自动降级为纯关键词检索。
 */
@Slf4j
public class TaskHybridSearchIndex {

    private static final int DEFAULT_MAX_EMBED_BATCH_SIZE = 10;
    private static final double RRF_K = 60.0;
    private static final Pattern ALNUM_TOKEN_PATTERN = Pattern.compile("[a-z0-9_./:-]{2,}");

    private final EmbeddingModel embeddingModel;
    private final InMemoryEmbeddingStore<TextSegment> embeddingStore;
    private final List<DocumentChunk> orderedChunks;
    private final Map<Long, DocumentChunk> chunkById;
    private final Map<Long, Integer> indexByChunkId;
    private final Map<Long, float[]> embeddingsByChunkId;
    private final boolean vectorEnabled;
    private final String degradeNote;

    private TaskHybridSearchIndex(
            EmbeddingModel embeddingModel,
            InMemoryEmbeddingStore<TextSegment> embeddingStore,
            List<DocumentChunk> orderedChunks,
            Map<Long, DocumentChunk> chunkById,
            Map<Long, Integer> indexByChunkId,
            Map<Long, float[]> embeddingsByChunkId,
            boolean vectorEnabled,
            String degradeNote) {
        this.embeddingModel = embeddingModel;
        this.embeddingStore = embeddingStore;
        this.orderedChunks = orderedChunks;
        this.chunkById = chunkById;
        this.indexByChunkId = indexByChunkId;
        this.embeddingsByChunkId = embeddingsByChunkId;
        this.vectorEnabled = vectorEnabled;
        this.degradeNote = degradeNote;
    }

    public static TaskHybridSearchIndex build(List<DocumentChunk> chunks, EmbeddingModel embeddingModel) {
        return build(chunks, embeddingModel, DEFAULT_MAX_EMBED_BATCH_SIZE);
    }

    public static TaskHybridSearchIndex build(
            List<DocumentChunk> chunks,
            EmbeddingModel embeddingModel,
            int maxEmbedBatchSize) {
        int effectiveBatchSize = Math.max(1, maxEmbedBatchSize);
        List<DocumentChunk> sorted = new ArrayList<>(chunks == null ? List.of() : chunks);
        sorted.sort(Comparator.comparingInt(DocumentChunk::seq));

        Map<Long, DocumentChunk> byId = new LinkedHashMap<>();
        Map<Long, Integer> idxById = new HashMap<>();
        for (int i = 0; i < sorted.size(); i++) {
            DocumentChunk c = sorted.get(i);
            Long effectiveId = c.id() != null ? c.id() : (long) c.seq();
            DocumentChunk normalized = c.id() != null ? c : c.withId(effectiveId);
            sorted.set(i, normalized);
            byId.put(effectiveId, normalized);
            idxById.put(effectiveId, i);
        }

        if (embeddingModel == null || sorted.isEmpty()) {
            String note = (embeddingModel == null) ? "未配置 Embedding Key，S1 检索已降级为纯关键词模式" : null;
            return new TaskHybridSearchIndex(
                    null,
                    new InMemoryEmbeddingStore<>(),
                    Collections.unmodifiableList(sorted),
                    Collections.unmodifiableMap(byId),
                    Collections.unmodifiableMap(idxById),
                    Map.of(),
                    false,
                    note);
        }

        InMemoryEmbeddingStore<TextSegment> store = new InMemoryEmbeddingStore<>();
        Map<Long, float[]> vectorMap = new LinkedHashMap<>();
        try {
            for (int start = 0; start < sorted.size(); start += effectiveBatchSize) {
                int end = Math.min(sorted.size(), start + effectiveBatchSize);
                List<DocumentChunk> batch = sorted.subList(start, end);
                List<TextSegment> segments = batch.stream()
                        .map(chunk -> TextSegment.from(
                                chunk.headingPath() + "\n" + chunk.content(),
                                Metadata.from("chunkId", String.valueOf(chunk.id()))))
                        .toList();

                List<Embedding> embeddings = embeddingModel.embedAll(segments).content();
                if (embeddings == null || embeddings.size() != batch.size()) {
                    throw new IllegalStateException("Embedding 返回数量与输入分块数量不一致");
                }
                for (int i = 0; i < batch.size(); i++) {
                    DocumentChunk chunk = batch.get(i);
                    Embedding embedding = embeddings.get(i);
                    store.add(String.valueOf(chunk.id()), embedding, segments.get(i));
                    vectorMap.put(chunk.id(), embedding.vector());
                }
            }
            return new TaskHybridSearchIndex(
                    embeddingModel,
                    store,
                    Collections.unmodifiableList(sorted),
                    Collections.unmodifiableMap(byId),
                    Collections.unmodifiableMap(idxById),
                    Collections.unmodifiableMap(vectorMap),
                    true,
                    null);
        } catch (RuntimeException ex) {
            log.warn("构建任务级向量索引失败，自动降级为纯关键词检索: {}", ex.getMessage());
            return new TaskHybridSearchIndex(
                    null,
                    new InMemoryEmbeddingStore<>(),
                    Collections.unmodifiableList(sorted),
                    Collections.unmodifiableMap(byId),
                    Collections.unmodifiableMap(idxById),
                    Map.of(),
                    false,
                    "Embedding 调用失败已降级为纯关键词检索: " + ex.getMessage());
        }
    }

    public boolean isVectorEnabled() {
        return vectorEnabled;
    }

    public Optional<String> getDegradeNote() {
        return Optional.ofNullable(degradeNote);
    }

    public Map<Long, float[]> getEmbeddingsByChunkId() {
        return embeddingsByChunkId;
    }

    public List<DocumentChunk> getOrderedChunks() {
        return orderedChunks;
    }

    public Optional<DocumentChunk> getChunkById(Long chunkId) {
        if (chunkId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(chunkById.get(chunkId));
    }

    /**
     * 获取目标分块及前后相邻分块（chunkId - 1, chunkId, chunkId + 1），用于防止跨块截断。
     */
    public List<DocumentChunk> getAdjacentChunks(Long chunkId) {
        Integer idx = chunkId == null ? null : indexByChunkId.get(chunkId);
        if (idx == null) {
            return List.of();
        }
        int from = Math.max(0, idx - 1);
        int to = Math.min(orderedChunks.size(), idx + 2);
        return orderedChunks.subList(from, to);
    }

    public List<SearchHit> search(String query, int topK) {
        if (orderedChunks.isEmpty() || query == null || query.isBlank()) {
            return List.of();
        }
        int limit = Math.max(1, topK);

        Map<Long, Double> keywordScores = computeKeywordScores(query);
        List<Long> kwRanked = keywordScores.entrySet().stream()
                .filter(e -> e.getValue() > 0.0)
                .sorted(Map.Entry.<Long, Double>comparingByValue().reversed())
                .map(Map.Entry::getKey)
                .toList();

        if (!vectorEnabled || embeddingModel == null) {
            return kwRanked.stream()
                    .limit(limit)
                    .map(id -> new SearchHit(chunkById.get(id), keywordScores.get(id), false))
                    .toList();
        }

        try {
            Embedding queryEmbedding = embeddingModel.embed(query).content();
            EmbeddingSearchRequest request = EmbeddingSearchRequest.builder()
                    .queryEmbedding(queryEmbedding)
                    .maxResults(Math.min(orderedChunks.size(), Math.max(limit * 2, 10)))
                    .minScore(0.0)
                    .build();
            EmbeddingSearchResult<TextSegment> vecResult = embeddingStore.search(request);

            Map<Long, Integer> vecRankMap = new HashMap<>();
            List<EmbeddingMatch<TextSegment>> matches = vecResult.matches();
            for (int i = 0; i < matches.size(); i++) {
                EmbeddingMatch<TextSegment> match = matches.get(i);
                Long chunkId = extractChunkId(match);
                if (chunkId != null) {
                    vecRankMap.putIfAbsent(chunkId, i + 1);
                }
            }

            Map<Long, Integer> kwRankMap = new HashMap<>();
            for (int i = 0; i < kwRanked.size(); i++) {
                kwRankMap.put(kwRanked.get(i), i + 1);
            }

            Set<Long> candidates = new LinkedHashSet<>();
            candidates.addAll(vecRankMap.keySet());
            candidates.addAll(kwRankMap.keySet());

            List<SearchHit> fused = new ArrayList<>(candidates.size());
            for (Long id : candidates) {
                DocumentChunk chunk = chunkById.get(id);
                if (chunk == null) {
                    continue;
                }
                double rrf = 0.0;
                Integer vRank = vecRankMap.get(id);
                if (vRank != null) {
                    rrf += 0.65 / (RRF_K + vRank);
                }
                Integer kRank = kwRankMap.get(id);
                if (kRank != null) {
                    rrf += 0.35 / (RRF_K + kRank);
                }
                fused.add(new SearchHit(chunk, rrf, true));
            }
            fused.sort(Comparator.comparingDouble(SearchHit::score).reversed());
            return fused.size() <= limit ? fused : fused.subList(0, limit);
        } catch (RuntimeException ex) {
            log.warn("查询向量化失败，本次检索回退为纯关键词排序: {}", ex.getMessage());
            return kwRanked.stream()
                    .limit(limit)
                    .map(id -> new SearchHit(chunkById.get(id), keywordScores.get(id), false))
                    .toList();
        }
    }

    private Long extractChunkId(EmbeddingMatch<TextSegment> match) {
        if (match.embedded() != null && match.embedded().metadata() != null) {
            String raw = match.embedded().metadata().getString("chunkId");
            if (raw != null) {
                try {
                    return Long.parseLong(raw);
                } catch (NumberFormatException ignored) {
                    // fall through to embeddingId
                }
            }
        }
        if (match.embeddingId() != null) {
            try {
                return Long.parseLong(match.embeddingId());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private Map<Long, Double> computeKeywordScores(String query) {
        Set<String> queryTerms = tokenize(query);
        if (queryTerms.isEmpty()) {
            return Map.of();
        }
        Map<Long, Double> scores = new HashMap<>(orderedChunks.size());
        for (DocumentChunk chunk : orderedChunks) {
            String headingLower = chunk.headingPath() == null ? "" : chunk.headingPath().toLowerCase(Locale.ROOT);
            String bodyLower = chunk.content() == null ? "" : chunk.content().toLowerCase(Locale.ROOT);

            double matchedWeight = 0.0;
            for (String term : queryTerms) {
                boolean inHeading = headingLower.contains(term);
                boolean inBody = bodyLower.contains(term);
                if (inHeading) {
                    matchedWeight += 1.5;
                } else if (inBody) {
                    matchedWeight += 1.0;
                }
            }
            scores.put(chunk.id(), matchedWeight / queryTerms.size());
        }
        return scores;
    }

    private Set<String> tokenize(String text) {
        Set<String> tokens = new LinkedHashSet<>();
        String lower = text.toLowerCase(Locale.ROOT);

        Matcher matcher = ALNUM_TOKEN_PATTERN.matcher(lower);
        while (matcher.find()) {
            tokens.add(matcher.group());
        }

        StringBuilder cjkRun = new StringBuilder();
        for (int i = 0; i < lower.length(); i++) {
            char ch = lower.charAt(i);
            if (isCjk(ch)) {
                cjkRun.append(ch);
            } else {
                appendCjkNgrams(cjkRun, tokens);
                cjkRun.setLength(0);
            }
        }
        appendCjkNgrams(cjkRun, tokens);
        return tokens;
    }

    private void appendCjkNgrams(StringBuilder run, Set<String> tokens) {
        int len = run.length();
        if (len == 0) {
            return;
        }
        if (len == 1) {
            tokens.add(run.toString());
            return;
        }
        for (int i = 0; i < len - 1; i++) {
            tokens.add(run.substring(i, i + 2));
        }
    }

    private boolean isCjk(char ch) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(ch);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B;
    }
}
