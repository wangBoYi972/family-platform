package com.familyhome.iot.scene;

/**
 * 设备能力位。数值对齐 Home Assistant 2024 的实体 feature 标志，
 * 前端按同一组位决定要不要画出温度、风速、音量等控件。
 *
 * <p>灯沿用本平台已有的约定：1 = 可调亮度（HA 早期 SUPPORT_BRIGHTNESS）。
 * 空调与影音的位和 core 里的 ClimateEntityFeature / MediaPlayerEntityFeature 一致，
 * 中间空出的 64 是 HA 为了兼容旧版本故意留的。
 */
public final class EntityFeatures {

  private EntityFeatures() {}

  public static final int LIGHT_BRIGHTNESS = 1;

  public static final int CLIMATE_TARGET_TEMPERATURE = 1;
  public static final int CLIMATE_FAN_MODE = 8;
  public static final int CLIMATE_TURN_OFF = 128;
  public static final int CLIMATE_TURN_ON = 256;

  public static final int MEDIA_PAUSE = 1;
  public static final int MEDIA_VOLUME_SET = 4;
  public static final int MEDIA_VOLUME_MUTE = 8;
  public static final int MEDIA_PREVIOUS_TRACK = 16;
  public static final int MEDIA_NEXT_TRACK = 32;
  public static final int MEDIA_TURN_ON = 128;
  public static final int MEDIA_TURN_OFF = 256;
  public static final int MEDIA_SELECT_SOURCE = 2048;
  public static final int MEDIA_PLAY = 16384;

  /** 新录入空调默认具备：目标温度、风速、开关。 */
  public static final int CLIMATE_DEFAULT =
      CLIMATE_TARGET_TEMPERATURE | CLIMATE_FAN_MODE | CLIMATE_TURN_OFF | CLIMATE_TURN_ON;

  /** 新录入电视/音响默认具备：播放暂停、上下曲、音量、静音、音源、开关。 */
  public static final int MEDIA_DEFAULT =
      MEDIA_PAUSE | MEDIA_VOLUME_SET | MEDIA_VOLUME_MUTE
          | MEDIA_PREVIOUS_TRACK | MEDIA_NEXT_TRACK
          | MEDIA_TURN_ON | MEDIA_TURN_OFF
          | MEDIA_SELECT_SOURCE | MEDIA_PLAY;
}
