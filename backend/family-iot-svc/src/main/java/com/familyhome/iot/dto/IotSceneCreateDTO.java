package com.familyhome.iot.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 用当前设备状态保存一个场景。
 *
 * <p>entityIds 留空时记下家里所有可控制设备（灯、插座、空调、电视音响）。
 * 传感器只读，不会被写进快照。
 */
@Data
public class IotSceneCreateDTO {

  @NotBlank(message = "场景名称不能为空")
  @Size(max = 32, message = "场景名称最多 32 字")
  private String name;

  /** 只收录这些设备。为空则收录全部可控制设备。 */
  private List<String> entityIds;
}
