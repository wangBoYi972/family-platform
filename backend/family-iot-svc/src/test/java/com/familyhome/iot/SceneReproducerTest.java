package com.familyhome.iot;

import com.familyhome.iot.scene.SceneReproducer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 场景重放：关着的设备只发关闭，开着的设备按属性补温度、亮度、音量。
 */
class SceneReproducerTest {

  @Test
  void offDevicesOnlyTurnOff() {
    assertCommands("climate", "off", Map.of("temperature", 26, "hvac_mode", "off"), "turn_off");
    assertCommands("media_player", "off", Map.of("volume_level", 0.4), "turn_off");
    assertCommands("light", "off", Map.of("brightness", 200), "turn_off");
    assertCommands("switch", "on", Map.of(), "turn_on");
  }

  @Test
  void climateOnReplaysModeTemperatureAndFan() {
    List<SceneReproducer.Step> steps = SceneReproducer.reproduce(new SceneReproducer.Target(
        "climate", "cool", Map.of("hvac_mode", "cool", "temperature", 22, "fan_mode", "high")));
    assertEquals(List.of("set_hvac_mode", "set_temperature", "set_fan_mode"),
        steps.stream().map(SceneReproducer.Step::commandType).toList());
    assertEquals("cool", steps.get(0).parameters().get("hvac_mode"));
    assertEquals(22, ((Number) steps.get(1).parameters().get("temperature")).intValue());
    assertEquals("high", steps.get(2).parameters().get("fan_mode"));
  }

  @Test
  void climateRejectsOutOfRangeTemperatureBySkippingIt() {
    List<SceneReproducer.Step> steps = SceneReproducer.reproduce(new SceneReproducer.Target(
        "climate", "heat", Map.of("hvac_mode", "heat", "temperature", 99)));
    assertEquals(List.of("set_hvac_mode"), steps.stream().map(SceneReproducer.Step::commandType).toList());
  }

  @Test
  void lightOnCarriesBrightnessAndPausedMediaEndsWithPause() {
    List<SceneReproducer.Step> light = SceneReproducer.reproduce(new SceneReproducer.Target(
        "light", "on", Map.of("brightness", 80)));
    assertEquals("turn_on", light.get(0).commandType());
    assertEquals(80, light.get(0).parameters().get("brightness"));

    List<SceneReproducer.Step> media = SceneReproducer.reproduce(new SceneReproducer.Target(
        "media_player", "paused",
        Map.of("volume_level", 0.3, "is_volume_muted", false, "source", "HDMI 1")));
    assertEquals(List.of("turn_on", "volume_set", "volume_mute", "select_source", "media_pause"),
        media.stream().map(SceneReproducer.Step::commandType).toList());
  }

  @Test
  void sensorIsNotReplayed() {
    assertTrue(SceneReproducer.reproduce(new SceneReproducer.Target(
        "sensor", "24.5", Map.of("device_class", "temperature"))).isEmpty());
  }

  private static void assertCommands(String type, String state, Map<String, Object> attributes, String... commands) {
    List<String> actual = SceneReproducer.reproduce(new SceneReproducer.Target(type, state, attributes))
        .stream().map(SceneReproducer.Step::commandType).toList();
    assertEquals(List.of(commands), actual);
  }
}
