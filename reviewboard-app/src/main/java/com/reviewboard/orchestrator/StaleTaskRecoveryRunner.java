package com.reviewboard.orchestrator;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.reviewboard.domain.enums.TaskStatus;
import com.reviewboard.infrastructure.persistence.entity.ReviewTaskEntity;
import com.reviewboard.infrastructure.persistence.mapper.ReviewTaskMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 服务启动恢复器：将上次进程退出或重启前遗留的 RUNNING 状态僵尸任务标记为 FAILED。
 */
@Slf4j
@Component
public class StaleTaskRecoveryRunner implements ApplicationRunner {

    private final ReviewTaskMapper reviewTaskMapper;

    public StaleTaskRecoveryRunner(ReviewTaskMapper reviewTaskMapper) {
        this.reviewTaskMapper = reviewTaskMapper;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (args != null && args.containsOption("cli.doc")) {
            return;
        }
        List<ReviewTaskEntity> staleTasks = reviewTaskMapper.selectList(
                new LambdaQueryWrapper<ReviewTaskEntity>()
                        .eq(ReviewTaskEntity::getStatus, TaskStatus.RUNNING.name()));
        if (staleTasks.isEmpty()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        for (ReviewTaskEntity task : staleTasks) {
            ReviewTaskEntity update = new ReviewTaskEntity();
            update.setId(task.getId());
            update.setStatus(TaskStatus.FAILED.name());
            String existingNotes = task.getDegradeNotes();
            String reason = "服务重启导致上次异步评审中断";
            update.setDegradeNotes(existingNotes == null || existingNotes.isBlank()
                    ? reason
                    : existingNotes + "；" + reason);
            update.setFinishedAt(now);
            reviewTaskMapper.updateById(update);
        }
        log.warn("已清理 {} 条遗留 RUNNING 状态僵尸评审任务", staleTasks.size());
    }
}
