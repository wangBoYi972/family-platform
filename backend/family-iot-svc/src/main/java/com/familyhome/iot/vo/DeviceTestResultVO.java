package com.familyhome.iot.vo;

/**
 * 单台设备连接诊断结果（红外遥控直控模式）
 *
 * <p>平台不直接接触硬件：设备状态保存在本服务快照表，红外指令由家庭侧红外发射器执行。
 * {@code realHardware} 表示诊断是否读到了真实硬件的实时响应；当前为本地诊断，恒为 {@code false}。
 */
public class DeviceTestResultVO {

  /** 是否探测成功（真实设备=是否读到实时状态；模拟设备恒为 true 表示操作本身完成） */
  private boolean ok;

  /** 是否为真实硬件探测（false=本地模拟，无真实设备） */
  private boolean realHardware;

  /** 探测到的实时状态（仅真实设备且 ok 时有值，如 on / 24.5 / cool） */
  private String state;

  /** 面向用户的说明文案 */
  private String message;

  public DeviceTestResultVO() {}

  public DeviceTestResultVO(boolean ok, boolean realHardware, String state, String message) {
    this.ok = ok;
    this.realHardware = realHardware;
    this.state = state;
    this.message = message;
  }

  /** 连接诊断的固定结果（红外直控下为本地诊断）。 */
  public static DeviceTestResultVO simulated(String name) {
    return new DeviceTestResultVO(
        true,
        false,
        null,
        "「" + name + "」连接正常；开关/调控指令经平台下发，由家庭侧红外发射器执行。");
  }

  /** 真实设备响应成功。 */
  public static DeviceTestResultVO responded(String state) {
    return new DeviceTestResultVO(true, true, state, "设备响应正常" + (state == null ? "" : "，当前状态：" + state));
  }

  /** 真实设备无响应。 */
  public static DeviceTestResultVO noResponse(String reason) {
    return new DeviceTestResultVO(false, true, null, "设备无响应：" + reason);
  }

  public boolean isOk() {
    return ok;
  }

  public void setOk(boolean ok) {
    this.ok = ok;
  }

  public boolean isRealHardware() {
    return realHardware;
  }

  public void setRealHardware(boolean realHardware) {
    this.realHardware = realHardware;
  }

  public String getState() {
    return state;
  }

  public void setState(String state) {
    this.state = state;
  }

  public String getMessage() {
    return message;
  }

  public void setMessage(String message) {
    this.message = message;
  }
}
