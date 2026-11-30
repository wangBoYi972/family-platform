package com.familyhome.iot.service;

import com.familyhome.iot.dto.IotDeviceUpsertDTO;
import com.familyhome.iot.vo.AreaDevicesVO;
import com.familyhome.iot.vo.DeviceTestResultVO;
import com.familyhome.iot.vo.IotDeviceVO;
import java.util.List;
import java.util.Map;

/**
 * 设备管理服务接口（红外遥控直控）
 *
 * <p>不依赖任何中枢：设备由家庭成员自己录入并保存，命令在本服务内模拟红外遥控效果
 * （更新设备快照状态并记录命令日志）。
 */
public interface IotDeviceService {

  /**
   * 获取所有设备（按区域分组）
   */
  List<AreaDevicesVO> getDevicesByArea(Long householdId);

  /**
   * 更新设备状态（命令执行后的本地模拟结果）
   */
  void updateDeviceState(Long householdId, String entityId, String state, Map<String, Object> attributes);

  /**
   * 录入一台红外遥控设备（家庭成员自己保存可操作的设备）
   */
  IotDeviceVO addManualDevice(Long householdId, IotDeviceUpsertDTO dto);

  /**
   * 编辑自录设备。只能编辑 device_source=IR 的设备。
   */
  IotDeviceVO updateManualDevice(Long householdId, String entityId, IotDeviceUpsertDTO dto);

  /**
   * 删除自录设备。只能删除 device_source=IR 的设备。
   */
  void deleteManualDevice(Long householdId, String entityId);

  /**
   * 探测单台设备响应。
   *
   * <p>红外直控模式下全部为本地模拟，不访问任何真实硬件；只能探测本家庭名下的设备。
   */
  DeviceTestResultVO testDevice(Long householdId, String entityId);
}
