package com.reviewboard.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 评审发现明细表实体（review_finding）。
 */
@Data
@TableName("review_finding")
public class ReviewFindingEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long taskId;

    private String role;

    private String entityId;

    private String rawSeverity;

    private String finalSeverity;

    private String claim;

    private String rationale;

    private String suggestion;

    private String evidence;

    private Boolean evidenceVerified;

    private BigDecimal confidence;

    private LocalDateTime createdAt;
}
