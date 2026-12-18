package com.reviewboard.cli;

import com.reviewboard.api.dto.SubmitReviewRequest;
import com.reviewboard.api.dto.SubmitReviewResponse;
import com.reviewboard.domain.enums.RunMode;
import com.reviewboard.orchestrator.ReviewTaskService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class ReviewBoardCliRunner implements ApplicationRunner {

    private final ReviewTaskService reviewTaskService;
    private final ConfigurableApplicationContext applicationContext;

    @Override
    public void run(ApplicationArguments args) throws Exception {
        if (!args.containsOption("cli.doc")) return;
        String docArg = firstOption(args, "cli.doc");
        String repoArg = firstOption(args, "cli.repo");
        String outArg = firstOption(args, "cli.out");
        boolean force = !args.containsOption("cli.force") || Boolean.parseBoolean(firstOption(args, "cli.force"));

        Path docPath = Path.of(docArg).toAbsolutePath().normalize();
        if (!Files.isRegularFile(docPath)) throw new IllegalArgumentException("CLI 文档文件不存在: " + docPath);
        RunMode runMode = (repoArg != null && !repoArg.isBlank()) ? RunMode.DOC_WITH_REPO : RunMode.DOC_ONLY;

        SubmitReviewResponse resp = reviewTaskService.submitReview(new SubmitReviewRequest(
                docPath.getFileName().toString(), Files.readString(docPath, StandardCharsets.UTF_8), runMode, repoArg, force));
        String report = reviewTaskService.getTaskReport(resp.taskId());

        if (outArg != null && !outArg.isBlank()) {
            Path outPath = Path.of(outArg).toAbsolutePath().normalize();
            if (outPath.getParent() != null) Files.createDirectories(outPath.getParent());
            Files.writeString(outPath, report, StandardCharsets.UTF_8);
            log.info("CLI 评审完成，taskId={}，发现 {} 条（冲突 {} 对），报告已保存至 {}",
                    resp.taskId(), resp.findingCount(), resp.conflictCount(), outPath);
        } else {
            System.out.println(report);
        }
        System.exit(SpringApplication.exit(applicationContext, () -> 0));
    }

    private String firstOption(ApplicationArguments args, String name) {
        List<String> values = args.getOptionValues(name);
        return (values == null || values.isEmpty()) ? null : values.get(0);
    }
}
