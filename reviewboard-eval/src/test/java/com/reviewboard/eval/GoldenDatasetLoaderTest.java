package com.reviewboard.eval;

import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.enums.Severity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class GoldenDatasetLoaderTest {

    private final GoldenDatasetLoader loader = new GoldenDatasetLoader();

    @Test
    void shouldLoadBundledGoldenCasesFromClasspath() throws Exception {
        List<GoldenCase> cases = loader.loadFromClasspath();

        assertThat(cases).hasSize(10);

        Set<String> caseIds = new HashSet<>();
        Set<String> docNames = new HashSet<>();
        Set<String> defectIds = new HashSet<>();
        Set<String> conflictIds = new HashSet<>();

        for (GoldenCase c : cases) {
            assertThat(c.caseId()).isNotBlank();
            assertThat(c.title()).isNotBlank();
            assertThat(c.docName()).isNotBlank();
            assertThat(c.markdownContent()).isNotBlank();
            assertThat(caseIds.add(c.caseId())).as("caseId 应全局唯一: %s", c.caseId()).isTrue();
            assertThat(docNames.add(c.docName())).as("docName 应全局唯一: %s", c.docName()).isTrue();
            assertThat(c.expectedDefects().size()).isGreaterThanOrEqualTo(5);
            assertThat(c.expectedConflicts()).isNotEmpty();

            Set<ReviewRole> coveredRoles = new HashSet<>();
            for (GoldenDefect d : c.expectedDefects()) {
                assertThat(d.defectId()).isNotBlank();
                assertThat(defectIds.add(d.defectId())).as("defectId 应全局唯一: %s", d.defectId()).isTrue();
                ReviewRole role = ReviewRole.valueOf(d.category());
                coveredRoles.add(role);
                assertThat(Severity.valueOf(d.severity())).isNotNull();
                assertThat(d.description()).isNotBlank();
                assertThat(d.matchKeywords()).isNotEmpty().allSatisfy(kw -> assertThat(kw).isNotBlank());
                assertThat(d.minKeywordHits()).isBetween(1, d.matchKeywords().size());
            }
            assertThat(coveredRoles)
                    .as("用例 %s 应覆盖全部四大评审角色", c.caseId())
                    .containsExactlyInAnyOrder(ReviewRole.values());

            for (GoldenConflict conflict : c.expectedConflicts()) {
                assertThat(conflict.conflictId()).isNotBlank();
                assertThat(conflictIds.add(conflict.conflictId())).as("conflictId 应全局唯一: %s", conflict.conflictId()).isTrue();
                assertThat(conflict.description()).isNotBlank();
                assertThat(conflict.matchKeywords()).hasSizeGreaterThanOrEqualTo(2)
                        .allSatisfy(kw -> assertThat(kw).isNotBlank());
            }
        }
    }

    @Test
    void shouldLoadExternalCasesFromDirectory(@TempDir Path tempDir) throws Exception {
        String sampleJson = """
                {
                  "caseId": "CASE_EXT_01",
                  "title": "外部扩展用例",
                  "docName": "ext.md",
                  "markdownContent": "# 测试文档",
                  "expectedDefects": [
                    {"defectId": "D1", "category": "ARCH", "severity": "BLOCKER", "description": "缺少降级", "matchKeywords": ["降级"], "minKeywordHits": 1}
                  ],
                  "expectedConflicts": []
                }
                """;
        Files.writeString(tempDir.resolve("ext-01.json"), sampleJson);

        List<GoldenCase> cases = loader.loadFromDirectory(tempDir);

        assertThat(cases).hasSize(1);
        assertThat(cases.get(0).caseId()).isEqualTo("CASE_EXT_01");
    }
}
