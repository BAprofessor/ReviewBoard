package com.reviewboard.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 提供基于 Java 21 虚拟线程的执行器，用于 S2 四角色并行取证与质询并发调度。
 */
@Configuration
public class VirtualThreadConfig {

    @Bean(name = "reviewVirtualThreadExecutor", destroyMethod = "close")
    public ExecutorService reviewVirtualThreadExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }
}
