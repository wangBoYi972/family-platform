package com.familyhome.iot.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * IoT 配置
 *
 * <p>去中枢化后不再有 Home Assistant 连接与令牌加密，只保留命令执行超时。
 */
@Configuration
public class IotConfig {

  @Value("${family.iot.command-timeout:5}")
  private int commandTimeout;

  public int getCommandTimeout() {
    return commandTimeout;
  }
}
