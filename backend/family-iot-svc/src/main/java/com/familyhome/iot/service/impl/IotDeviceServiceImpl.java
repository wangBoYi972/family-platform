package com.familyhome.iot.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.familyhome.iot.dto.IotDeviceUpsertDTO;
import com.familyhome.iot.mapper.IotDeviceSnapshotMapper;
import com.familyhome.iot.model.IotDeviceSnapshot;
import com.familyhome.iot.scene.EntityFeatures;
import com.familyhome.iot.service.IotDeviceService;
import com.familyhome.iot.vo.AreaDevicesVO;
import com.familyhome.iot.vo.DeviceStateEventVO;
import com.familyhome.iot.vo.DeviceTestResultVO;
import com.familyhome.iot.vo.IotDeviceVO;
import com.familyhome.messaging.OutboxEventStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 设备服务实现（红外遥控直控）
 *
 * <p>设备全部由家庭成员自己录入并保存（device_source=IR），命令执行只更新本地快照
 * 并记录命令日志；真实硬件的遥控效果由红外发射器在家庭侧完成，平台不直接接触硬件。
 */
@Slf4j
@Service
public class IotDeviceServiceImpl implements IotDeviceService {

  @Autowired
  private IotDeviceSnapshotMapper deviceSnapshotMapper;

  @Autowired(required = false)
  private OutboxEventStore outboxEventStore;

  private final ObjectMapper objectMapper = new ObjectMapper();

  @Override
  public List<AreaDevicesVO> getDevicesByArea(Long householdId) {
    List<IotDeviceSnapshot> devices = deviceSnapshotMapper.selectByHouseholdId(householdId);

    // 按区域分组。场景存在独立的 iot_scene 表，不会混进设备列表。
    Map<String, List<IotDeviceSnapshot>> grouped = devices.stream()
        .collect(Collectors.groupingBy(
            d -> d.getAreaName() != null ? d.getAreaName() : "未分组"
        ));

    // 转换为 VO 列表
    return grouped.entrySet().stream()
        .map(entry -> new AreaDevicesVO(
            entry.getKey(),
            entry.getValue().stream()
                .map(this::toDeviceVO)
                .collect(Collectors.toList())
        ))
        .collect(Collectors.toList());
  }

  @Override
  public void updateDeviceState(Long householdId, String entityId, String state, Map<String, Object> attributes) {
    IotDeviceSnapshot snapshot = deviceSnapshotMapper.selectOne(
        new QueryWrapper<IotDeviceSnapshot>()
            .eq("household_id", householdId)
            .eq("entity_id", entityId)
    );

    if (snapshot != null) {
      snapshot.setState(state);
      if (attributes != null) {
        try {
          snapshot.setAttributes(objectMapper.writeValueAsString(attributes));
        } catch (Exception e) {
          log.warn("序列化设备属性失败: {}", e.getMessage());
        }
      }
      snapshot.setIsOnline(true);
      deviceSnapshotMapper.updateById(snapshot);

      // 发布设备状态变化事件
      if (outboxEventStore != null) {
        try {
          DeviceStateEventVO eventPayload = new DeviceStateEventVO(
              entityId,
              snapshot.getDeviceName(),
              state,
              System.currentTimeMillis()
          );

          // 转换 VO 为 Map 供 Outbox 使用
          java.util.Map<String, Object> eventMap = objectMapper.convertValue(
              eventPayload,
              new com.fasterxml.jackson.core.type.TypeReference<java.util.Map<String, Object>>() {}
          );

          outboxEventStore.append(
              "device",
              entityId,
              "device.state",
              householdId,
              eventMap
          );
        } catch (Exception e) {
          log.error("发布设备状态事件失败", e);
        }
      }
    }
  }

  // ---------------------------------------------------------------- 自录红外设备 CRUD

  /** 可录入的设备类型：灯/插座/空调/电视音响/传感器。 */
  private static final Set<String> IR_TYPES = Set.of(
      "light", "switch", "climate", "media_player", "sensor");

  /** 传感器类别 → 单位，对齐 Home Assistant device_class。 */
  private static final Map<String, String> SENSOR_UNITS = Map.of(
      "temperature", "°C",
      "humidity", "%",
      "battery", "%",
      "illuminance", "lx",
      "power", "W"
  );

  @Override
  public IotDeviceVO addManualDevice(Long householdId, IotDeviceUpsertDTO dto) {
    String type = normalizeType(dto.getEntityType());
    String entityId = "ir." + type + "." + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    IotDeviceSnapshot snapshot = new IotDeviceSnapshot();
    snapshot.setHouseholdId(householdId);
    snapshot.setEntityId(entityId);
    snapshot.setEntityType(type);
    snapshot.setDeviceName(dto.getDeviceName().trim());
    snapshot.setBrand(dto.getBrand() == null || dto.getBrand().isBlank() ? null : dto.getBrand().trim());
    snapshot.setAreaName(dto.getAreaName() == null || dto.getAreaName().isBlank()
        ? "自定义" : dto.getAreaName().trim());
    String deviceClass = normalizeDeviceClass(type, dto.getDeviceClass());
    snapshot.setState(initialState(type, dto.getState()));
    snapshot.setAttributes(initialAttributes(type, deviceClass, dto.getAttributes()));
    snapshot.setDeviceSource("IR");
    snapshot.setIsOnline(true);
    deviceSnapshotMapper.insert(snapshot);
    log.info("家庭 {} 录入红外设备 {} ({})", householdId, entityId, type);
    return toDeviceVO(deviceSnapshotMapper.selectById(snapshot.getId()));
  }

  @Override
  public IotDeviceVO updateManualDevice(Long householdId, String entityId, IotDeviceUpsertDTO dto) {
    IotDeviceSnapshot snapshot = findIrDevice(householdId, entityId);
    snapshot.setDeviceName(dto.getDeviceName().trim());
    snapshot.setBrand(dto.getBrand() == null || dto.getBrand().isBlank() ? null : dto.getBrand().trim());
    snapshot.setAreaName(dto.getAreaName() == null || dto.getAreaName().isBlank()
        ? "自定义" : dto.getAreaName().trim());
    // 类型不允许修改（命令白名单按类型校验，改类型会造成语义混乱）；如需换类型请删除后重新录入
    if (dto.getState() != null && !dto.getState().isBlank()) {
      snapshot.setState(dto.getState().trim());
    }
    if (dto.getAttributes() != null) {
      snapshot.setAttributes(attributesJson(dto.getAttributes()));
    }
    deviceSnapshotMapper.updateById(snapshot);
    return toDeviceVO(deviceSnapshotMapper.selectById(snapshot.getId()));
  }

  @Override
  public void deleteManualDevice(Long householdId, String entityId) {
    IotDeviceSnapshot snapshot = findIrDevice(householdId, entityId);
    deviceSnapshotMapper.deleteById(snapshot.getId());
    log.info("家庭 {} 删除红外设备 {}", householdId, entityId);
  }

  /** 只查本家庭自录设备，避免越权改/删。 */
  private IotDeviceSnapshot findIrDevice(Long householdId, String entityId) {
    IotDeviceSnapshot snapshot = deviceSnapshotMapper.selectOne(
        new QueryWrapper<IotDeviceSnapshot>()
            .eq("household_id", householdId)
            .eq("entity_id", entityId)
            .eq("device_source", "IR"));
    if (snapshot == null) {
      throw new IllegalArgumentException("设备不存在或不可修改");
    }
    return snapshot;
  }

  private String normalizeType(String raw) {
    if (raw == null || raw.isBlank()) throw new IllegalArgumentException("设备类型不能为空");
    String type = raw.trim().toLowerCase(java.util.Locale.ROOT);
    if (!IR_TYPES.contains(type)) {
      throw new IllegalArgumentException("不支持的设备类型：" + raw);
    }
    return type;
  }

  private String attributesJson(JsonNode attributes) {
    if (attributes == null || attributes.isNull()) return null;
    if (!attributes.isObject()) throw new IllegalArgumentException("设备属性必须是 JSON 对象");
    return attributes.toString();
  }

  /**
   * 传感器没有开关，读数未知时用 HA 的 unknown，而不是 off。
   */
  private String initialState(String type, String raw) {
    String state = raw == null ? "" : raw.trim();
    if ("sensor".equals(type)) {
      if (state.isEmpty()) return "unknown";
      if (state.length() > 32) throw new IllegalArgumentException("传感器读数最多 32 字");
      return state;
    }
    return state.isEmpty() ? "off" : state;
  }

  private String normalizeDeviceClass(String type, String raw) {
    if (raw == null || raw.isBlank()) {
      return "sensor".equals(type) ? "temperature" : null;
    }
    String value = raw.trim().toLowerCase(java.util.Locale.ROOT);
    if (!"sensor".equals(type)) {
      throw new IllegalArgumentException("只有传感器可以设置设备类别");
    }
    if (!SENSOR_UNITS.containsKey(value)) {
      throw new IllegalArgumentException("不支持的传感器类别：" + raw);
    }
    return value;
  }

  /**
   * 没传属性时补上 HA 风格的默认能力，让新灯能调亮度、新空调能调温和风速。
   * 调用方传了的字段覆盖默认值。
   */
  private String initialAttributes(String type, String deviceClass, JsonNode custom) {
    Map<String, Object> merged = new LinkedHashMap<>(defaultAttributes(type, deviceClass));
    if (custom != null && !custom.isNull()) {
      if (!custom.isObject()) throw new IllegalArgumentException("设备属性必须是 JSON 对象");
      custom.fields().forEachRemaining(entry ->
          merged.put(entry.getKey(), objectMapper.convertValue(entry.getValue(), Object.class)));
    }
    if (merged.isEmpty()) return null;
    try {
      return objectMapper.writeValueAsString(merged);
    } catch (Exception e) {
      throw new IllegalArgumentException("设备属性无法保存");
    }
  }

  private Map<String, Object> defaultAttributes(String type, String deviceClass) {
    Map<String, Object> attributes = new LinkedHashMap<>();
    switch (type) {
      case "light" -> {
        attributes.put("supported_features", EntityFeatures.LIGHT_BRIGHTNESS);
        attributes.put("brightness", 255);
      }
      case "climate" -> {
        attributes.put("supported_features", EntityFeatures.CLIMATE_DEFAULT);
        attributes.put("temperature", 26);
        attributes.put("hvac_mode", "off");
        attributes.put("fan_mode", "auto");
        attributes.put("hvac_modes", List.of("cool", "heat", "dry", "fan_only", "auto", "off"));
        attributes.put("fan_modes", List.of("auto", "low", "mid", "high"));
      }
      case "media_player" -> {
        attributes.put("supported_features", EntityFeatures.MEDIA_DEFAULT);
        attributes.put("volume_level", 0.3);
        attributes.put("is_volume_muted", false);
      }
      case "sensor" -> {
        String kind = deviceClass == null ? "temperature" : deviceClass;
        attributes.put("device_class", kind);
        attributes.put("unit_of_measurement", SENSOR_UNITS.getOrDefault(kind, ""));
      }
      default -> {
        // 插座只有开关，没有额外能力位
      }
    }
    return attributes;
  }

  private IotDeviceVO toDeviceVO(IotDeviceSnapshot snapshot) {
    IotDeviceVO vo = new IotDeviceVO();
    vo.setEntityId(snapshot.getEntityId());
    vo.setDeviceName(snapshot.getDeviceName());
    vo.setBrand(snapshot.getBrand());
    vo.setEntityType(snapshot.getEntityType());
    vo.setDeviceSource(snapshot.getDeviceSource());
    vo.setAreaName(snapshot.getAreaName());
    vo.setState(snapshot.getState());
    vo.setAttributes(readAttributes(snapshot.getAttributes()));
    vo.setIsOnline(snapshot.getIsOnline());
    vo.setUpdatedAt(snapshot.getUpdatedAt());
    return vo;
  }

  /** 库里的 attributes 是 JSON 文本，VO 对外仍给 JsonNode，前端拿 attributes.brightness 直接用。 */
  private JsonNode readAttributes(String raw) {
    if (raw == null || raw.isBlank()) return null;
    try {
      return objectMapper.readTree(raw);
    } catch (Exception e) {
      log.warn("解析设备属性失败: {}", e.getMessage());
      return null;
    }
  }

  // ---------------------------------------------------------------- 设备响应探测

  @Override
  public DeviceTestResultVO testDevice(Long householdId, String entityId) {
    // 家庭隔离：只能探测本家庭名下的设备
    IotDeviceSnapshot snapshot = deviceSnapshotMapper.selectOne(
        new QueryWrapper<IotDeviceSnapshot>()
            .eq("household_id", householdId)
            .eq("entity_id", entityId));
    if (snapshot == null) {
      throw new IllegalArgumentException("设备不存在");
    }
    String name = snapshot.getDeviceName() != null ? snapshot.getDeviceName() : entityId;
    return DeviceTestResultVO.simulated(name);
  }
}
