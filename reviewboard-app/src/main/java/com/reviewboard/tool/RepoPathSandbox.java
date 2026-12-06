package com.reviewboard.tool;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 仓库路径安全沙箱：严格限制只读访问、拒绝绝对路径与路径穿越（.. / 符号链接逃逸）并屏蔽敏感配置文件。
 */
public class RepoPathSandbox {

    public static final int DEFAULT_MAX_BYTES = 65_536;
    private static final int MAX_VISITED_FILES = 5_000;
    private static final Set<String> IGNORED_DIRS = Set.of(
            ".git", "target", "build", "node_modules", ".idea", "out", ".gradle");
    private static final Set<String> SENSITIVE_EXACT_NAMES = Set.of(
            ".env", "application-local.yml", "application-local.yaml", "application-local.properties",
            "id_rsa", "id_rsa.pub", "id_ed25519", "id_ed25519.pub",
            ".npmrc", ".pypirc", ".netrc");
    private static final Set<String> SENSITIVE_EXTENSIONS = Set.of(
            ".pem", ".key", ".p12", ".jks", ".pfx", ".keystore", ".crt", ".cer", ".der");
    private static final Set<String> CONFIG_EXTENSIONS = Set.of(
            ".yml", ".yaml", ".properties", ".json", ".txt");

    private final Path canonicalRoot;

    public RepoPathSandbox(Path repoRoot) {
        if (repoRoot == null) {
            throw new IllegalArgumentException("repoRoot 不能为空");
        }
        Path resolved;
        try {
            resolved = repoRoot.toRealPath();
        } catch (IOException ex) {
            resolved = repoRoot.toAbsolutePath().normalize();
        }
        this.canonicalRoot = resolved;
    }

    public Path getCanonicalRoot() {
        return canonicalRoot;
    }

    /**
     * 解析相对路径并校验其位于沙箱根目录之内（包含符号链接真实路径检查）。
     */
    public Path resolveSafe(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("文件路径不能为空");
        }
        String normalizedInput = relativePath.trim().replace('\\', '/');
        if (normalizedInput.startsWith("/") || (normalizedInput.length() >= 2 && normalizedInput.charAt(1) == ':')) {
            throw new IllegalArgumentException("禁止使用绝对路径: " + relativePath);
        }
        Path candidate = canonicalRoot.resolve(normalizedInput).normalize();
        if (!candidate.startsWith(canonicalRoot)) {
            throw new IllegalArgumentException("检测到越权路径穿越: " + relativePath);
        }
        if (isSensitiveFile(candidate)) {
            throw new IllegalArgumentException("禁止读取敏感配置文件: " + relativePath);
        }
        if (Files.exists(candidate)) {
            try {
                Path realTarget = candidate.toRealPath();
                if (!realTarget.startsWith(canonicalRoot)) {
                    throw new IllegalArgumentException("禁止通过符号链接访问仓库外文件: " + relativePath);
                }
                if (isSensitiveFile(realTarget)) {
                    throw new IllegalArgumentException("禁止读取敏感配置文件: " + relativePath);
                }
                return realTarget;
            } catch (IOException ex) {
                throw new IllegalArgumentException("无法校验文件真实路径: " + relativePath, ex);
            }
        }
        Path ancestor = candidate.getParent();
        while (ancestor != null && !Files.exists(ancestor)) {
            ancestor = ancestor.getParent();
        }
        if (ancestor != null) {
            try {
                Path realAncestor = ancestor.toRealPath();
                if (!realAncestor.startsWith(canonicalRoot)) {
                    throw new IllegalArgumentException("禁止通过符号链接访问仓库外文件: " + relativePath);
                }
            } catch (IOException ex) {
                throw new IllegalArgumentException("无法校验文件真实路径: " + relativePath, ex);
            }
        }
        return candidate;
    }

    public boolean isSensitiveFile(Path file) {
        if (file == null || file.getFileName() == null) {
            return false;
        }
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (SENSITIVE_EXACT_NAMES.contains(name) || name.startsWith(".env.")) {
            return true;
        }
        for (String ext : SENSITIVE_EXTENSIONS) {
            if (name.endsWith(ext)) {
                return true;
            }
        }
        if (name.contains("secret")) {
            for (String ext : CONFIG_EXTENSIONS) {
                if (name.endsWith(ext)) {
                    return true;
                }
            }
        }
        return false;
    }

    public String readTextFile(String relativePath) {
        return readTextFile(relativePath, DEFAULT_MAX_BYTES);
    }

    public String readTextFile(String relativePath, int maxBytes) {
        Path safePath = resolveSafe(relativePath);
        if (!Files.isRegularFile(safePath)) {
            throw new IllegalArgumentException("目标文件不存在或不是普通文件: " + relativePath);
        }
        int effectiveMax = Math.max(256, maxBytes);
        try (var in = Files.newInputStream(safePath)) {
            byte[] buffer = in.readNBytes(effectiveMax);
            return new String(buffer, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("读取文件失败: " + relativePath, ex);
        }
    }

    public List<Path> walkFiles(int maxDepth, int maxFiles) {
        return walkFiles(maxDepth, maxFiles, null);
    }

    public List<Path> walkFiles(int maxDepth, int maxFiles, Predicate<Path> fileFilter) {
        int effectiveDepth = Math.max(1, maxDepth);
        int effectiveLimit = Math.max(1, maxFiles);
        List<Path> collected = new ArrayList<>();
        if (!Files.isDirectory(canonicalRoot)) {
            return collected;
        }
        int[] visited = {0};
        try {
            Files.walkFileTree(canonicalRoot, Set.of(), effectiveDepth, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (!dir.equals(canonicalRoot) && IGNORED_DIRS.contains(dir.getFileName().toString())) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (attrs.isRegularFile()) {
                        visited[0]++;
                        if (visited[0] > MAX_VISITED_FILES) {
                            return FileVisitResult.TERMINATE;
                        }
                        if (isSensitiveFile(file)) {
                            return FileVisitResult.CONTINUE;
                        }
                        if (fileFilter == null || fileFilter.test(file)) {
                            collected.add(file);
                            if (collected.size() >= effectiveLimit) {
                                return FileVisitResult.TERMINATE;
                            }
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ex) {
            throw new IllegalStateException("遍历仓库目录失败", ex);
        }
        return collected;
    }

    public String toRelativeUnixPath(Path file) {
        return canonicalRoot.relativize(file).toString().replace('\\', '/');
    }
}
