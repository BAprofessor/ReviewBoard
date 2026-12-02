package com.reviewboard.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 文档结构化分块表实体（doc_chunk）。
 */
@Data
@TableName("doc_chunk")
public class DocChunkEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long taskId;

    private Integer seq;

    private String headingPath;

    private String content;

    private String embeddingJson;

    private Integer charStart;

    private Integer charEnd;
}
