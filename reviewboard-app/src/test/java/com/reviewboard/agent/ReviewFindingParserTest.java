package com.reviewboard.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.enums.Severity;
import com.reviewboard.domain.model.ReviewFinding;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewFindingParserTest {

    private final ReviewFindingParser parser = new ReviewFindingParser(new ObjectMapper());

    @Test
    void shouldParseFencedArrayAndNormalizeUnknownEntityId() {
        String raw = """
                ```json
                [
                  {
                    "entityId": "ENT_01",
                    "severity": "BLOCKER",
                    "claim": "缺少接口鉴权",
                    "rationale": "未校订单归属",
                    "suggestion": "增加当前登录用户校验",
                    "evidence": {"chunkId": 2, "filePath": null, "quote": "对外暴露 POST /api/bookings 接口"},
                    "confidence": 1.4
                  },
                  {
                    "entityId": "ENT_99",
                    "severity": "UNKNOWN_LEVEL",
                    "claim": "日志缺少链路ID",
                    "rationale": "排查困难",
                    "suggestion": "注入 traceId",
                    "evidence": {"chunkId": 1, "quote": "在线预订系统设计方案"},
                    "confidence": 0.65
                  }
                ]
                ```
                """;

        List<ReviewFinding> parsed = parser.parse(ReviewRole.SECURITY, raw, Set.of("ENT_01", "ENT_02"));

        assertThat(parsed).hasSize(2);
        assertThat(parsed.get(0).entityId()).isEqualTo("ENT_01");
        assertThat(parsed.get(0).rawSeverity()).isEqualTo(Severity.BLOCKER);
        assertThat(parsed.get(0).confidence()).isEqualTo(1.0);
        assertThat(parsed.get(0).evidence().chunkId()).isEqualTo(2L);

        assertThat(parsed.get(1).entityId()).isEqualTo("ENT_GLOBAL");
        assertThat(parsed.get(1).rawSeverity()).isEqualTo(Severity.SUGGESTION);
        assertThat(parsed.get(1).confidence()).isEqualTo(0.65);
    }

    @Test
    void shouldSupportWrappedFindingsObject() {
        String raw = """
                {"findings":[{"entityId":"ENT_02","severity":"INFO","claim":"建议补充压测指标","evidence":{"chunkId":3,"quote":"通过 Redis 预扣库存"}}]}
                """;

        List<ReviewFinding> parsed = parser.parse(ReviewRole.TEST, raw, Set.of("ENT_02"));

        assertThat(parsed).hasSize(1);
        assertThat(parsed.get(0).role()).isEqualTo(ReviewRole.TEST);
        assertThat(parsed.get(0).rawSeverity()).isEqualTo(Severity.INFO);
    }
}
