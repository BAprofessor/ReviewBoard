package com.reviewboard.eval;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GoldenDatasetLoaderTest {

    private final GoldenDatasetLoader loader = new GoldenDatasetLoader();

    @Test
    void shouldLoadBundledGoldenCasesFromClasspath() throws Exception {
        List<GoldenCase> cases = loader.loadFromClasspath();

        assertThat(cases).hasSize(3);
        for (GoldenCase c : cases) {
            assertThat(c.caseId()).isNotBlank();
            assertThat(c.markdownContent()).isNotBlank();
            assertThat(c.expectedDefects().size()).isGreaterThanOrEqualTo(5);
            assertThat(c.expectedConflicts()).isNotEmpty();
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
