package com.reviewboard;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * ReviewBoard 多智能体技术方案与代码联合评审系统入口。
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@MapperScan("com.reviewboard.infrastructure.persistence.mapper")
public class ReviewBoardApplication {

    public static void main(String[] args) {
        SpringApplication.run(ReviewBoardApplication.class, args);
    }
}
