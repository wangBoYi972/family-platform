package com.familyhome.iot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.familyhome.iot.dto.IotCommandDTO;
import com.familyhome.iot.dto.IotSceneCreateDTO;
import com.familyhome.iot.mapper.IotDeviceSnapshotMapper;
import com.familyhome.iot.mapper.IotSceneMapper;
import com.familyhome.iot.model.IotDeviceSnapshot;
import com.familyhome.iot.model.IotScene;
import com.familyhome.iot.service.IotCommandService;
import com.familyhome.iot.service.impl.IotSceneServiceImpl;
import com.familyhome.iot.vo.IotSceneVO;
import com.familyhome.iot.vo.SceneActivateResultVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 场景保存与激活：传感器不入快照，跨家庭或已删除的设备不会被控制。
 */
@ExtendWith(MockitoExtension.class)
class IotSceneServiceTest {

  @Mock private IotSceneMapper sceneMapper;
  @Mock private IotDeviceSnapshotMapper deviceSnapshotMapper;
  @Mock private IotCommandService commandService;

  private IotSceneServiceImpl service;
  private final ObjectMapper om = new ObjectMapper();
  private static final long HOUSEHOLD = 100L;

  @BeforeEach
  void setUp() {
    service = new IotSceneServiceImpl();
    inject(service, "sceneMapper", sceneMapper);
    inject(service, "deviceSnapshotMapper", deviceSnapshotMapper);
    inject(service, "commandService", commandService);
  }

  private static void inject(Object target, String field, Object value) {
    try {
      var f = target.getClass().getDeclaredField(field);
      f.setAccessible(true);
      f.set(target, value);
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  private IotDeviceSnapshot device(String type, String entityId, String state, Map<String, Object> attributes)
      throws Exception {
    IotDeviceSnapshot device = new IotDeviceSnapshot();
    device.setHouseholdId(HOUSEHOLD);
    device.setEntityId(entityId);
    device.setEntityType(type);
    device.setState(state);
    device.setDeviceSource("IR");
    device.setAttributes(attributes == null ? null : om.writeValueAsString(attributes));
    return device;
  }

  @Test
  void createSkipsSensorAndStoresControllableState() throws Exception {
    when(sceneMapper.selectCount(any())).thenReturn(0L);
    when(deviceSnapshotMapper.selectByHouseholdId(HOUSEHOLD)).thenReturn(List.of(
        device("light", "ir.light.a", "on", Map.of("brightness", 80, "supported_features", 1)),
        device("sensor", "ir.sensor.a", "24.5", Map.of("device_class", "temperature"))
    ));

    IotSceneCreateDTO dto = new IotSceneCreateDTO();
    dto.setName(" 观影 ");
    IotSceneVO created = service.create(HOUSEHOLD, dto);

    ArgumentCaptor<IotScene> cap = ArgumentCaptor.forClass(IotScene.class);
    verify(sceneMapper).insert(cap.capture());
    IotScene saved = cap.getValue();
    assertEquals("观影", saved.getName());
    assertEquals(HOUSEHOLD, saved.getHouseholdId());
    assertTrue(saved.getSceneId().startsWith("scene."));
    assertTrue(saved.getSnapshot().contains("ir.light.a"));
    assertFalse(saved.getSnapshot().contains("ir.sensor.a"));
    assertFalse(saved.getSnapshot().contains("supported_features"));
    assertEquals(1, created.getDeviceCount());
  }

  @Test
  void duplicateNameAndEmptyHomeRejected() throws Exception {
    when(sceneMapper.selectCount(any())).thenReturn(0L, 0L, 1L, 1L);
    when(deviceSnapshotMapper.selectByHouseholdId(HOUSEHOLD)).thenReturn(List.of(
        device("switch", "ir.switch.a", "on", null)));
    IotSceneCreateDTO dto = new IotSceneCreateDTO();
    dto.setName("睡觉");
    service.create(HOUSEHOLD, dto);

    IotSceneCreateDTO again = new IotSceneCreateDTO();
    again.setName("睡觉");
    assertThrows(IllegalArgumentException.class, () -> service.create(HOUSEHOLD, again));

    when(sceneMapper.selectCount(any())).thenReturn(0L);
    when(deviceSnapshotMapper.selectByHouseholdId(HOUSEHOLD)).thenReturn(List.of(
        device("sensor", "ir.sensor.a", "unknown", null)));
    assertThrows(IllegalArgumentException.class, () -> service.create(HOUSEHOLD, dto));
  }

  @Test
  void activateAppliesLivingDeviceAndSkipsDeletedOne() throws Exception {
    IotScene scene = new IotScene();
    scene.setId(7L);
    scene.setHouseholdId(HOUSEHOLD);
    scene.setSceneId("scene.demo0001");
    scene.setName("观影");
    scene.setSnapshot(om.writeValueAsString(List.of(
        Map.of("entityId", "ir.light.a", "entityType", "light", "state", "on",
            "attributes", Map.of("brightness", 80)),
        Map.of("entityId", "ir.light.gone", "entityType", "light", "state", "off",
            "attributes", Map.of())
    )));
    when(sceneMapper.selectOne(any())).thenReturn(scene);
    IotDeviceSnapshot living = device("light", "ir.light.a", "off", Map.of());
    when(deviceSnapshotMapper.selectOne(any())).thenReturn(living).thenReturn(null);

    SceneActivateResultVO result = service.activate(HOUSEHOLD, 3L, "scene.demo0001");

    assertEquals(1, result.getApplied());
    assertEquals(1, result.getSkipped());
    assertTrue(result.getFailed().isEmpty());
    ArgumentCaptor<IotCommandDTO> command = ArgumentCaptor.forClass(IotCommandDTO.class);
    verify(commandService).executeCommand(eq(HOUSEHOLD), eq(3L), eq("ir.light.a"), command.capture());
    assertEquals("turn_on", command.getValue().getCommandType());
    assertEquals(80, command.getValue().getParameters().get("brightness").asInt());
    verify(commandService, never()).executeCommand(eq(HOUSEHOLD), anyLong(), eq("ir.light.gone"), any());
  }

  @Test
  void activateUnknownSceneRejected() {
    when(sceneMapper.selectOne(any())).thenReturn(null);
    assertThrows(IllegalArgumentException.class, () -> service.activate(HOUSEHOLD, 3L, "scene.nope"));
  }

  @Test
  void deleteOnlyOwnScene() {
    IotScene scene = new IotScene();
    scene.setId(7L);
    scene.setSceneId("scene.demo0001");
    when(sceneMapper.selectOne(any())).thenReturn(scene);
    service.delete(HOUSEHOLD, "scene.demo0001");
    verify(sceneMapper).deleteById(7L);
  }
}
