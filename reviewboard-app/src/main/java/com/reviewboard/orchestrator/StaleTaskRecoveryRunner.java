package com.reviewboard.orchestrator;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.reviewboard.domain.enums.TaskStatus;
import com.reviewboard.infrastructure.persistence.entity.ReviewTaskEntity;
import com.reviewboard.infrastructure.persistence.mapper.ReviewTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class StaleTaskRecoveryRunner implements ApplicationRunner {

    private final ReviewTaskMapper reviewTaskMapper;

    @Override
    public void run(ApplicationArguments args) {
        if (args != null && args.containsOption("cli.doc")) return;
        List<ReviewTaskEntity> staleTasks = reviewTaskMapper.selectList(
                new LambdaQueryWrapper<ReviewTaskEntity>().eq(ReviewTaskEntity::getStatus, TaskStatus.RUNNING.name()));
        if (staleTasks.isEmpty()) return;

        LocalDateTime now = LocalDateTime.now();
        String reason = "服务重启导致上次异步评审中断";
        for (ReviewTaskEntity task : staleTasks) {
            ReviewTaskEntity update = new ReviewTaskEntity();
            update.setId(task.getId());
            update.setStatus(TaskStatus.FAILED.name());
            String existing = task.getDegradeNotes();
            update.setDegradeNotes(existing == null || existing.isBlank() ? reason : existing + "；" + reason);
            update.setFinishedAt(now);
            reviewTaskMapper.updateById(update);
        }
        log.warn("已清理 {} 条遗留 RUNNING 状态僵尸评审任务", staleTasks.size());
    }
}
