package com.reviewboard.tool;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.function.Predicate;

public class RepoPathSandbox {

    public static final int DEFAULT_MAX_BYTES = 65_536;
    private static final int MAX_VISITED_FILES = 5_000;
    private static final Set<String> IGNORED_DIRS = Set.of(".git", "target", "build", "node_modules", ".idea", "out", ".gradle");
    private static final Set<String> SENSITIVE_NAMES = Set.of(
            ".env", "application-local.yml", "application-local.yaml", "application-local.properties",
            "id_rsa", "id_rsa.pub", "id_ed25519", "id_ed25519.pub", ".npmrc", ".pypirc", ".netrc");
    private static final Set<String> SENSITIVE_EXTS = Set.of(".pem", ".key", ".p12", ".jks", ".pfx", ".keystore", ".crt", ".cer", ".der");
    private static final Set<String> CONFIG_EXTS = Set.of(".yml", ".yaml", ".properties", ".json", ".txt");

    private final Path canonicalRoot;

    public RepoPathSandbox(Path repoRoot) {
        if (repoRoot == null) throw new IllegalArgumentException("repoRoot 不能为空");
        Path resolved;
        try { resolved = repoRoot.toRealPath(); }
        catch (IOException ex) { resolved = repoRoot.toAbsolutePath().normalize(); }
        this.canonicalRoot = resolved;
    }

    public Path getCanonicalRoot() { return canonicalRoot; }

    public Path resolveSafe(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) throw new IllegalArgumentException("文件路径不能为空");
        String normalized = relativePath.trim().replace('\\', '/');
        if (normalized.startsWith("/") || (normalized.length() >= 2 && normalized.charAt(1) == ':')) {
            throw new IllegalArgumentException("禁止使用绝对路径: " + relativePath);
        }
        Path candidate = canonicalRoot.resolve(normalized).normalize();
        if (!candidate.startsWith(canonicalRoot)) throw new IllegalArgumentException("检测到越权路径穿越: " + relativePath);
        if (isSensitiveFile(candidate)) throw new IllegalArgumentException("禁止读取敏感配置文件: " + relativePath);

        if (Files.exists(candidate)) {
            Path realTarget = verifyRealPathInsideRoot(candidate, relativePath);
            if (isSensitiveFile(realTarget)) throw new IllegalArgumentException("禁止读取敏感配置文件: " + relativePath);
            return realTarget;
        }
        Path ancestor = candidate.getParent();
        while (ancestor != null && !Files.exists(ancestor)) ancestor = ancestor.getParent();
        if (ancestor != null) verifyRealPathInsideRoot(ancestor, relativePath);
        return candidate;
    }

    private Path verifyRealPathInsideRoot(Path target, String rawPath) {
        try {
            Path real = target.toRealPath();
            if (!real.startsWith(canonicalRoot)) throw new IllegalArgumentException("禁止通过符号链接访问仓库外文件: " + rawPath);
            return real;
        } catch (IOException ex) {
            throw new IllegalArgumentException("无法校验文件真实路径: " + rawPath, ex);
        }
    }

    public boolean isSensitiveFile(Path file) {
        if (file == null || file.getFileName() == null) return false;
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (SENSITIVE_NAMES.contains(name) || name.startsWith(".env.")) return true;
        if (SENSITIVE_EXTS.stream().anyMatch(name::endsWith)) return true;
        return name.contains("secret") && CONFIG_EXTS.stream().anyMatch(name::endsWith);
    }

    public String readTextFile(String relativePath) { return readTextFile(relativePath, DEFAULT_MAX_BYTES); }

    public String readTextFile(String relativePath, int maxBytes) {
        Path safePath = resolveSafe(relativePath);
        if (!Files.isRegularFile(safePath)) throw new IllegalArgumentException("目标文件不存在或不是普通文件: " + relativePath);
        try (var in = Files.newInputStream(safePath)) {
            return new String(in.readNBytes(Math.max(256, maxBytes)), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("读取文件失败: " + relativePath, ex);
        }
    }

    public String readLineRange(String relativePath, int startLine, int endLine) {
        try {
            String[] lines = readTextFile(relativePath).split("\\R", -1);
            if (startLine > lines.length) return "起始行号超出文件总行数（总行数=" + lines.length + "）。";
            int actualEnd = Math.min(lines.length, endLine);
            StringBuilder sb = new StringBuilder();
            for (int i = startLine - 1; i < actualEnd; i++) sb.append(i + 1).append(": ").append(lines[i]).append('\n');
            return sb.toString();
        } catch (RuntimeException ex) {
            return "读取失败: " + ex.getMessage();
        }
    }

    public List<Path> walkFiles(int maxDepth, int maxFiles) { return walkFiles(maxDepth, maxFiles, null); }

    public List<Path> walkFiles(int maxDepth, int maxFiles, Predicate<Path> fileFilter) {
        List<Path> collected = new ArrayList<>();
        if (!Files.isDirectory(canonicalRoot)) return collected;
        int limit = Math.max(1, maxFiles);
        int[] visited = {0};
        try {
            Files.walkFileTree(canonicalRoot, Set.of(), Math.max(1, maxDepth), new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    return (!dir.equals(canonicalRoot) && IGNORED_DIRS.contains(dir.getFileName().toString()))
                            ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (!attrs.isRegularFile()) return FileVisitResult.CONTINUE;
                    if (++visited[0] > MAX_VISITED_FILES) return FileVisitResult.TERMINATE;
                    if (!isSensitiveFile(file) && (fileFilter == null || fileFilter.test(file))) {
                        collected.add(file);
                        if (collected.size() >= limit) return FileVisitResult.TERMINATE;
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ex) {
            throw new IllegalStateException("遍历仓库目录失败", ex);
        }
        return collected;
    }

    public String toRelativeUnixPath(Path file) { return canonicalRoot.relativize(file).toString().replace('\\', '/'); }
}
