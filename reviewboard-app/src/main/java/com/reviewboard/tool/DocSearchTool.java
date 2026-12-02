package com.reviewboard.tool;

import com.reviewboard.pipeline.s1.DocumentChunk;
import com.reviewboard.pipeline.s1.SearchHit;
import com.reviewboard.pipeline.s1.TaskHybridSearchIndex;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;

import java.util.List;
import java.util.Optional;

/**
 * 文档只读检索工具：基于任务级内存混合检索与分块上下文回读。
 */
public class DocSearchTool {

    private final TaskHybridSearchIndex searchIndex;
    private final List<DocumentChunk> allChunks;

    public DocSearchTool(TaskHybridSearchIndex searchIndex, List<DocumentChunk> allChunks) {
        this.searchIndex = searchIndex;
        this.allChunks = allChunks == null ? List.of() : allChunks;
    }

    @Tool("在当前技术方案文档中进行混合检索（向量+关键词），返回最相关的文档分块及 chunkId")
    public String searchDoc(
            @P("检索关键词或待核查问题") String query,
            @P("返回条数，默认5，最多8") Integer topK) {
        int limit = topK == null ? 5 : Math.max(1, Math.min(topK, 8));
        List<SearchHit> hits = searchIndex.search(query, limit);
        if (hits.isEmpty()) {
            return "未检索到匹配分块，请尝试更换关键词或先调用 listDocOutline 查看全文大纲。";
        }
        StringBuilder sb = new StringBuilder();
        for (SearchHit hit : hits) {
            DocumentChunk chunk = hit.chunk();
            sb.append(String.format(
                    "[chunkId=%d | seq=%d | score=%.4f | heading=%s]\n%s\n---\n",
                    chunk.id(), chunk.seq(), hit.score(), chunk.headingPath(), chunk.content()));
        }
        return sb.toString();
    }

    @Tool("按 chunkId 读取指定文档分块及前后相邻分块原文，用于精确摘录证据 quote")
    public String readChunk(@P("文档分块ID") Long chunkId) {
        if (chunkId == null) {
            return "chunkId 不能为空。";
        }
        Optional<DocumentChunk> target = searchIndex.getChunkById(chunkId);
        if (target.isEmpty()) {
            return "未找到 chunkId=" + chunkId + " 的文档分块。";
        }
        List<DocumentChunk> adjacent = searchIndex.getAdjacentChunks(chunkId);
        StringBuilder sb = new StringBuilder();
        for (DocumentChunk chunk : adjacent) {
            String marker = chunk.id().equals(chunkId) ? " [TARGET]" : "";
            sb.append(String.format(
                    "[chunkId=%d | seq=%d%s | heading=%s]\n%s\n---\n",
                    chunk.id(), chunk.seq(), marker, chunk.headingPath(), chunk.content()));
        }
        return sb.toString();
    }

    @Tool("列出技术方案的章节大纲和对应的 chunkId 列表")
    public String listDocOutline() {
        if (allChunks.isEmpty()) {
            return "当前文档为空。";
        }
        StringBuilder sb = new StringBuilder();
        for (DocumentChunk chunk : allChunks) {
            sb.append(String.format(
                    "chunkId=%d | seq=%d | heading=%s | length=%d\n",
                    chunk.id(), chunk.seq(), chunk.headingPath(), chunk.content().length()));
        }
        return sb.toString();
    }
}
