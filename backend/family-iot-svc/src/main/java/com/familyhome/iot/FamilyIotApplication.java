package com.familyhome.iot;

import com.familyhome.common.metrics.BusinessMetrics;
import com.familyhome.common.trace.TraceFilter;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.context.annotation.Import;

/**
 * IoT 服务启动类
 */
// 不扫描 com.familyhome.common：其中的 GlobalExceptionHandler 与 family-security 的 ApiErrors
// 同为 @RestControllerAdvice，双 Bean 会按注册顺序漂移导致 HTTP 状态码不稳定。
// ApiErrors 已由 ServiceSecurity 的 @Import 引入，是唯一异常出口。
// TraceFilter/BusinessMetrics 原本靠该扫描注册，这里显式导入以免丢失 traceId 与业务指标。
@SpringBootApplication(scanBasePackages = {"com.familyhome.iot", "com.familyhome.security"})
@Import({TraceFilter.class, BusinessMetrics.class})
@EnableDiscoveryClient
public class FamilyIotApplication {

  public static void main(String[] args) {
    SpringApplication.run(FamilyIotApplication.class, args);
  }
}
