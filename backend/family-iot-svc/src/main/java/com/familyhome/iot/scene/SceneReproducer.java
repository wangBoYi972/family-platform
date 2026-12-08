package com.familyhome.iot.scene;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把一条设备快照还原成命令序列。
 *
 * <p>对应 Home Assistant 场景激活时各领域的 reproduce_state：
 * 不直接改库，而是发出和人手点控件相同的白名单命令，
 * 这样命令日志、参数校验和红外下发走同一条路。
 * 关着的空调/电视只发关闭，避免调温或调音量把设备又唤醒。
 */
public final class SceneReproducer {

  /** 场景里一台设备要回到的状态。 */
  public record Target(String entityType, String state, Map<String, Object> attributes) {}

  /** 一条待下发命令。parameters 为空表示没有额外参数。 */
  public record Step(String commandType, Map<String, Object> parameters) {}

  private static final Set<String> HVAC_MODES = Set.of(
      "cool", "heat", "dry", "fan_only", "auto", "off");
  private static final Set<String> FAN_MODES = Set.of("auto", "low", "mid", "high");

  private SceneReproducer() {}

  public static List<Step> reproduce(Target target) {
    if (target == null || target.entityType() == null) return List.of();
    Map<String, Object> attributes = target.attributes() == null ? Map.of() : target.attributes();
    String state = target.state() == null ? "" : target.state();
    return switch (target.entityType()) {
      case "light" -> light(state, attributes);
      case "switch" -> List.of(step("on".equals(state) ? "turn_on" : "turn_off"));
      case "climate" -> climate(state, attributes);
      case "media_player" -> media(state, attributes);
      default -> List.of();
    };
  }

  private static List<Step> light(String state, Map<String, Object> attributes) {
    if (!"on".equals(state)) return List.of(step("turn_off"));
    Integer brightness = intInRange(attributes.get("brightness"), 0, 255);
    if (brightness == null) return List.of(step("turn_on"));
    return List.of(new Step("turn_on", Map.of("brightness", brightness)));
  }

  private static List<Step> climate(String state, Map<String, Object> attributes) {
    String mode = text(attributes.get("hvac_mode"));
    if (mode == null || !HVAC_MODES.contains(mode)) {
      mode = HVAC_MODES.contains(state) ? state : null;
    }
    if ("off".equals(state) || "off".equals(mode)) {
      return List.of(step("turn_off"));
    }
    List<Step> steps = new ArrayList<>();
    if (mode != null) {
      steps.add(new Step("set_hvac_mode", Map.of("hvac_mode", mode)));
    } else {
      steps.add(step("turn_on"));
    }
    Double temperature = doubleInRange(attributes.get("temperature"), 16, 35);
    if (temperature != null) {
      steps.add(new Step("set_temperature", Map.of("temperature", temperature)));
    }
    String fan = text(attributes.get("fan_mode"));
    if (fan != null && FAN_MODES.contains(fan)) {
      steps.add(new Step("set_fan_mode", Map.of("fan_mode", fan)));
    }
    return steps;
  }

  private static List<Step> media(String state, Map<String, Object> attributes) {
    if (state.isEmpty() || "off".equals(state)) return List.of(step("turn_off"));
    List<Step> steps = new ArrayList<>();
    steps.add(step("turn_on"));
    Double volume = doubleInRange(attributes.get("volume_level"), 0, 1);
    if (volume != null) {
      steps.add(new Step("volume_set", Map.of("volume_level", volume)));
    }
    if (attributes.get("is_volume_muted") instanceof Boolean muted) {
      steps.add(new Step("volume_mute", Map.of("is_volume_muted", muted)));
    }
    String source = text(attributes.get("source"));
    if (source != null) {
      steps.add(new Step("select_source", Map.of("source", source)));
    }
    if ("paused".equals(state)) {
      steps.add(step("media_pause"));
    }
    return steps;
  }

  private static Step step(String commandType) {
    return new Step(commandType, Map.of());
  }

  private static String text(Object value) {
    if (value == null) return null;
    String text = String.valueOf(value).trim();
    return text.isEmpty() ? null : text;
  }

  private static Integer intInRange(Object value, int min, int max) {
    if (!(value instanceof Number number)) return null;
    int n = number.intValue();
    if (n < min || n > max) return null;
    return n;
  }

  private static Double doubleInRange(Object value, double min, double max) {
    if (!(value instanceof Number number)) return null;
    double n = number.doubleValue();
    if (n < min || n > max) return null;
    return n;
  }
}
