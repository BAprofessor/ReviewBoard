package com.reviewboard.tool;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RepoPathSandboxTest {

    @TempDir
    Path tempRepo;

    @Test
    void shouldBlockSensitiveFilesOnReadAndWalk() throws Exception {
        Files.writeString(tempRepo.resolve(".env"), "DASHSCOPE_API_KEY=sk-secret");
        Files.writeString(tempRepo.resolve("application-local.yml"), "password: 123");
        Files.writeString(tempRepo.resolve("application-local.properties"), "spring.datasource.password=123");
        Files.writeString(tempRepo.resolve("private.key"), "-----BEGIN KEY-----");
        Files.writeString(tempRepo.resolve("server.crt"), "-----BEGIN CERTIFICATE-----");
        Files.writeString(tempRepo.resolve("client.cer"), "cert");
        Files.writeString(tempRepo.resolve("root.der"), "der");
        Files.writeString(tempRepo.resolve("README.md"), "# Hello");

        RepoPathSandbox sandbox = new RepoPathSandbox(tempRepo);

        assertThatThrownBy(() -> sandbox.readTextFile(".env"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("敏感配置文件");
        assertThatThrownBy(() -> sandbox.readTextFile("application-local.yml"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> sandbox.readTextFile("application-local.properties"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> sandbox.readTextFile("private.key"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> sandbox.readTextFile("server.crt"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> sandbox.readTextFile("client.cer"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> sandbox.readTextFile("root.der"))
                .isInstanceOf(IllegalArgumentException.class);

        List<Path> walked = sandbox.walkFiles(5, 50);
        assertThat(walked).extracting(sandbox::toRelativeUnixPath).containsExactly("README.md");
    }

    @Test
    void shouldRejectAbsoluteAndTraversalPathsAndAllowNonexistentInsideRepo() {
        RepoPathSandbox sandbox = new RepoPathSandbox(tempRepo);

        assertThatThrownBy(() -> sandbox.resolveSafe("/etc/passwd"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("绝对路径");
        assertThatThrownBy(() -> sandbox.resolveSafe("C:/Windows/win.ini"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("绝对路径");
        assertThatThrownBy(() -> sandbox.resolveSafe("../outside.txt"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("路径穿越");

        Path nonexistent = sandbox.resolveSafe("src/nonexistent.java");
        assertThat(nonexistent).startsWithRaw(sandbox.getCanonicalRoot());
    }

    @Test
    void shouldBlockSymlinkEscapeForExistingAndNonexistentTarget(@TempDir Path outsideDir) throws Exception {
        Path outsideFile = outsideDir.resolve("secret.txt");
        Files.writeString(outsideFile, "outside-secret");

        Path linkDir = tempRepo.resolve("linked-out");
        try {
            Files.createSymbolicLink(linkDir, outsideDir);
        } catch (IOException | UnsupportedOperationException ex) {
            Assumptions.assumeTrue(false, "当前环境不支持创建符号链接，跳过用例: " + ex.getMessage());
        }

        RepoPathSandbox sandbox = new RepoPathSandbox(tempRepo);
        assertThatThrownBy(() -> sandbox.resolveSafe("linked-out/secret.txt"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("符号链接");
        assertThatThrownBy(() -> sandbox.resolveSafe("linked-out/not-exists/file.txt"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("符号链接");
    }

    @Test
    void shouldScanSingleModuleMainAndTestJavaFilesWithFilter() throws Exception {
        Path mainDir = Files.createDirectories(tempRepo.resolve("src/main/java/com/demo"));
        Path testDir = Files.createDirectories(tempRepo.resolve("src/test/java/com/demo"));
        Path resDir = Files.createDirectories(tempRepo.resolve("docs"));
        Files.writeString(mainDir.resolve("OrderService.java"), "class OrderService {}");
        Files.writeString(testDir.resolve("OrderServiceTest.java"), "class OrderServiceTest {}");
        for (int i = 0; i < 10; i++) {
            Files.writeString(resDir.resolve("doc-" + i + ".txt"), "text");
        }

        RepoPathSandbox sandbox = new RepoPathSandbox(tempRepo);
        List<Path> onlyJava = sandbox.walkFiles(10, 5,
                p -> p.getFileName().toString().endsWith(".java"));
        assertThat(onlyJava).hasSize(2);

        TestScanTool scanTool = new TestScanTool(sandbox);
        String output = scanTool.scanTestCoverage(null);
        assertThat(output).contains("主源码类数量=1, 测试类数量=1");
        assertThat(output).contains("src/main/java/com/demo/OrderService.java");
        assertThat(output).contains("src/test/java/com/demo/OrderServiceTest.java");
    }
}
