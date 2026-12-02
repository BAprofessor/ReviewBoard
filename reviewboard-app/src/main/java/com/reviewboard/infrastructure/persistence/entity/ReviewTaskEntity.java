package com.reviewboard.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 评审任务主表实体（review_task）。
 */
@Data
@TableName("review_task")
public class ReviewTaskEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String docName;

    private String docHash;

    private Integer runVersion;

    private String runMode;

    private String repoPath;

    private String status;

    private String currentStage;

    private String canonicalEntities;

    private Integer totalTokens;

    private Integer droppedFindingCount;

    private String degradeNotes;

    private String reportMarkdown;

    private LocalDateTime createdAt;

    private LocalDateTime finishedAt;
}
