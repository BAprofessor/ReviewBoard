package com.reviewboard.pipeline.s1;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MarkdownAstChunkerTest {

    private final MarkdownAstChunker chunker = new MarkdownAstChunker();

    @Test
    void shouldPreserveHeadingHierarchyAndExactOffsets() {
        String markdown = """
                # 1. 总体架构

                系统采用分层架构设计。

                ## 1.1 接口层
                对外提供 `POST /api/orders` 下单接口。

                ### 1.1.1 鉴权规则
                必须校验当前用户归属权限。

                ## 1.2 数据层
                核心表为 `booking_order`。
                """;

        List<DocumentChunk> chunks = chunker.chunk(markdown);

        assertThat(chunks).hasSize(4);
        assertThat(chunks.get(0).headingPath()).isEqualTo("1. 总体架构");
        assertThat(chunks.get(1).headingPath()).isEqualTo("1. 总体架构 > 1.1 接口层");
        assertThat(chunks.get(2).headingPath()).isEqualTo("1. 总体架构 > 1.1 接口层 > 1.1.1 鉴权规则");
        assertThat(chunks.get(3).headingPath()).isEqualTo("1. 总体架构 > 1.2 数据层");

        for (int i = 0; i < chunks.size(); i++) {
            DocumentChunk chunk = chunks.get(i);
            assertThat(chunk.seq()).isEqualTo(i + 1);
            assertThat(markdown.substring(chunk.charStart(), chunk.charEnd()))
                    .isEqualTo(chunk.content());
        }
    }

    @Test
    void shouldHandleWindowsCrlfAndHeadinglessDocument() {
        String markdown = "第一段无标题内容。\r\n\r\n第二段包含 `table_slot` 说明。\r\n";

        List<DocumentChunk> chunks = chunker.chunk(markdown);

        assertThat(chunks).hasSize(1);
        DocumentChunk chunk = chunks.get(0);
        assertThat(chunk.headingPath()).isEqualTo("Document");
        assertThat(markdown.substring(chunk.charStart(), chunk.charEnd()))
                .isEqualTo(chunk.content());
    }

    @Test
    void shouldSplitLongSectionWithValidOffsets() {
        String paragraph = "订单状态机校验与分布式锁处理流程描述。".repeat(15);
        String markdown = "## 6. 核心流程\n\n"
                + paragraph + "\n\n"
                + paragraph + "\n\n"
                + paragraph;

        List<DocumentChunk> chunks = chunker.chunk(markdown, 280, 40);

        assertThat(chunks.size()).isGreaterThan(2);
        for (DocumentChunk chunk : chunks) {
            assertThat(chunk.headingPath()).isEqualTo("6. 核心流程");
            assertThat(markdown.substring(chunk.charStart(), chunk.charEnd()))
                    .isEqualTo(chunk.content());
        }
    }
}
