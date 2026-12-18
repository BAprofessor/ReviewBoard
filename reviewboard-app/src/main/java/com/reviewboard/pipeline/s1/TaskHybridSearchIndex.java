package com.reviewboard.pipeline.s1;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
public class TaskHybridSearchIndex {

    private static final int DEFAULT_MAX_EMBED_BATCH_SIZE = 10;
    private static final double RRF_K = 60.0;
    private static final Pattern ALNUM_TOKEN_PATTERN = Pattern.compile("[a-z0-9_./:-]{2,}");

    private final EmbeddingModel embeddingModel;
    private final InMemoryEmbeddingStore<TextSegment> embeddingStore;
    @Getter private final List<DocumentChunk> orderedChunks;
    private final Map<Long, DocumentChunk> chunkById;
    private final Map<Long, Integer> indexByChunkId;
    @Getter private final Map<Long, float[]> embeddingsByChunkId;
    @Getter private final boolean vectorEnabled;
    private final String degradeNote;

    private TaskHybridSearchIndex(
            EmbeddingModel embeddingModel, InMemoryEmbeddingStore<TextSegment> embeddingStore,
            List<DocumentChunk> orderedChunks, Map<Long, DocumentChunk> chunkById,
            Map<Long, Integer> indexByChunkId, Map<Long, float[]> embeddingsByChunkId,
            boolean vectorEnabled, String degradeNote) {
        this.embeddingModel = embeddingModel;
        this.embeddingStore = embeddingStore;
        this.orderedChunks = Collections.unmodifiableList(orderedChunks);
        this.chunkById = Collections.unmodifiableMap(chunkById);
        this.indexByChunkId = Collections.unmodifiableMap(indexByChunkId);
        this.embeddingsByChunkId = Collections.unmodifiableMap(embeddingsByChunkId);
        this.vectorEnabled = vectorEnabled;
        this.degradeNote = degradeNote;
    }

    public static TaskHybridSearchIndex build(List<DocumentChunk> chunks, EmbeddingModel embeddingModel) {
        return build(chunks, embeddingModel, DEFAULT_MAX_EMBED_BATCH_SIZE);
    }

    public static TaskHybridSearchIndex build(List<DocumentChunk> chunks, EmbeddingModel embeddingModel, int maxEmbedBatchSize) {
        int batchSize = Math.max(1, maxEmbedBatchSize);
        List<DocumentChunk> sorted = new ArrayList<>(chunks == null ? List.of() : chunks);
        sorted.sort(Comparator.comparingInt(DocumentChunk::seq));

        Map<Long, DocumentChunk> byId = new LinkedHashMap<>();
        Map<Long, Integer> idxById = new HashMap<>();
        for (int i = 0; i < sorted.size(); i++) {
            DocumentChunk c = sorted.get(i);
            Long id = c.id() != null ? c.id() : (long) c.seq();
            DocumentChunk norm = c.id() != null ? c : c.withId(id);
            sorted.set(i, norm);
            byId.put(id, norm);
            idxById.put(id, i);
        }

        if (embeddingModel == null || sorted.isEmpty()) {
            String note = embeddingModel == null ? "未配置 Embedding Key，S1 检索已降级为纯关键词模式" : null;
            return keywordOnly(sorted, byId, idxById, note);
        }

        InMemoryEmbeddingStore<TextSegment> store = new InMemoryEmbeddingStore<>();
        Map<Long, float[]> vectorMap = new LinkedHashMap<>();
        try {
            for (int start = 0; start < sorted.size(); start += batchSize) {
                List<DocumentChunk> batch = sorted.subList(start, Math.min(sorted.size(), start + batchSize));
                List<TextSegment> segments = batch.stream()
                        .map(c -> TextSegment.from(c.headingPath() + "\n" + c.content(), Metadata.from("chunkId", String.valueOf(c.id()))))
                        .toList();
                List<Embedding> embeddings = embeddingModel.embedAll(segments).content();
                if (embeddings == null || embeddings.size() != batch.size()) {
                    throw new IllegalStateException("Embedding 返回数量与输入分块数量不一致");
                }
                for (int i = 0; i < batch.size(); i++) {
                    DocumentChunk c = batch.get(i);
                    store.add(String.valueOf(c.id()), embeddings.get(i), segments.get(i));
                    vectorMap.put(c.id(), embeddings.get(i).vector());
                }
            }
            return new TaskHybridSearchIndex(embeddingModel, store, sorted, byId, idxById, vectorMap, true, null);
        } catch (RuntimeException ex) {
            log.warn("构建任务级向量索引失败，自动降级为纯关键词检索: {}", ex.getMessage());
            return keywordOnly(sorted, byId, idxById, "Embedding 调用失败已降级为纯关键词检索: " + ex.getMessage());
        }
    }

    private static TaskHybridSearchIndex keywordOnly(
            List<DocumentChunk> sorted, Map<Long, DocumentChunk> byId, Map<Long, Integer> idxById, String note) {
        return new TaskHybridSearchIndex(null, new InMemoryEmbeddingStore<>(), sorted, byId, idxById, Map.of(), false, note);
    }

    public Optional<String> getDegradeNote() { return Optional.ofNullable(degradeNote); }

    public Optional<DocumentChunk> getChunkById(Long chunkId) {
        return chunkId == null ? Optional.empty() : Optional.ofNullable(chunkById.get(chunkId));
    }

    public List<DocumentChunk> getAdjacentChunks(Long chunkId) {
        Integer idx = chunkId == null ? null : indexByChunkId.get(chunkId);
        return idx == null ? List.of() : orderedChunks.subList(Math.max(0, idx - 1), Math.min(orderedChunks.size(), idx + 2));
    }

    public List<SearchHit> search(String query, int topK) {
        if (orderedChunks.isEmpty() || query == null || query.isBlank()) return List.of();
        int limit = Math.max(1, topK);

        Map<Long, Double> kwScores = computeKeywordScores(query);
        List<Long> kwRanked = kwScores.entrySet().stream()
                .filter(e -> e.getValue() > 0.0)
                .sorted(Map.Entry.<Long, Double>comparingByValue().reversed())
                .map(Map.Entry::getKey).toList();

        if (!vectorEnabled || embeddingModel == null) return toKeywordHits(kwRanked, kwScores, limit);

        try {
            var request = EmbeddingSearchRequest.builder()
                    .queryEmbedding(embeddingModel.embed(query).content())
                    .maxResults(Math.min(orderedChunks.size(), Math.max(limit * 2, 10)))
                    .minScore(0.0).build();
            List<EmbeddingMatch<TextSegment>> matches = embeddingStore.search(request).matches();

            Map<Long, Integer> vecRank = new HashMap<>(), kwRank = new HashMap<>();
            for (int i = 0; i < matches.size(); i++) {
                Long id = extractChunkId(matches.get(i));
                if (id != null) vecRank.putIfAbsent(id, i + 1);
            }
            for (int i = 0; i < kwRanked.size(); i++) kwRank.put(kwRanked.get(i), i + 1);

            Set<Long> candidates = new LinkedHashSet<>(vecRank.keySet());
            candidates.addAll(kwRank.keySet());

            return candidates.stream()
                    .map(id -> {
                        DocumentChunk chunk = chunkById.get(id);
                        if (chunk == null) return null;
                        double rrf = (vecRank.containsKey(id) ? 0.65 / (RRF_K + vecRank.get(id)) : 0.0)
                                + (kwRank.containsKey(id) ? 0.35 / (RRF_K + kwRank.get(id)) : 0.0);
                        return new SearchHit(chunk, rrf, true);
                    })
                    .filter(Objects::nonNull)
                    .sorted(Comparator.comparingDouble(SearchHit::score).reversed())
                    .limit(limit).toList();
        } catch (RuntimeException ex) {
            log.warn("查询向量化失败，本次检索回退为纯关键词排序: {}", ex.getMessage());
            return toKeywordHits(kwRanked, kwScores, limit);
        }
    }

    private List<SearchHit> toKeywordHits(List<Long> kwRanked, Map<Long, Double> kwScores, int limit) {
        return kwRanked.stream().limit(limit).map(id -> new SearchHit(chunkById.get(id), kwScores.get(id), false)).toList();
    }

    private Long extractChunkId(EmbeddingMatch<TextSegment> match) {
        String raw = (match.embedded() != null && match.embedded().metadata() != null)
                ? match.embedded().metadata().getString("chunkId") : null;
        for (String candidate : new String[]{raw, match.embeddingId()}) {
            if (candidate != null) {
                try { return Long.parseLong(candidate); } catch (NumberFormatException ignored) {}
            }
        }
        return null;
    }

    private Map<Long, Double> computeKeywordScores(String query) {
        Set<String> terms = tokenize(query);
        if (terms.isEmpty()) return Map.of();
        Map<Long, Double> scores = new HashMap<>(orderedChunks.size());
        for (DocumentChunk chunk : orderedChunks) {
            String heading = chunk.headingPath() == null ? "" : chunk.headingPath().toLowerCase(Locale.ROOT);
            String body = chunk.content() == null ? "" : chunk.content().toLowerCase(Locale.ROOT);
            double weight = 0.0;
            for (String term : terms) {
                if (heading.contains(term)) weight += 1.5;
                else if (body.contains(term)) weight += 1.0;
            }
            scores.put(chunk.id(), weight / terms.size());
        }
        return scores;
    }

    private Set<String> tokenize(String text) {
        Set<String> tokens = new LinkedHashSet<>();
        String lower = text.toLowerCase(Locale.ROOT);
        Matcher m = ALNUM_TOKEN_PATTERN.matcher(lower);
        while (m.find()) tokens.add(m.group());

        StringBuilder cjk = new StringBuilder();
        for (int i = 0; i < lower.length(); i++) {
            char ch = lower.charAt(i);
            if (isCjk(ch)) cjk.append(ch);
            else { appendCjkNgrams(cjk, tokens); cjk.setLength(0); }
        }
        appendCjkNgrams(cjk, tokens);
        return tokens;
    }

    private void appendCjkNgrams(StringBuilder run, Set<String> tokens) {
        if (run.length() == 1) tokens.add(run.toString());
        else for (int i = 0; i < run.length() - 1; i++) tokens.add(run.substring(i, i + 2));
    }

    private boolean isCjk(char ch) {
        Character.UnicodeBlock b = Character.UnicodeBlock.of(ch);
        return b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B;
    }
}
