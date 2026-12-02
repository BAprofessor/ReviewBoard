package com.reviewboard.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 跨角色冲突与质询收敛表实体（review_conflict）。
 */
@Data
@TableName("review_conflict")
public class ReviewConflictEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long taskId;

    private String entityId;

    private Long findingAId;

    private Long findingBId;

    private String relation;

    private String judgeReason;

    private String resStatus;

    private String debateSummary;

    private LocalDateTime createdAt;
}
