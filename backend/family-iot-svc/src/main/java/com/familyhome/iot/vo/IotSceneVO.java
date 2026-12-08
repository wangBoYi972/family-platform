package com.familyhome.iot.vo;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 场景列表项。不回放快照明文，前端只需要名字和覆盖了几台设备。
 */
@Data
public class IotSceneVO {

  private String sceneId;

  private String name;

  private int deviceCount;

  private LocalDateTime updatedAt;
}
