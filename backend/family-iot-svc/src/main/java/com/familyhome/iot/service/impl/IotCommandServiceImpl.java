package com.familyhome.iot.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.familyhome.iot.dto.IotCommandDTO;
import com.familyhome.iot.mapper.IotCommandLogMapper;
import com.familyhome.iot.mapper.IotDeviceSnapshotMapper;
import com.familyhome.iot.model.IotCommandLog;
import com.familyhome.iot.model.IotDeviceSnapshot;
import com.familyhome.iot.service.IotCommandService;
import com.familyhome.iot.service.IotDeviceService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import java.util.HashMap;
import java.util.Map;

/**
 * 红外遥控命令服务实现
 *
 * <p>去中枢化后不再对接 Home Assistant：命令白名单校验通过后，
 * 直接更新本地设备快照状态并写入命令日志，模拟红外遥控的效果。
 */
@Slf4j
@Service
public class IotCommandServiceImpl implements IotCommandService {

  // 白名单：只允许这些命令。空调=climate，电视/音响=media_player。
  private static final String[] ALLOWED_COMMANDS = {
      "light.turn_on", "light.turn_off",
      "switch.turn_on", "switch.turn_off",
      // 空调：开关 / 设定温度 / 运行模式 / 风速
      "climate.turn_on", "climate.turn_off",
      "climate.set_temperature", "climate.set_hvac_mode", "climate.set_fan_mode",
      // 电视/音响：开关 / 音量 / 静音 / 频道(音源) / 播放控制
      "media_player.turn_on", "media_player.turn_off",
      "media_player.volume_set", "media_player.volume_mute",
      "media_player.select_source", "media_player.media_play",
      "media_player.media_pause", "media_player.media_next_track",
      "media_player.media_previous_track"
  };
  /** 静态不可变集合：命令校验在热路径上，避免每次执行都 new HashSet + 拷贝数组。 */
  private static final java.util.Set<String> ALLOWED_COMMAND_SET =
      java.util.Set.of(ALLOWED_COMMANDS);

  @Autowired
  private IotCommandLogMapper commandLogMapper;

  @Autowired
  private IotDeviceSnapshotMapper deviceSnapshotMapper;

  @Autowired
  private IotDeviceService deviceService;

  private final ObjectMapper objectMapper = new ObjectMapper();

  @Override
  public void executeCommand(Long householdId, Long userId, String entityId, IotCommandDTO dto) throws Exception {
    IotDeviceSnapshot device = deviceSnapshotMapper.selectOne(
        new QueryWrapper<IotDeviceSnapshot>()
            .eq("household_id", householdId)
            .eq("entity_id", entityId)
    );

    if (device == null) {
      throw new IllegalArgumentException("设备不存在");
    }

    // 验证命令白名单
    String commandKey = device.getEntityType() + "." + dto.getCommandType();
    if (!isCommandAllowed(commandKey)) {
      log.warn("非白名单命令被拒绝: {} 在家庭 {}", commandKey, householdId);
      throw new IllegalArgumentException("不支持的命令");
    }

    // 构建命令日志记录
    IotCommandLog cmdLog = new IotCommandLog();
    cmdLog.setHouseholdId(householdId);
    cmdLog.setUserId(userId);
    cmdLog.setEntityId(entityId);
    cmdLog.setCommandType(dto.getCommandType());
    cmdLog.setCommandDomain(device.getEntityType());
    cmdLog.setCommandService(dto.getCommandType());

    try {
      // 准备服务参数
      // 注意：前端不传参数时 JSON body 里是 null，Jackson 会映射成 NullNode 而不是 null，
      // 直接强转 ObjectNode 会抛 ClassCastException（开关类命令必踩），所以先判 isNull。
      JsonNode parameters = dto.getParameters();
      if (parameters == null || parameters.isNull()) {
        parameters = objectMapper.createObjectNode();
      }
      if (!parameters.isObject()) {
        throw new IllegalArgumentException("命令参数格式不正确");
      }
      ((com.fasterxml.jackson.databind.node.ObjectNode) parameters).put("entity_id", entityId);
      cmdLog.setRequestData(parameters);

      // 红外直控：全部在本服务内模拟执行（真实遥控由家庭侧红外发射器完成）
      boolean success = applyIrCommand(device, dto.getCommandType(), parameters);
      cmdLog.setSuccess(success);

      if (!success) {
        String reason = "设备不支持该操作或参数不合法";
        cmdLog.setErrorMessage(reason);
        // 必须抛异常让接口返回失败：否则前端收到 2xx 会以为设置成功，实际状态没变。
        throw new IllegalArgumentException(reason);
      }
    } catch (Exception e) {
      cmdLog.setSuccess(false);
      cmdLog.setErrorMessage(e.getMessage());
      throw e;
    } finally {
      // 记录命令日志（成功和失败都记）；日志落库失败不能覆盖原始异常或把成功误报成失败
      try {
        commandLogMapper.insert(cmdLog);
      } catch (RuntimeException logEx) {
        log.warn("写入 IoT 命令日志失败: {}", logEx.getMessage());
      }
    }
  }

  /**
   * 本地模拟红外遥控：更新设备快照状态。
   *
   * <p>支持开关、灯光亮度、空调温度/模式/风速、电视音响音量/静音/频道/播放控制。
   * 状态字段约定：普通设备 state=on/off；空调 state=hvac_mode（cool/heat/off...）。
   */
  @SuppressWarnings("unchecked")
  private boolean applyIrCommand(IotDeviceSnapshot device, String commandType, JsonNode parameters)
      throws Exception {
    String type = device.getEntityType();
    Map<String, Object> attributes = new HashMap<>();
    if (device.getAttributes() != null && !device.getAttributes().isBlank()) {
      attributes.putAll(objectMapper.readValue(device.getAttributes(), Map.class));
    }
    String state = device.getState();

    switch (commandType) {
      case "turn_on" -> {
        state = "on";
        // 空调用模式作为 state，开启时恢复上次模式或默认制冷
        if ("climate".equals(type)) {
          state = str(attributes.get("hvac_mode"), "cool");
          if ("off".equals(state)) state = "cool";
        }
        // 灯光亮度随 turn_on 一起下发（前端拖动亮度条就是这种）
        if ("light".equals(type) && parameters.hasNonNull("brightness")) {
          attributes.put("brightness", parameters.get("brightness").asInt());
        }
      }
      case "turn_off" -> {
        state = "off";
        if ("climate".equals(type)) attributes.put("hvac_mode", "off");
      }
      case "set_temperature" -> {
        if (!parameters.hasNonNull("temperature")) return false;
        double t = parameters.get("temperature").asDouble();
        if (t < 16 || t > 35) return false; // 合理温度区间，防止误操作/越界
        attributes.put("temperature", t);
        // 调温即视为开机
        if ("off".equals(state)) state = str(attributes.get("hvac_mode"), "cool");
      }
      case "set_hvac_mode" -> {
        if (!parameters.hasNonNull("hvac_mode")) return false;
        String mode = parameters.get("hvac_mode").asText();
        if (!java.util.Set.of("cool", "heat", "dry", "fan_only", "auto", "off").contains(mode)) return false;
        attributes.put("hvac_mode", mode);
        state = mode;
      }
      case "set_fan_mode" -> {
        if (!parameters.hasNonNull("fan_mode")) return false;
        String fan = parameters.get("fan_mode").asText();
        if (!java.util.Set.of("auto", "low", "mid", "high").contains(fan)) return false;
        attributes.put("fan_mode", fan);
      }
      case "volume_set" -> {
        if (!parameters.hasNonNull("volume_level")) return false;
        double v = parameters.get("volume_level").asDouble();
        if (v < 0 || v > 1) return false;
        attributes.put("volume_level", v);
      }
      case "volume_mute" -> {
        if (!parameters.hasNonNull("is_volume_muted")) return false;
        attributes.put("is_volume_muted", parameters.get("is_volume_muted").asBoolean());
      }
      case "select_source" -> {
        if (!parameters.hasNonNull("source")) return false;
        attributes.put("source", parameters.get("source").asText());
      }
      case "media_play" -> state = "on";
      case "media_pause" -> state = "paused";
      case "media_next_track", "media_previous_track" -> {
        // 无真实曲目源，仅在标题上留痕，避免看起来"点了没反应"
        String title = str(attributes.get("media_title"), "");
        attributes.put("media_title", "media_next_track".equals(commandType)
            ? (title.isEmpty() ? "下一曲" : title + " ›") : "上一曲");
      }
      default -> {
        // 灯光亮度走这里（turn_on 已处理，这里兼容历史前端直接发 set brightness 的调用）
        if ("light".equals(type) && parameters.hasNonNull("brightness")) {
          attributes.put("brightness", parameters.get("brightness").asInt());
          state = "on";
        } else {
          return false;
        }
      }
    }

    deviceService.updateDeviceState(device.getHouseholdId(), device.getEntityId(), state, attributes);
    return true;
  }

  private static String str(Object value, String fallback) {
    return value == null ? fallback : String.valueOf(value);
  }

  private boolean isCommandAllowed(String command) {
    return ALLOWED_COMMAND_SET.contains(command);
  }
}
