package com.reviewboard.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.io.ClassPathResource;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewBoardPropertiesTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TestConfig.class)
            .withInitializer(ctx -> {
                YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
                yaml.setResources(new ClassPathResource("application.yml"));
                Properties props = yaml.getObject();
                if (props != null) {
                    ctx.getEnvironment().getPropertySources()
                            .addLast(new PropertiesPropertySource("applicationYml", props));
                }
            });

    @Test
    void shouldBindDefaultsFromApplicationYml() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ReviewBoardProperties.class);
            ReviewBoardProperties props = context.getBean(ReviewBoardProperties.class);

            assertThat(props.getEmbedding().getModelName()).isEqualTo("text-embedding-v4");
            assertThat(props.getEmbedding().getDimensions()).isEqualTo(1024);
            assertThat(props.getEmbedding().getMaxBatchSize()).isEqualTo(10);
            assertThat(props.getBudget().getSoftLimit()).isEqualTo(800_000);
            assertThat(props.getBudget().getHardLimit()).isEqualTo(1_000_000);

            assertThat(props.getLlm().getRoles()).containsKeys(
                    "arch", "security", "perf", "test", "entity-extractor", "conflict-judge");
            assertThat(props.getLlm().getRoles().get("test").getModelName()).isEqualTo("deepseek-v4.1-flash-1017");
        });
    }

    @Test
    void shouldFallbackAndOverrideBaseUrlAndApiKey() {
        ReviewBoardProperties props = new ReviewBoardProperties();
        props.getLlm().setDefaultBaseUrl("https://default.example/v1");
        props.getLlm().setDefaultApiKey("default-key");

        ReviewBoardProperties.RoleModelConfig inherited = new ReviewBoardProperties.RoleModelConfig();
        assertThat(props.resolveBaseUrl(inherited)).isEqualTo("https://default.example/v1");
        assertThat(props.resolveApiKey(inherited)).isEqualTo("default-key");

        ReviewBoardProperties.RoleModelConfig overridden = new ReviewBoardProperties.RoleModelConfig();
        overridden.setBaseUrl("https://custom.example/v1");
        overridden.setApiKey("custom-key");
        assertThat(props.resolveBaseUrl(overridden)).isEqualTo("https://custom.example/v1");
        assertThat(props.resolveApiKey(overridden)).isEqualTo("custom-key");

        props.getEmbedding().setBaseUrl("");
        props.getEmbedding().setApiKey("");
        assertThat(props.resolveEmbeddingBaseUrl()).isEqualTo("https://default.example/v1");
        assertThat(props.resolveEmbeddingApiKey()).isEqualTo("default-key");

        props.getEmbedding().setBaseUrl("https://emb.example/v1");
        props.getEmbedding().setApiKey("emb-key");
        assertThat(props.resolveEmbeddingBaseUrl()).isEqualTo("https://emb.example/v1");
        assertThat(props.resolveEmbeddingApiKey()).isEqualTo("emb-key");
    }

    @Configuration
    @EnableConfigurationProperties(ReviewBoardProperties.class)
    static class TestConfig {
    }
}
