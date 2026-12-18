package com.reviewboard.infrastructure.budget;

import lombok.Getter;

import java.util.concurrent.atomic.AtomicInteger;

public class SoftHardTokenBudget {

    private final AtomicInteger usedTokens = new AtomicInteger(0);
    @Getter private final int softLimit;
    @Getter private final int hardLimit;

    public SoftHardTokenBudget(int softLimit, int hardLimit) {
        if (softLimit <= 0 || hardLimit < softLimit) {
            throw new IllegalArgumentException("Invalid token limits: softLimit=" + softLimit + ", hardLimit=" + hardLimit);
        }
        this.softLimit = softLimit;
        this.hardLimit = hardLimit;
    }

    public int recordUsage(int tokens) { return tokens <= 0 ? usedTokens.get() : usedTokens.addAndGet(tokens); }
    public int getUsedTokens() { return usedTokens.get(); }
    public boolean shouldSkipChallengePhase() { return usedTokens.get() >= softLimit; }
    public boolean isHardLimitReached() { return usedTokens.get() >= hardLimit; }
}
