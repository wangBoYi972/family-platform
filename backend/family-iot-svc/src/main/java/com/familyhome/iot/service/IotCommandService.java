package com.familyhome.iot.service;

import com.familyhome.iot.dto.IotCommandDTO;

/**
 * 红外遥控命令服务接口
 *
 * <p>去中枢化后命令只在本服务内模拟执行（更新设备状态 + 记录命令日志），
 * 真实遥控效果由家庭侧红外发射器完成。
 */
public interface IotCommandService {

  /**
   * 执行设备命令
   *
   * @param householdId 家庭编号
   * @param userId 用户编号
   * @param entityId 目标设备实体（如 climate.living_room_ac）
   * @param dto 命令参数
   * @throws Exception 命令执行失败
   */
  void executeCommand(Long householdId, Long userId, String entityId, IotCommandDTO dto) throws Exception;
}
