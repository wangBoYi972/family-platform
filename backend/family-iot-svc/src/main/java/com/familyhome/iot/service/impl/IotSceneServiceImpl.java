package com.familyhome.iot.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.familyhome.iot.dto.IotCommandDTO;
import com.familyhome.iot.dto.IotSceneCreateDTO;
import com.familyhome.iot.mapper.IotDeviceSnapshotMapper;
import com.familyhome.iot.mapper.IotSceneMapper;
import com.familyhome.iot.model.IotDeviceSnapshot;
import com.familyhome.iot.model.IotScene;
import com.familyhome.iot.scene.SceneReproducer;
import com.familyhome.iot.service.IotCommandService;
import com.familyhome.iot.service.IotSceneService;
import com.familyhome.iot.vo.IotSceneVO;
import com.familyhome.iot.vo.SceneActivateResultVO;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 场景服务。快照只保留命令能恢复的字段；激活时逐台重放，一台失败不影响其余设备。
 */
@Slf4j
@Service
public class IotSceneServiceImpl implements IotSceneService {

  static final int MAX_SCENES = 20;

  private static final Set<String> CONTROLLABLE = Set.of(
      "light", "switch", "climate", "media_player");

  /** 快照里只留这些属性，避免把 supported_features 这类元数据也当成要恢复的状态。 */
  private static final Map<String, List<String>> KEPT_ATTRIBUTES = Map.of(
      "light", List.of("brightness"),
      "climate", List.of("temperature", "hvac_mode", "fan_mode"),
      "media_player", List.of("volume_level", "is_volume_muted", "source")
  );

  @Autowired
  private IotSceneMapper sceneMapper;

  @Autowired
  private IotDeviceSnapshotMapper deviceSnapshotMapper;

  @Autowired
  private IotCommandService commandService;

  private final ObjectMapper objectMapper = new ObjectMapper();

  @Override
  public List<IotSceneVO> list(Long householdId) {
    return sceneMapper.selectList(new QueryWrapper<IotScene>()
            .eq("household_id", householdId)
            .orderByDesc("updated_at"))
        .stream()
        .map(this::toVO)
        .toList();
  }

  @Override
  public IotSceneVO create(Long householdId, IotSceneCreateDTO dto) {
    String name = dto.getName() == null ? "" : dto.getName().trim();
    if (name.isEmpty()) throw new IllegalArgumentException("场景名称不能为空");
    if (name.length() > 32) throw new IllegalArgumentException("场景名称最多 32 字");

    Long existing = sceneMapper.selectCount(new QueryWrapper<IotScene>()
        .eq("household_id", householdId));
    if (existing != null && existing >= MAX_SCENES) {
      throw new IllegalArgumentException("场景最多保存 20 个");
    }
    Long sameName = sceneMapper.selectCount(new QueryWrapper<IotScene>()
        .eq("household_id", householdId)
        .eq("name", name));
    if (sameName != null && sameName > 0) {
      throw new IllegalArgumentException("已经有同名场景");
    }

    List<Map<String, Object>> snapshot = capture(householdId, dto.getEntityIds());
    IotScene row = new IotScene();
    row.setHouseholdId(householdId);
    row.setSceneId("scene." + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 10));
    row.setName(name);
    row.setSnapshot(writeJson(snapshot));
    try {
      sceneMapper.insert(row);
    } catch (DataIntegrityViolationException e) {
      throw new IllegalArgumentException("已经有同名场景");
    }
    log.info("家庭 {} 保存场景 {}，{} 台设备", householdId, row.getSceneId(), snapshot.size());
    return toVO(row);
  }

  @Override
  public SceneActivateResultVO activate(Long householdId, Long userId, String sceneId) {
    IotScene scene = find(householdId, sceneId);
    List<Map<String, Object>> items = readItems(scene.getSnapshot());
    int applied = 0;
    int skipped = 0;
    List<String> failed = new ArrayList<>();

    for (Map<String, Object> item : items) {
      String entityId = text(item.get("entityId"));
      String entityType = text(item.get("entityType"));
      if (entityId == null || entityType == null) {
        skipped++;
        continue;
      }
      IotDeviceSnapshot device = deviceSnapshotMapper.selectOne(new QueryWrapper<IotDeviceSnapshot>()
          .eq("household_id", householdId)
          .eq("entity_id", entityId));
      if (device == null || !entityType.equals(device.getEntityType())) {
        skipped++;
        continue;
      }
      Map<String, Object> attributes = attributesOf(item.get("attributes"));
      List<SceneReproducer.Step> steps = SceneReproducer.reproduce(
          new SceneReproducer.Target(entityType, text(item.get("state")), attributes));
      if (steps.isEmpty()) {
        skipped++;
        continue;
      }
      if (runSteps(householdId, userId, entityId, steps)) {
        applied++;
      } else {
        failed.add(entityId);
      }
    }

    log.info("家庭 {} 执行场景 {}，成功 {}，跳过 {}，失败 {}",
        householdId, sceneId, applied, skipped, failed.size());
    if (applied == 0 && !failed.isEmpty()) {
      throw new IllegalArgumentException("场景没有成功控制任何设备");
    }
    return new SceneActivateResultVO(applied, skipped, failed);
  }

  @Override
  public void delete(Long householdId, String sceneId) {
    IotScene scene = find(householdId, sceneId);
    sceneMapper.deleteById(scene.getId());
    log.info("家庭 {} 删除场景 {}", householdId, sceneId);
  }

  private boolean runSteps(Long householdId, Long userId, String entityId, List<SceneReproducer.Step> steps) {
    for (SceneReproducer.Step step : steps) {
      IotCommandDTO command = new IotCommandDTO();
      command.setCommandType(step.commandType());
      if (!step.parameters().isEmpty()) {
        command.setParameters(objectMapper.valueToTree(step.parameters()));
      }
      try {
        commandService.executeCommand(householdId, userId, entityId, command);
      } catch (Exception e) {
        log.warn("场景执行 {} {} 失败: {}", entityId, step.commandType(), e.getMessage());
        return false;
      }
    }
    return true;
  }

  private List<Map<String, Object>> capture(Long householdId, List<String> entityIds) {
    List<IotDeviceSnapshot> devices = deviceSnapshotMapper.selectByHouseholdId(householdId);
    if (entityIds != null && !entityIds.isEmpty()) {
      Set<String> wanted = new LinkedHashSet<>();
      for (String id : entityIds) {
        if (id != null && !id.isBlank()) wanted.add(id.trim());
      }
      if (wanted.isEmpty()) {
        throw new IllegalArgumentException("场景包含不存在的设备");
      }
      devices = devices.stream().filter(d -> wanted.contains(d.getEntityId())).toList();
      if (devices.size() != wanted.size()) {
        throw new IllegalArgumentException("场景包含不存在的设备");
      }
    }
    List<Map<String, Object>> snapshot = new ArrayList<>();
    for (IotDeviceSnapshot device : devices) {
      if (!CONTROLLABLE.contains(device.getEntityType())) continue;
      snapshot.add(captureOne(device));
    }
    if (snapshot.isEmpty()) {
      throw new IllegalArgumentException("当前没有可以记入场景的设备");
    }
    return snapshot;
  }

  private Map<String, Object> captureOne(IotDeviceSnapshot device) {
    Map<String, Object> source = readMap(device.getAttributes());
    Map<String, Object> kept = new LinkedHashMap<>();
    for (String key : KEPT_ATTRIBUTES.getOrDefault(device.getEntityType(), List.of())) {
      if (source.get(key) != null) kept.put(key, source.get(key));
    }
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("entityId", device.getEntityId());
    item.put("entityType", device.getEntityType());
    item.put("state", device.getState());
    item.put("attributes", kept);
    return item;
  }

  private IotScene find(Long householdId, String sceneId) {
    IotScene scene = sceneMapper.selectOne(new QueryWrapper<IotScene>()
        .eq("household_id", householdId)
        .eq("scene_id", sceneId));
    if (scene == null) throw new IllegalArgumentException("场景不存在");
    return scene;
  }

  private IotSceneVO toVO(IotScene scene) {
    IotSceneVO vo = new IotSceneVO();
    vo.setSceneId(scene.getSceneId());
    vo.setName(scene.getName());
    vo.setDeviceCount(readItems(scene.getSnapshot()).size());
    vo.setUpdatedAt(scene.getUpdatedAt());
    return vo;
  }

  private List<Map<String, Object>> readItems(String raw) {
    if (raw == null || raw.isBlank()) return List.of();
    try {
      List<Map<String, Object>> items = objectMapper.readValue(raw, new TypeReference<>() {});
      return items == null ? List.of() : items;
    } catch (Exception e) {
      log.warn("解析场景快照失败: {}", e.getMessage());
      return List.of();
    }
  }

  private Map<String, Object> readMap(String raw) {
    if (raw == null || raw.isBlank()) return Map.of();
    try {
      Map<String, Object> map = objectMapper.readValue(raw, new TypeReference<>() {});
      return map == null ? Map.of() : map;
    } catch (Exception e) {
      return Map.of();
    }
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> attributesOf(Object raw) {
    if (raw instanceof Map<?, ?> map) return (Map<String, Object>) map;
    return Map.of();
  }

  private String writeJson(Object value) {
    try {
      return objectMapper.writeValueAsString(value);
    } catch (Exception e) {
      throw new IllegalArgumentException("场景无法保存");
    }
  }

  private static String text(Object value) {
    if (value == null) return null;
    String text = String.valueOf(value).trim();
    return text.isEmpty() ? null : text;
  }
}
