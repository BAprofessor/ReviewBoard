package com.reviewboard.infrastructure.budget;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SoftHardTokenBudgetTest {

    @Test
    void shouldTransitionSoftAndHardLimitsCorrectly() {
        SoftHardTokenBudget budget = new SoftHardTokenBudget(45_000, 60_000);

        assertThat(budget.shouldSkipChallengePhase()).isFalse();
        assertThat(budget.isHardLimitReached()).isFalse();

        budget.recordUsage(44_999);
        assertThat(budget.shouldSkipChallengePhase()).isFalse();
        assertThat(budget.isHardLimitReached()).isFalse();

        budget.recordUsage(1);
        assertThat(budget.getUsedTokens()).isEqualTo(45_000);
        assertThat(budget.shouldSkipChallengePhase()).isTrue();
        assertThat(budget.isHardLimitReached()).isFalse();

        budget.recordUsage(15_000);
        assertThat(budget.getUsedTokens()).isEqualTo(60_000);
        assertThat(budget.isHardLimitReached()).isTrue();
    }

    @Test
    void shouldIgnoreNonPositiveTokenUsage() {
        SoftHardTokenBudget budget = new SoftHardTokenBudget(100, 200);
        assertThat(budget.recordUsage(0)).isZero();
        assertThat(budget.recordUsage(-50)).isZero();
        assertThat(budget.getUsedTokens()).isZero();
    }

    @Test
    void shouldRejectInvalidLimits() {
        assertThatThrownBy(() -> new SoftHardTokenBudget(0, 100))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SoftHardTokenBudget(200, 100))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldAccumulateTokensSafelyAcrossVirtualThreads() throws Exception {
        SoftHardTokenBudget budget = new SoftHardTokenBudget(45_000, 60_000);
        int threads = 100;
        int tokensPerThread = 500;

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> budget.recordUsage(tokensPerThread)));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        }

        assertThat(budget.getUsedTokens()).isEqualTo(threads * tokensPerThread);
        assertThat(budget.shouldSkipChallengePhase()).isTrue();
        assertThat(budget.isHardLimitReached()).isFalse();
    }
}
