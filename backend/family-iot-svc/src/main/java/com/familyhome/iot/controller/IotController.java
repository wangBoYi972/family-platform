package com.familyhome.iot.controller;

import com.familyhome.common.api.ApiResponse;
import com.familyhome.iot.dto.IotCommandDTO;
import com.familyhome.iot.dto.IotDeviceUpsertDTO;
import com.familyhome.iot.service.IotCommandService;
import com.familyhome.iot.service.IotDeviceService;
import com.familyhome.iot.vo.AreaDevicesVO;
import com.familyhome.iot.vo.DeviceTestResultVO;
import com.familyhome.iot.vo.IotDeviceVO;
import com.familyhome.security.SessionPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * IoT 控制器（红外遥控直控）
 *
 * <p>去中枢化：不再有 Home Assistant 中枢的绑定/发现/解绑端点；
 * 设备由家庭成员自己录入并保存，命令在本服务内模拟执行。
 */
@Slf4j
@RestController
@RequestMapping("/api/iot")
public class IotController {

  @Autowired
  private IotDeviceService deviceService;

  @Autowired
  private IotCommandService commandService;

  /**
   * 获取所有设备（按区域分组）
   */
  @GetMapping("/devices")
  public ApiResponse<List<AreaDevicesVO>> getDevices(HttpServletRequest r) {
    SessionPrincipal principal = SessionPrincipal.from(r);
    long householdId = principal.householdId();

    List<AreaDevicesVO> devices = deviceService.getDevicesByArea(householdId);
    return ApiResponse.success(devices);
  }

  /**
   * 录入红外设备（家庭成员自己保存可操作的设备）。
   */
  @PostMapping("/devices")
  public ApiResponse<IotDeviceVO> addDevice(
      HttpServletRequest r,
      @Valid @RequestBody IotDeviceUpsertDTO dto) {
    long householdId = SessionPrincipal.from(r).householdId();
    try {
      return ApiResponse.success(deviceService.addManualDevice(householdId, dto));
    } catch (IllegalArgumentException e) {
      return ApiResponse.failure(400, e.getMessage());
    }
  }

  /**
   * 编辑自录设备。只能改 device_source=IR 的设备。
   */
  @PutMapping("/devices/{entityId}")
  public ApiResponse<IotDeviceVO> updateDevice(
      HttpServletRequest r,
      @PathVariable String entityId,
      @Valid @RequestBody IotDeviceUpsertDTO dto) {
    long householdId = SessionPrincipal.from(r).householdId();
    try {
      return ApiResponse.success(deviceService.updateManualDevice(householdId, entityId, dto));
    } catch (IllegalArgumentException e) {
      return ApiResponse.failure(400, e.getMessage());
    }
  }

  /**
   * 删除自录设备。只能删 device_source=IR 的设备。
   */
  @DeleteMapping("/devices/{entityId}")
  public ApiResponse<Void> deleteDevice(HttpServletRequest r, @PathVariable String entityId) {
    long householdId = SessionPrincipal.from(r).householdId();
    try {
      deviceService.deleteManualDevice(householdId, entityId);
      return ApiResponse.success(null);
    } catch (IllegalArgumentException e) {
      return ApiResponse.failure(400, e.getMessage());
    }
  }

  /**
   * 探测单台设备是否响应（红外直控下为本地模拟说明）。
   */
  @PostMapping("/devices/{entityId}/test")
  public ApiResponse<DeviceTestResultVO> testDevice(
      HttpServletRequest r,
      @PathVariable String entityId) {
    long householdId = SessionPrincipal.from(r).householdId();
    try {
      return ApiResponse.success(deviceService.testDevice(householdId, entityId));
    } catch (IllegalArgumentException e) {
      return ApiResponse.failure(400, e.getMessage());
    } catch (Exception e) {
      log.error("探测设备响应失败", e);
      return ApiResponse.failure(500, "探测失败");
    }
  }

  /**
   * 执行设备命令
   *
   * <p>异常交给 ApiErrors 统一出口（IllegalArgumentException→400），
   * 保证 HTTP 状态码与 body.code 一致。
   */
  @PostMapping("/devices/{entityId}/command")
  public ApiResponse<Void> executeCommand(
      HttpServletRequest r,
      @PathVariable String entityId,
      @Valid @RequestBody IotCommandDTO dto) throws Exception {
    SessionPrincipal principal = SessionPrincipal.from(r);
    commandService.executeCommand(
        principal.householdId(), principal.userId(), entityId, dto);
    return ApiResponse.success(null);
  }
}
