package com.familyhome.content.config;

import java.time.Duration;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestTemplate;

/**
 * RestTemplate 配置：支持服务发现和负载均衡。
 *
 * <p>必须设置连接/读取超时：{@code new RestTemplate()} 默认超时为 0（无限等待），
 * 被调服务假死时会让 {@code @Scheduled} 的调度线程永久阻塞，
 * 进而拖垮 content-svc 的全部定时任务。
 */
@Configuration
public class RestTemplateConfig {

    @Bean
    @LoadBalanced
    public RestTemplate restTemplate(RestTemplateBuilder builder) {
        return builder
                .setConnectTimeout(Duration.ofSeconds(3))
                .setReadTimeout(Duration.ofSeconds(5))
                .build();
    }
}
