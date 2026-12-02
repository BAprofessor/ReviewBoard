package com.reviewboard.domain.enums;

/**
 * 六阶段确定性 DAG 编排阶段。
 */
public enum ReviewStage {
    S1_PARSE,
    S2_REVIEW,
    S3_VERIFY,
    S4_CLUSTER,
    S5_CHALLENGE,
    S6_RENDER
}
