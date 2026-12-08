package com.familyhome.iot.model;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 家庭场景。snapshot 是可控制设备的状态快照（JSON 数组），不是又一种设备。
 */
@Data
@TableName("iot_scene")
public class IotScene {

  @TableId(type = IdType.AUTO)
  private Long id;

  private Long householdId;

  /** 场景标识，形如 scene.a1b2c3d4e5，只在本家庭内唯一。 */
  private String sceneId;

  private String name;

  /** JSON 数组：[{entityId, entityType, state, attributes}] */
  private String snapshot;

  @TableField(fill = FieldFill.INSERT)
  private LocalDateTime createdAt;

  @TableField(fill = FieldFill.INSERT_UPDATE)
  private LocalDateTime updatedAt;
}
