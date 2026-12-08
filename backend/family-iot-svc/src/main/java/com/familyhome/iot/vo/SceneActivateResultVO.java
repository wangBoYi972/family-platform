package com.familyhome.iot.vo;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.List;

/**
 * 场景激活结果。设备已被删除的记入 skipped，单台命令失败记入 failed，其余记入 applied。
 */
@Data
@AllArgsConstructor
public class SceneActivateResultVO {

  private int applied;

  private int skipped;

  private List<String> failed;
}
