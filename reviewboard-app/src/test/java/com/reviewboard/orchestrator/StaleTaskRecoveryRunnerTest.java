package com.reviewboard.orchestrator;

import com.reviewboard.infrastructure.persistence.entity.ReviewTaskEntity;
import com.reviewboard.infrastructure.persistence.mapper.ReviewTaskMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StaleTaskRecoveryRunnerTest {

    @Test
    void shouldSkipRecoveryInCliMode() {
        ReviewTaskMapper mapper = mock(ReviewTaskMapper.class);
        StaleTaskRecoveryRunner runner = new StaleTaskRecoveryRunner(mapper);

        runner.run(new DefaultApplicationArguments("--cli.doc=design.md"));

        verify(mapper, never()).selectList(any());
        verify(mapper, never()).updateById(any(ReviewTaskEntity.class));
    }

    @Test
    void shouldMarkRunningTasksFailedInWebMode() {
        ReviewTaskMapper mapper = mock(ReviewTaskMapper.class);
        ReviewTaskEntity stale = new ReviewTaskEntity();
        stale.setId(7L);
        stale.setStatus("RUNNING");
        when(mapper.selectList(any())).thenReturn(List.of(stale));

        StaleTaskRecoveryRunner runner = new StaleTaskRecoveryRunner(mapper);
        runner.run(new DefaultApplicationArguments());

        verify(mapper).updateById(any(ReviewTaskEntity.class));
    }
}
