package com.familyhome.iot.service;

import com.familyhome.iot.dto.IotSceneCreateDTO;
import com.familyhome.iot.vo.IotSceneVO;
import com.familyhome.iot.vo.SceneActivateResultVO;

import java.util.List;

/**
 * 家庭场景：保存一组设备状态，再按 Home Assistant scene.turn_on 的方式重放。
 */
public interface IotSceneService {

  List<IotSceneVO> list(Long householdId);

  IotSceneVO create(Long householdId, IotSceneCreateDTO dto);

  SceneActivateResultVO activate(Long householdId, Long userId, String sceneId);

  void delete(Long householdId, String sceneId);
}
