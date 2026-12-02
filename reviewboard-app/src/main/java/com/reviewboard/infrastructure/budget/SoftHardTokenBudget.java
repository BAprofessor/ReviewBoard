package com.reviewboard.infrastructure.budget;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 任务级软硬双阈值 Token 预算控制器，支持多线程/虚拟线程并发安全累加。
 */
public class SoftHardTokenBudget {

    private final AtomicInteger usedTokens = new AtomicInteger(0);
    private final int softLimit;
    private final int hardLimit;

    public SoftHardTokenBudget(int softLimit, int hardLimit) {
        if (softLimit <= 0 || hardLimit < softLimit) {
            throw new IllegalArgumentException(
                    "Invalid token limits: softLimit=" + softLimit + ", hardLimit=" + hardLimit);
        }
        this.softLimit = softLimit;
        this.hardLimit = hardLimit;
    }

    /**
     * 累加本次 LLM 调用消耗的 Token 数；忽略非正数输入。
     */
    public int recordUsage(int tokens) {
        if (tokens <= 0) {
            return usedTokens.get();
        }
        return usedTokens.addAndGet(tokens);
    }

    public int getUsedTokens() {
        return usedTokens.get();
    }

    public int getSoftLimit() {
        return softLimit;
    }

    public int getHardLimit() {
        return hardLimit;
    }

    /**
     * 是否已达到软阈值（触发跳过 S4/S5 冲突质询阶段）。
     */
    public boolean shouldSkipChallengePhase() {
        return usedTokens.get() >= softLimit;
    }

    /**
     * 是否已达到硬阈值（阻断后续新发起的 LLM 请求，保底生成降级报告）。
     */
    public boolean isHardLimitReached() {
        return usedTokens.get() >= hardLimit;
    }
}
