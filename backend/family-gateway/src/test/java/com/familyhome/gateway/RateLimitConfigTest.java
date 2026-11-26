package com.familyhome.gateway;

import static org.assertj.core.api.Assertions.*;

import java.io.InputStream;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 限流配置：prod 默认开启、simple 实现已删除、WS 升级放行逻辑保留。 */
class RateLimitConfigTest {

    @Test
    @DisplayName("simple 限流实现类已删除（双实现根除）")
    void simpleRateLimitFilterRemoved() {
        // surefire 的 basedir 是模块目录；检查源文件而非 class，避免 target 里残留旧字节码
        assertThat(new java.io.File("src/main/java/com/familyhome/gateway/filter/RateLimitFilter.java").exists())
                .as("RateLimitFilter.java 不应存在")
                .isFalse();
    }

    @Test
    @DisplayName("base application.yml 令牌桶默认开启")
    void tokenBucketEnabledByDefault() throws Exception {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("application.yml")) {
            assertThat(in).isNotNull();
            String yaml = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertThat(yaml).contains("enabled: ${FAMILY_RATE_LIMIT_ENABLED:true}");
        }
    }

    @Test
    @DisplayName("local profile 显式关闭限流")
    void localProfileDisablesRateLimit() throws Exception {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("application-local.yml")) {
            assertThat(in).isNotNull();
            String yaml = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertThat(yaml).contains("rate-limit:").contains("enabled: false");
        }
    }
}
