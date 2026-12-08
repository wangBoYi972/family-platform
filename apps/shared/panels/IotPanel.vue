<template>
  <div class="iot-panel">
    <!-- 加载中 -->
    <div v-if="loading" class="mf-empty">正在读取家里的设备…</div>

    <template v-else>
      <div class="panel-bar">
        <span class="mf-chip">红外控制</span>
        <div class="panel-bar-actions">
          <button class="mini-btn solid-mini" @click="openAddDialog">＋ 添加设备</button>
        </div>
      </div>

      <div v-if="hubOffline" class="offline-banner">⚠️ 设备暂时都离线了，状态可能不是最新的</div>
      <p v-if="error" class="error-line">{{ error }}</p>

      <div class="scene-bar">
        <div class="scene-head">
          <span class="mf-section__title">场景</span>
          <button class="mini-btn" :disabled="!areaKeys.length" @click="openSceneDialog">保存当前状态</button>
        </div>
        <div v-if="scenes.length" class="chip-row">
          <span v-for="scene in scenes" :key="scene.sceneId" class="scene-chip">
            <button
              class="chip"
              :disabled="sceneBusy === scene.sceneId"
              @click="activateScene(scene)"
            >🎬 {{ scene.name }}</button>
            <button class="scene-x" :aria-label="'删除' + scene.name" @click="sceneToDelete = scene">×</button>
          </span>
        </div>
        <p v-else class="scene-empty">还没有场景。把灯、空调、电视调到想要的状态，再点「保存当前状态」。</p>
        <p v-if="sceneToDelete" class="scene-confirm">
          删除「{{ sceneToDelete.name }}」？
          <button class="mini-btn" @click="confirmDeleteScene">删除</button>
          <button class="mini-btn" @click="sceneToDelete = null">取消</button>
        </p>
        <p v-if="sceneHint" class="scene-hint">{{ sceneHint }}</p>
      </div>

      <div v-if="loadError" class="mf-empty">{{ loadError }}</div>

      <template v-else>
        <div v-for="(devices, area) in devicesByArea" :key="area" class="area-block">
          <div class="mf-section">
            <span class="mf-section__title">{{ area }}</span>
            <span class="area-count">{{ devices.length }} 台</span>
          </div>
          <div class="devices-grid">
            <!-- 设备卡片：图标 / 名称 / 品牌 / 状态，点击进明细 -->
            <div
              v-for="device in devices"
              :key="device.entityId"
              class="device-card mf-card"
              :class="{ offline: device.isOnline === false, active: isOn(device) }"
              @click="openDetail(device)"
            >
              <div class="card-icon-wrap">
                <span class="card-icon">{{ getDeviceIcon(device) }}</span>
              </div>
              <div class="card-name">{{ device.deviceName || device.entityId }}</div>
              <div class="card-brand">{{ device.brand || brandFallback(device) }}</div>
              <div class="card-status">
                <span class="status-dot" :class="{ on: isOn(device), off: !isOn(device) }"></span>
                {{ statusText(device) }}
              </div>
            </div>
          </div>
        </div>

        <div v-if="!areaKeys.length" class="mf-empty">
          <span class="mf-empty__mark">🛋️</span>
          <span>还没有设备，点「添加设备」用红外配对空调、电视等家电</span>
        </div>
      </template>
    </template>

    <!-- ============ 设备明细（点击卡片进入） ============ -->
    <div v-if="detailDevice" class="detail-overlay" @click.self="closeDetail">
      <div class="detail-sheet">
        <div class="detail-head">
          <view class="icon-btn back-icon" role="button" aria-label="返回" @click="closeDetail">←</view>
          <span class="detail-title">设备明细</span>
          <span class="detail-entity">{{ detailDevice.entityId }}</span>
        </div>

        <div class="detail-hero">
          <span class="detail-icon">{{ getDeviceIcon(detailDevice) }}</span>
          <div class="detail-hero-meta">
            <div class="detail-name">{{ detailDevice.deviceName || detailDevice.entityId }}</div>
            <div class="detail-brand">{{ detailDevice.brand || brandFallback(detailDevice) }} · {{ detailDevice.areaName || '未分组' }}</div>
            <div class="detail-state">
              <span class="status-dot" :class="{ on: isOn(detailDevice), off: !isOn(detailDevice) }"></span>
              {{ statusText(detailDevice) }}
            </div>
          </div>
          <button
            v-if="isSwitchable(detailDevice)"
            class="power-btn"
            :class="{ on: isOn(detailDevice) }"
            :disabled="pending[detailDevice.entityId]"
            @click="toggle(detailDevice)"
          >{{ isOn(detailDevice) ? "⏻ 关闭" : "⏻ 开启" }}</button>
        </div>

        <div v-if="pending[detailDevice.entityId]" class="detail-pending">指令下发中…</div>

        <!-- 灯：亮度 -->
        <div v-if="detailDevice.entityType === 'light' && isOn(detailDevice) && supportsColorControl(detailDevice)" class="detail-section">
          <div class="section-label">亮度</div>
          <div class="brightness-row">
            <div
              class="track"
              @click="jumpBrightness(detailDevice, $event)"
              @touchstart.prevent="startDrag(detailDevice, $event)"
              @touchmove.prevent="moveDrag(detailDevice, $event)"
              @touchend="endDrag(detailDevice)"
              @mousedown="startDrag(detailDevice, $event)"
              @mousemove="moveDrag(detailDevice, $event)"
              @mouseup="endDrag(detailDevice)"
            >
              <div class="track-fill" :style="{ width: brightnessPct(detailDevice) + '%' }"></div>
              <div class="track-knob" :style="{ left: brightnessPct(detailDevice) + '%' }"></div>
            </div>
            <span class="range-num">{{ brightnessPct(detailDevice) }}%</span>
          </div>
        </div>

        <!-- 传感器：读数 -->
        <div v-else-if="detailDevice.entityType === 'sensor'" class="detail-section">
          <div class="section-label">当前读数</div>
          <div class="sensor-value">{{ getSensorValue(detailDevice) }}</div>
        </div>

        <!-- 空调：温度 / 模式 / 风速。缺能力位的旧设备仍全部显示。 -->
        <div v-else-if="detailDevice.entityType === 'climate'" class="detail-section">
          <template v-if="showTemp(detailDevice)">
            <div class="section-label">温度控制</div>
            <div class="temp-readout">
              <span class="temp-now">{{ targetTemp(detailDevice) }}<small>°C</small></span>
              <span v-if="currentTemp(detailDevice)" class="temp-current">当前室温 {{ currentTemp(detailDevice) }}°C</span>
            </div>
            <div class="temp-adjust">
              <button :disabled="pending[detailDevice.entityId]" @click="adjustTemp(detailDevice, -1)">−</button>
              <span>目标温度（16–35°C）</span>
              <button :disabled="pending[detailDevice.entityId]" @click="adjustTemp(detailDevice, 1)">＋</button>
            </div>
          </template>
          <div class="chip-block">
            <div class="section-label">运行模式</div>
            <div class="chip-row">
              <button
                v-for="m in hvacModes(detailDevice)"
                :key="m"
                class="chip"
                :class="{ selected: hvacMode(detailDevice) === m }"
                :disabled="pending[detailDevice.entityId]"
                @click="setHvacMode(detailDevice, m)"
              >{{ modeLabel(m) }}</button>
            </div>
          </div>
          <div v-if="showFan(detailDevice)" class="chip-block">
            <div class="section-label">风速</div>
            <div class="chip-row">
              <button
                v-for="f in fanModes(detailDevice)"
                :key="f"
                class="chip"
                :class="{ selected: fanMode(detailDevice) === f }"
                :disabled="pending[detailDevice.entityId]"
                @click="setFanMode(detailDevice, f)"
              >{{ modeLabel(f) }}</button>
            </div>
          </div>
        </div>

        <!-- 电视 / 音响 -->
        <div v-else-if="detailDevice.entityType === 'media_player'" class="detail-section">
          <div v-if="showSource(detailDevice)" class="chip-block">
            <div class="section-label">{{ isTv(detailDevice) ? '频道 / 信号源' : '音源' }}</div>
            <div class="chip-row">
              <button
                v-for="s in sources(detailDevice)"
                :key="s"
                class="chip"
                :class="{ selected: currentSource(detailDevice) === s }"
                :disabled="pending[detailDevice.entityId]"
                @click="selectSource(detailDevice, s)"
              >{{ s }}</button>
            </div>
          </div>
          <div v-if="showVolume(detailDevice) || showMute(detailDevice)" class="chip-block">
            <div class="section-label">音量 <span v-if="showVolume(detailDevice)" class="label-inline">{{ volumePct(detailDevice) }}%</span></div>
            <div class="volume-row">
              <button v-if="showMute(detailDevice)" class="round-btn" :disabled="pending[detailDevice.entityId]" @click="toggleMute(detailDevice)">
                {{ isMuted(detailDevice) ? "🔇" : "🔊" }}
              </button>
              <button v-if="showVolume(detailDevice)" class="round-btn" :disabled="pending[detailDevice.entityId]" @click="adjustVolume(detailDevice, -10)">−</button>
              <span v-if="showVolume(detailDevice)" class="volume-num">{{ volumePct(detailDevice) }}%</span>
              <button v-if="showVolume(detailDevice)" class="round-btn" :disabled="pending[detailDevice.entityId]" @click="adjustVolume(detailDevice, 10)">＋</button>
            </div>
          </div>
          <div v-if="showTransport(detailDevice)" class="chip-block">
            <div class="section-label">播放控制</div>
            <div class="play-row">
              <button v-if="showTrack(detailDevice, 'previous')" :disabled="pending[detailDevice.entityId]" @click="mediaCmd(detailDevice, 'media_previous_track')">⏮</button>
              <button
                v-if="showPlay(detailDevice)"
                class="play-main"
                :disabled="pending[detailDevice.entityId]"
                @click="mediaCmd(detailDevice, detailDevice.state === 'paused' ? 'media_play' : 'media_pause')"
              >{{ detailDevice.state === 'paused' ? '▶' : '⏸' }}</button>
              <button v-if="showTrack(detailDevice, 'next')" :disabled="pending[detailDevice.entityId]" @click="mediaCmd(detailDevice, 'media_next_track')">⏭</button>
            </div>
          </div>
        </div>

        <!-- 绑定后：连接诊断（日常控制走网络，不再依赖红外） -->
        <div class="detail-section test-section">
          <div class="section-label">连接诊断</div>
          <button
            class="ghost-btn test-btn"
            :disabled="testingDevice === detailDevice.entityId"
            @click="testDevice(detailDevice)"
          >{{ testingDevice === detailDevice.entityId ? "诊断中…" : "检测连接状态" }}</button>
          <div v-if="testResult" class="test-result" :class="{ fail: !testResult.ok }">
            <span class="test-badge" :class="{ real: testResult.ok, sim: !testResult.ok }">
              {{ testResult.ok ? "连接正常" : "无响应" }}
            </span>
            <span class="test-msg">{{ testResult.message }}</span>
          </div>
          <p class="test-hint">设备已绑定并纳入家庭设备体系，日常开关与调控<b>直接走网络、不再依赖红外</b>；上方明细里可直接调温度 / 频道 / 音量。此按钮仅用于诊断红外网关连接。</p>
        </div>

        <div class="detail-footnote">点空白处或「返回」关闭明细</div>
      </div>
    </div>

    <!-- 添加 / 编辑设备弹窗 -->
    <div v-if="showDeviceDialog" class="modal-overlay" @click.self="closeDeviceDialog">
      <div class="mf-card modal-card device-dialog add-modal">
        <p class="modal-title">添加设备</p>
        <p class="modal-desc">录入要用红外遥控的家电；加入前需确认设备对遥控操作有物理响应。</p>

        <div class="add-form">
          <label class="field">
            <span class="field-label">设备名称</span>
            <input class="field-input" v-model="form.deviceName" maxlength="64" placeholder="如：客厅空调" />
          </label>
          <label class="field">
            <span class="field-label">设备类型</span>
            <select class="field-input" v-model="form.entityType">
              <option value="light">灯</option>
              <option value="switch">插座 / 开关</option>
              <option value="climate">空调</option>
              <option value="media_player">电视 / 音响</option>
              <option value="sensor">传感器</option>
            </select>
          </label>
          <label v-if="form.entityType === 'sensor'" class="field">
            <span class="field-label">传感器类别</span>
            <select class="field-input" v-model="form.deviceClass">
              <option value="temperature">温度</option>
              <option value="humidity">湿度</option>
              <option value="battery">电量</option>
              <option value="illuminance">照度</option>
              <option value="power">功率</option>
            </select>
          </label>
          <label v-if="form.entityType === 'sensor'" class="field">
            <span class="field-label">当前读数（选填）</span>
            <input class="field-input" v-model="form.reading" maxlength="32" placeholder="如：24.5，留空表示未知" />
          </label>
          <label class="field">
            <span class="field-label">品牌（选填）</span>
            <input class="field-input" v-model="form.brand" maxlength="64" placeholder="如：格力" />
          </label>
          <label class="field">
            <span class="field-label">所在区域（选填）</span>
            <input class="field-input" v-model="form.areaName" maxlength="32" placeholder="如：客厅" />
          </label>
        </div>

        <div class="ir-verify">
          <div class="ir-verify-label">红外验证（强制）</div>
          <p class="ir-verify-tip">用遥控器对准设备操作一次，确认设备有闪烁 / 蜂鸣等响应后，才能加入家庭。</p>
          <button class="ghost-btn ir-test-btn" :disabled="irTesting || irVerified" @click="emitIrTest">
            {{ irVerified ? "✓ 已验证" : irTesting ? "等待你确认…" : "开始红外验证" }}
          </button>

          <div v-if="irAwaitingConfirm" class="ir-confirm">
            <p>请观察设备：<b>刚才是否闪烁 / 蜂鸣？</b></p>
            <div class="ir-confirm-actions">
              <button class="ghost-btn" @click="confirmIrResponse(false)">没反应，重试</button>
              <button class="solid-btn" @click="confirmIrResponse(true)">有响应，验证通过</button>
            </div>
          </div>
          <p v-if="irResultText" class="ir-verify-result" :class="irResultClass">{{ irResultText }}</p>
        </div>

        <p class="bind-note">加入后，家庭成员在 App 内下发开关与调控指令，设备状态由平台记录并同步给全家。</p>
        <div class="modal-actions">
          <button class="ghost-btn" @click="closeDeviceDialog">取消</button>
          <button
            class="solid-btn"
            :disabled="adding || !irVerified || !form.deviceName"
            @click="submitDevice"
          >{{ adding ? "添加中…" : "加入家庭" }}</button>
        </div>
      </div>
    </div>

    <!-- 把当前设备状态存成场景 -->
    <div v-if="showSceneDialog" class="modal-overlay" @click.self="showSceneDialog = false">
      <div class="mf-card modal-card">
        <p class="modal-title">保存为场景</p>
        <p class="modal-desc">记下现在灯、插座、空调和电视音响的状态。之后点场景名，会按这个状态再发一遍指令。传感器不包含在内。</p>
        <label class="field">
          <span class="field-label">场景名称</span>
          <input class="field-input" v-model="sceneName" maxlength="32" placeholder="如：观影、睡觉" />
        </label>
        <div class="modal-actions">
          <button class="ghost-btn" @click="showSceneDialog = false">取消</button>
          <button class="solid-btn" :disabled="savingScene || !sceneName.trim()" @click="saveScene">
            {{ savingScene ? "保存中…" : "保存" }}
          </button>
        </div>
      </div>
    </div>
  </div>
</template>

<script>
import { request } from "@app/utils/request";
import {
  getLightBrightness, getSensorValue, supportsColorControl, hasFeature,
  isDeviceOn, getTargetTemp, getCurrentTemp, getHvacModes, getFanModes,
  getHvacMode, getFanMode, getVolumePct, isMuted, getSources,
  getCurrentSource, getMediaTitle, isTv, modeLabel,
  CLIMATE_TARGET_TEMPERATURE, CLIMATE_FAN_MODE,
  MEDIA_PAUSE, MEDIA_VOLUME_SET, MEDIA_VOLUME_MUTE, MEDIA_PREVIOUS_TRACK,
  MEDIA_NEXT_TRACK, MEDIA_SELECT_SOURCE, MEDIA_PLAY,
} from "./iot-logic.mjs";

const BRAND_FALLBACK = {
  light: "智能照明", switch: "智能插座", sensor: "传感器",
  climate: "智能空调", media_player: "智能影音", scene: "场景",
};

export default {
  name: "IotPanel",

  data() {
    return {
      loading: true,
      error: "",
      loadError: "",
      devicesByArea: {},
      pending: {},
      dragPct: {},
      dragging: null,
      pollTimer: null,
      detailDevice: null,
      showDeviceDialog: false,
      adding: false,
      form: { deviceName: "", entityType: "light", brand: "", areaName: "", deviceClass: "temperature", reading: "" },
      scenes: [],
      sceneName: "",
      showSceneDialog: false,
      savingScene: false,
      sceneBusy: null,
      sceneToDelete: null,
      sceneHint: "",
      testResult: null,
      testingDevice: null,
      irTesting: false,
      irAwaitingConfirm: false,
      irVerified: false,
      irResultText: "",
      irResultClass: "",
    };
  },

  computed: {
    areaKeys() {
      return Object.keys(this.devicesByArea);
    },
    hubOffline() {
      const all = this.areaKeys.flatMap(area => this.devicesByArea[area] || []);
      return all.length > 0 && all.every(d => d.isOnline === false);
    },
  },

  methods: {
    getLightBrightness, getSensorValue, supportsColorControl,
    isOn: isDeviceOn, targetTemp: getTargetTemp, currentTemp: getCurrentTemp,
    hvacModes: getHvacModes, fanModes: getFanModes, hvacMode: getHvacMode,
    fanMode: getFanMode, volumePct: getVolumePct, isMuted, sources: getSources,
    currentSource: getCurrentSource, mediaTitle: getMediaTitle, isTv, modeLabel,

    getDeviceIcon(device) {
      if (device.entityType === "sensor") {
        const sensorIcons = {
          temperature: "🌡️", humidity: "💧", battery: "🔋",
          illuminance: "☀️", power: "⚡",
        };
        return sensorIcons[device.attributes?.device_class] || "📊";
      }
      const icons = {
        light: "💡", switch: "🔌", sensor: "📊", scene: "🎬",
        climate: "❄️", media_player: this.isTv(device) ? "📺" : "🔊",
      };
      return icons[device.entityType] || "📱";
    },

    showTemp(device) { return hasFeature(device, CLIMATE_TARGET_TEMPERATURE); },
    showFan(device) { return hasFeature(device, CLIMATE_FAN_MODE); },
    showVolume(device) { return hasFeature(device, MEDIA_VOLUME_SET); },
    showMute(device) { return hasFeature(device, MEDIA_VOLUME_MUTE); },
    showSource(device) { return this.sources(device).length > 0 && hasFeature(device, MEDIA_SELECT_SOURCE); },
    showPlay(device) { return hasFeature(device, MEDIA_PLAY) || hasFeature(device, MEDIA_PAUSE); },
    showTrack(device, which) {
      return hasFeature(device, which === "next" ? MEDIA_NEXT_TRACK : MEDIA_PREVIOUS_TRACK);
    },
    showTransport(device) {
      return this.showPlay(device) || this.showTrack(device, "next") || this.showTrack(device, "previous");
    },

    isSwitchable(device) {
      // 空调、灯、插座、电视音响都提供电源开关；传感器只读
      return ["light", "switch", "climate", "media_player"].includes(device.entityType);
    },

    brandFallback(device) {
      return BRAND_FALLBACK[device.entityType] || "智能设备";
    },

    statusText(device) {
      if (device.isOnline === false) return "离线";
      if (device.entityType === "sensor") {
        if (!device.state || device.state === "unknown") return "未知";
        return this.getSensorValue(device);
      }
      if (device.entityType === "climate") return this.modeLabel(this.hvacMode(device)) + " " + this.targetTemp(device) + "°C";
      if (device.entityType === "media_player") {
        if (device.state === "paused") return "已暂停";
        return device.state === "on" ? "播放中" : "已关闭";
      }
      return device.state === "on" ? "已开启" : "已关闭";
    },

    // -------- 明细 --------
    openDetail(device) {
      this.detailDevice = device;
      this.testResult = null;
    },
    closeDetail() {
      this.detailDevice = null;
    },

    /** 供父页面在切换标签时主动刷新 */
    load() {
      return this.init();
    },

    async init() {
      this.loading = true;
      this.loadError = "";
      try {
        await this.loadDevices();
        await this.loadScenes();
      } catch (e) {
        if (e.status === 401) {
          this.$emit("session-ended");
          return;
        }
        this.loadError = e.message || "设备加载失败";
      } finally {
        this.loading = false;
      }
    },

    async loadDevices() {
      this.loadError = "";
      try {
        const areas = await request("/iot/devices");
        const grouped = {};
        for (const group of areas || []) {
          grouped[group.areaName || "未分组"] = group.devices || [];
        }
        this.devicesByArea = grouped;
        // 明细里也保持最新状态
        if (this.detailDevice) {
          const all = Object.values(this.devicesByArea).flat();
          const fresh = all.find(d => d.entityId === this.detailDevice.entityId);
          this.detailDevice = fresh || null;
        }
      } catch (e) {
        if (e.status === 401) {
          this.$emit("session-ended");
          return;
        }
        this.loadError = e.message || "设备加载失败";
      }
    },

    async loadScenes() {
      try {
        this.scenes = (await request("/iot/scenes")) || [];
      } catch (e) {
        if (e.status === 401) {
          this.$emit("session-ended");
          return;
        }
        this.sceneHint = e.message || "场景加载失败";
      }
    },

    openSceneDialog() {
      this.sceneName = "";
      this.showSceneDialog = true;
    },

    async saveScene() {
      const name = this.sceneName.trim();
      if (!name) return;
      this.savingScene = true;
      this.sceneHint = "";
      try {
        await request("/iot/scenes", { method: "POST", data: { name } });
        this.showSceneDialog = false;
        this.sceneHint = `已保存场景「${name}」`;
        await this.loadScenes();
      } catch (e) {
        this.sceneHint = e.message || "保存场景失败";
      } finally {
        this.savingScene = false;
      }
    },

    async activateScene(scene) {
      this.sceneBusy = scene.sceneId;
      this.sceneHint = "";
      this.sceneToDelete = null;
      try {
        const result = await request(`/iot/scenes/${scene.sceneId}/activate`, { method: "POST" });
        const failed = (result && result.failed) || [];
        const skipped = (result && result.skipped) || 0;
        let hint = failed.length
          ? `「${scene.name}」已执行 ${result.applied} 台，${failed.length} 台失败`
          : `「${scene.name}」已应用到 ${result.applied} 台设备`;
        if (skipped) hint += `，${skipped} 台已不在`;
        this.sceneHint = hint;
        await this.loadDevices();
      } catch (e) {
        this.sceneHint = e.message || "场景执行失败";
      } finally {
        this.sceneBusy = null;
      }
    },

    async confirmDeleteScene() {
      if (!this.sceneToDelete) return;
      const target = this.sceneToDelete;
      try {
        await request(`/iot/scenes/${target.sceneId}`, { method: "DELETE" });
        this.sceneToDelete = null;
        this.sceneHint = `已删除场景「${target.name}」`;
        await this.loadScenes();
      } catch (e) {
        this.sceneHint = e.message || "删除场景失败";
      }
    },

    // -------- 通用命令 --------
    async toggle(device) {
      await this.executeCommand(device, this.isOn(device) ? "turn_off" : "turn_on");
    },

    brightnessPct(device) {
      const dragging = this.dragPct[device.entityId];
      return dragging === undefined ? getLightBrightness(device) : dragging;
    },

    ratioOf(event) {
      const el = event.currentTarget;
      const rect = el.getBoundingClientRect();
      if (!rect.width) return 0;
      const point = event.touches && event.touches[0] ? event.touches[0] : event;
      const ratio = ((point.clientX - rect.left) / rect.width) * 100;
      return Math.min(100, Math.max(0, Math.round(ratio)));
    },

    startDrag(device, event) {
      this.dragging = device.entityId;
      this.dragPct = { ...this.dragPct, [device.entityId]: this.ratioOf(event) };
    },

    moveDrag(device, event) {
      if (this.dragging !== device.entityId) return;
      this.dragPct = { ...this.dragPct, [device.entityId]: this.ratioOf(event) };
    },

    endDrag(device) {
      if (this.dragging !== device.entityId) return;
      const pct = this.dragPct[device.entityId] ?? getLightBrightness(device);
      this.dragging = null;
      this.commitBrightness(device, pct);
    },

    jumpBrightness(device, event) {
      if (this.dragging) return;
      this.commitBrightness(device, this.ratioOf(event));
    },

    commitBrightness(device, pct) {
      const next = { ...this.dragPct };
      delete next[device.entityId];
      this.dragPct = next;
      this.executeCommand(device, "turn_on", { brightness: Math.round((pct / 100) * 255) });
    },

    // -------- 空调 --------
    async adjustTemp(device, delta) {
      const next = Math.min(35, Math.max(16, this.targetTemp(device) + delta));
      await this.executeCommand(device, "set_temperature", { temperature: next });
    },
    async setHvacMode(device, mode) {
      await this.executeCommand(device, "set_hvac_mode", { hvac_mode: mode });
    },
    async setFanMode(device, mode) {
      await this.executeCommand(device, "set_fan_mode", { fan_mode: mode });
    },

    // -------- 电视 / 音响 --------
    async selectSource(device, source) {
      await this.executeCommand(device, "select_source", { source });
    },
    async adjustVolume(device, delta) {
      const next = Math.min(100, Math.max(0, this.volumePct(device) + delta));
      await this.executeCommand(device, "volume_set", { volume_level: Number((next / 100).toFixed(2)) });
    },
    async toggleMute(device) {
      await this.executeCommand(device, "volume_mute", { is_volume_muted: !this.isMuted(device) });
    },
    async mediaCmd(device, command) {
      await this.executeCommand(device, command);
    },

    // -------- 添加设备：表单录入 + 用户确认红外验证 --------
    openAddDialog() {
      this.form = { deviceName: "", entityType: "light", brand: "", areaName: "", deviceClass: "temperature", reading: "" };
      this.irTesting = false;
      this.irAwaitingConfirm = false;
      this.irVerified = false;
      this.irResultText = "";
      this.irResultClass = "";
      this.showDeviceDialog = true;
    },

    closeDeviceDialog() {
      this.showDeviceDialog = false;
    },

    /** 红外验证：由用户确认设备对遥控操作有物理响应后才放行。 */
    emitIrTest() {
      this.irTesting = true;
      this.irResultText = "请用遥控器对准设备操作一次，然后确认设备是否有响应…";
      this.irResultClass = "pending";
      this.irAwaitingConfirm = true;
    },

    confirmIrResponse(responded) {
      this.irAwaitingConfirm = false;
      this.irTesting = false;
      if (responded) {
        this.irVerified = true;
        this.irResultText = "✓ 验证通过，「加入家庭」已激活";
        this.irResultClass = "ok";
      } else {
        this.irVerified = false;
        this.irResultText = "未确认到响应，请重试验证（「加入家庭」保持不可用）";
        this.irResultClass = "fail";
      }
    },

    async submitDevice() {
      if (!this.form.deviceName || !this.irVerified) return;
      this.adding = true;
      try {
        const data = {
          deviceName: this.form.deviceName,
          entityType: this.form.entityType,
          brand: this.form.brand || null,
          areaName: this.form.areaName || null,
        };
        if (this.form.entityType === "sensor") {
          data.deviceClass = this.form.deviceClass || "temperature";
          if (this.form.reading && this.form.reading.trim()) data.state = this.form.reading.trim();
        }
        await request("/iot/devices", { method: "POST", data });
        this.showDeviceDialog = false;
        await this.loadDevices();
      } catch (e) {
        this.error = e.message || "添加设备失败";
      } finally {
        this.adding = false;
      }
    },

    // -------- 设备响应探测 --------
    async testDevice(device) {
      this.testingDevice = device.entityId;
      this.testResult = null;
      try {
        const res = await request(`/iot/devices/${device.entityId}/test`, { method: "POST" });
        this.testResult = res;
      } catch (e) {
        this.testResult = { ok: false, realHardware: true, message: e.message || "探测失败" };
      } finally {
        this.testingDevice = null;
      }
    },

    // -------- 命令下发 --------
    async executeCommand(device, commandType, parameters = null) {
      this.pending = { ...this.pending, [device.entityId]: true };
      this.error = "";
      try {
        await request(`/iot/devices/${device.entityId}/command`, {
          method: "POST", data: { commandType, parameters },
        });
        await this.loadDevices();
      } catch (e) {
        this.error = e.message || "操作失败，请稍后再试";
      } finally {
        const next = { ...this.pending };
        delete next[device.entityId];
        this.pending = next;
      }
    },
  },

  mounted() {
    this.init();
    this.pollTimer = setInterval(() => {
      if (!this.loading) this.loadDevices();
    }, 5000);
  },

  beforeUnmount() {
    if (this.pollTimer) clearInterval(this.pollTimer);
  },
};
</script>

<style scoped>
.iot-panel { padding: 4px 0 24px; }

/* ---------- 连接表单字段 ---------- */
.field { display: block; margin-bottom: 14px; }
.field-label { display: block; margin-bottom: 7px; font-size: 12px; font-weight: 600; color: var(--c-ink-2); }
.field-input {
  width: 100%; height: 46px; padding: 0 16px; box-sizing: border-box;
  font-size: 14px; color: var(--c-ink);
  background: rgba(255, 255, 255, 0.66);
  border: 1px solid var(--c-glass-line); border-radius: 16px; outline: none;
}
.field-input:focus { border-color: rgba(79, 125, 198, 0.42); box-shadow: 0 0 0 3px rgba(134, 187, 255, 0.22); }
.field-hint { display: block; margin-top: 6px; font-size: 11px; color: var(--c-muted); }
.modal-actions button {
  border: none; border-radius: 30px; font-size: 14px; font-weight: 600; height: 46px; letter-spacing: 0.02em;
}
.ghost-btn { color: var(--c-ink-2); background: rgba(255, 255, 255, 0.62); border: 1px solid var(--c-line); }
.solid-btn { color: #f4f7ff; background: #4f7dc6; box-shadow: 0 8px 20px rgba(134, 187, 255, 0.45); }

/* ---------- 面板栏 ---------- */
.panel-bar { display: flex; align-items: center; justify-content: space-between; margin-bottom: 12px; gap: 10px; }
.panel-bar-actions { display: flex; gap: 8px; }
.mf-chip {
  display: inline-block; padding: 5px 12px; border-radius: 20px;
  font-size: 11px; font-weight: 600; color: #4f7dc6; background: rgba(134, 187, 255, 0.18);
}
.mini-btn {
  padding: 7px 13px; border-radius: 18px; font-size: 12px; font-weight: 600;
  color: var(--c-ink-2); background: rgba(255, 255, 255, 0.62); border: 1px solid var(--c-line);
}
.solid-mini { color: #fff; background: #4f7dc6; border-color: #4f7dc6; }
.scene-bar { margin-bottom: 14px; }
.scene-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 8px; }
.scene-chip { display: inline-flex; align-items: center; }
.scene-x {
  width: 22px; height: 22px; margin-left: 2px; border: none; border-radius: 50%;
  background: transparent; color: var(--c-muted); font-size: 14px; line-height: 1;
}
.scene-empty, .scene-hint { margin: 0; font-size: 12px; line-height: 1.6; color: var(--c-muted); }
.scene-hint { margin-top: 8px; color: var(--c-ink-2); }
.scene-confirm {
  display: flex; align-items: center; gap: 8px; flex-wrap: wrap;
  margin: 8px 0 0; font-size: 12px; color: var(--c-ink-2);
}
.offline-banner {
  padding: 10px 14px; margin-bottom: 12px; border-radius: 12px;
  font-size: 12px; color: #a8631a; background: rgba(255, 190, 100, 0.18);
}
.error-line { margin: 8px 0; font-size: 12px; color: #c0392b; }

/* ---------- 区域 / 设备卡片 ---------- */
.area-block { margin-bottom: 20px; }
.mf-section { display: flex; align-items: baseline; gap: 8px; margin: 4px 0 10px; }
.mf-section__title { font-size: 14px; font-weight: 650; color: var(--c-ink); }
.area-count { font-size: 11px; color: var(--c-muted); }
.devices-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(150px, 1fr)); gap: 12px; }
.device-card {
  padding: 16px 12px; text-align: center; cursor: pointer; position: relative;
  transition: transform 0.15s, opacity 0.2s;
}
.device-card:active { transform: scale(0.97); }
.device-card.offline { opacity: 0.55; }
.device-card.active { box-shadow: 0 6px 22px rgba(134, 187, 255, 0.25); }
.card-icon-wrap {
  display: grid; place-items: center; width: 52px; height: 52px; margin: 0 auto 10px;
  border-radius: 26px; background: rgba(255, 255, 255, 0.72); box-shadow: var(--sh-1);
}
.card-icon { font-size: 26px; }
.card-name {
  font-size: 13px; font-weight: 600; color: var(--c-ink);
  overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}
.card-brand { font-size: 11px; color: var(--c-muted); margin-top: 3px; }
.card-status { display: flex; align-items: center; justify-content: center; gap: 5px; margin-top: 9px; font-size: 11px; color: var(--c-ink-2); }
.status-dot { width: 7px; height: 7px; border-radius: 50%; display: inline-block; }
.status-dot.on { background: #37b26b; }
.status-dot.off { background: #b8bfc9; }
.card-manual {
  position: absolute; top: 8px; right: 8px; padding: 2px 7px; border-radius: 10px;
  font-size: 9px; color: #4f7dc6; background: rgba(134, 187, 255, 0.2);
}

/* ---------- 设备卡片徽标 ---------- */
.mf-empty { text-align: center; padding: 30px 10px; font-size: 13px; color: var(--c-muted); }
.mf-empty__mark { display: block; font-size: 36px; margin-bottom: 8px; }

/* ---------- 设备明细 ---------- */
.detail-overlay {
  position: fixed; inset: 0; z-index: 90;
  display: flex; align-items: flex-end; justify-content: center;
  background: rgba(20, 30, 50, 0.4);
}
.detail-sheet {
  width: 100%; max-width: 480px; max-height: 88vh; overflow-y: auto;
  padding: 16px 20px 24px;
  background: var(--c-glass, #f7f9fc);
  border-radius: 22px 22px 0 0;
  box-shadow: 0 -8px 32px rgba(0, 0, 0, 0.14);
}
.detail-head { display: flex; align-items: center; gap: 10px; margin-bottom: 16px; }
.back-btn {
  padding: 6px 12px; border-radius: 16px; font-size: 13px;
  color: var(--c-ink-2); background: rgba(255, 255, 255, 0.7); border: 1px solid var(--c-line);
}
.detail-title { font-size: 15px; font-weight: 650; color: var(--c-ink); }
.detail-entity { margin-left: auto; font-size: 10px; color: var(--c-muted); max-width: 45%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.detail-hero { display: flex; align-items: center; gap: 14px; padding: 14px; border-radius: 18px; background: rgba(255, 255, 255, 0.66); }
.detail-icon { font-size: 40px; }
.detail-hero-meta { flex: 1; min-width: 0; }
.detail-name { font-size: 17px; font-weight: 650; color: var(--c-ink); }
.detail-brand { font-size: 11px; color: var(--c-muted); margin-top: 3px; }
.detail-state { display: flex; align-items: center; gap: 5px; font-size: 12px; color: var(--c-ink-2); margin-top: 6px; }
.detail-pending { margin-top: 8px; font-size: 11px; color: #4f7dc6; }
.detail-section { margin-top: 18px; padding: 14px; border-radius: 18px; background: rgba(255, 255, 255, 0.55); }
.section-label { font-size: 12px; font-weight: 600; color: var(--c-ink-2); margin-bottom: 10px; }
.label-inline { float: right; color: #4f7dc6; }
.chip-block { margin-top: 16px; }
.chip-block:first-child { margin-top: 0; }

/* ---------- 电源开关：按钮控件，不使用滑块 ---------- */
.power-btn { flex: none; margin-left: auto; padding: 8px 14px; border-radius: 14px; border: 1px solid var(--c-primary); background: transparent; color: var(--c-primary); font-size: 12px; font-weight: 700; white-space: nowrap; }
.power-btn.on { background: var(--c-primary); color: #fff; }
.power-btn:active { transform: scale(0.96); }
.power-btn:disabled { opacity: 0.5; cursor: not-allowed; }

/* ---------- 添加设备表单 ---------- */
.modal-card.add-modal { max-width: 382px; max-height: 88vh; overflow-y: auto; }
.add-form { margin-bottom: 4px; }
.bind-note { margin: 2px 0 12px; font-size: 11px; line-height: 1.7; color: var(--c-muted); padding: 9px 11px; border-radius: 12px; background: rgba(134, 187, 255, 0.12); }
/* 强制红外验证：判定权在用户 */
.ir-verify { margin: 6px 0 12px; padding: 12px; border-radius: 16px; border: 1px solid var(--c-glass-line); background: rgba(255, 255, 255, 0.42); }
.ir-verify-label { font-size: 12px; font-weight: 700; color: var(--c-ink); margin-bottom: 6px; }
.ir-verify-tip { font-size: 11px; line-height: 1.6; color: var(--c-muted); margin: 0 0 10px; }
.ir-verify-tip b { color: var(--c-primary); }
.ir-test-btn { width: 100%; height: 42px; border-radius: 22px; font-size: 13px; margin-bottom: 10px; }
.ir-test-btn:disabled { opacity: 0.5; cursor: not-allowed; }
.ir-confirm { margin: 0 0 10px; padding: 10px 11px; border-radius: 14px; background: rgba(134, 187, 255, 0.14); border: 1px solid var(--c-glass-line); }
.ir-confirm p { margin: 0 0 10px; font-size: 11px; line-height: 1.7; color: var(--c-ink-2); }
.ir-confirm p b { color: var(--c-primary); }
.ir-confirm-actions { display: flex; gap: 8px; }
.ir-confirm-actions button { flex: 1; height: 36px; border-radius: 18px; font-size: 12px; font-weight: 600; }
.ir-verify-result { font-size: 12px; line-height: 1.6; margin: 0 0 10px; }
.ir-verify-result.ok { color: #2f8f5b; font-weight: 600; }
.ir-verify-result.fail { color: #d05a4e; font-weight: 600; }
.ir-verify-result.pending { color: var(--c-muted); }
.disc-row input:disabled { opacity: 0.35; cursor: not-allowed; }

/* ---------- 灯亮度 ---------- */
.brightness-row { display: flex; align-items: center; gap: 10px; }
.track { flex: 1; height: 8px; border-radius: 4px; background: rgba(120, 130, 150, 0.2); position: relative; }
.track-fill { position: absolute; left: 0; top: 0; height: 100%; border-radius: 4px; background: linear-gradient(90deg, #86bbff, #4f7dc6); }
.track-knob { position: absolute; top: 50%; width: 16px; height: 16px; border-radius: 50%; background: #fff; box-shadow: 0 1px 5px rgba(0, 0, 0, 0.22); transform: translate(-50%, -50%); }
.range-num { width: 38px; text-align: right; font-size: 12px; color: var(--c-ink-2); }
.sensor-value { font-size: 22px; font-weight: 600; color: var(--c-ink); }

/* ---------- 空调 ---------- */
.temp-readout { display: flex; align-items: baseline; gap: 12px; }
.temp-now { font-size: 36px; font-weight: 650; color: var(--c-ink); line-height: 1; }
.temp-now small { font-size: 16px; margin-left: 2px; }
.temp-current { font-size: 12px; color: var(--c-muted); }
.temp-adjust { display: flex; align-items: center; gap: 14px; margin: 14px 0; }
.temp-adjust button {
  width: 40px; height: 40px; border-radius: 50%; border: 1px solid var(--c-line);
  background: rgba(255, 255, 255, 0.8); color: var(--c-ink); font-size: 20px; line-height: 1;
}
.temp-adjust span { font-size: 12px; color: var(--c-muted); }
.chip-row { display: flex; gap: 8px; flex-wrap: wrap; }
.chip {
  padding: 7px 13px; border-radius: 16px; font-size: 12px;
  border: 1px solid var(--c-line); background: rgba(255, 255, 255, 0.7); color: var(--c-ink-2);
}
.chip.selected { background: #4f7dc6; border-color: #4f7dc6; color: #fff; }

/* ---------- 电视 / 音响 ---------- */
.volume-row { display: flex; align-items: center; gap: 10px; }
.round-btn {
  width: 34px; height: 34px; border-radius: 50%; border: 1px solid var(--c-line);
  background: rgba(255, 255, 255, 0.75); font-size: 14px; color: var(--c-ink);
}
.volume-num { min-width: 40px; text-align: center; font-size: 13px; color: var(--c-ink-2); }
.play-row { display: flex; align-items: center; justify-content: center; gap: 22px; }
.play-row button {
  width: 40px; height: 40px; border-radius: 50%; border: 1px solid var(--c-line);
  background: rgba(255, 255, 255, 0.75); color: var(--c-ink); font-size: 15px;
}
.play-row .play-main { width: 50px; height: 50px; background: #4f7dc6; border-color: #4f7dc6; color: #fff; font-size: 18px; }
.detail-manual-actions { display: flex; gap: 10px; margin-top: 18px; }
.detail-manual-actions button { flex: 1; border-radius: 26px; font-size: 13px; font-weight: 600; height: 44px; }
.danger-btn { color: #fff; background: #c0392b; }
.detail-footnote { text-align: center; font-size: 11px; color: var(--c-muted); margin-top: 18px; }

/* ---------- 设备响应探测 ---------- */
.test-section { margin-top: 16px; }
.test-btn { width: 100%; height: 42px; border-radius: 26px; font-size: 13px; font-weight: 600; }
.test-result {
  display: flex; align-items: flex-start; gap: 8px; margin-top: 12px; padding: 10px 12px;
  border-radius: 14px; background: rgba(134, 187, 255, 0.14);
}
.test-result.fail { background: rgba(220, 100, 90, 0.12); }
.test-badge { flex: none; padding: 2px 8px; border-radius: 10px; font-size: 10px; font-weight: 600; }
.test-badge.real { color: #2f8f5b; background: rgba(55, 178, 107, 0.16); }
.test-badge.sim { color: #4f7dc6; background: rgba(134, 187, 255, 0.22); }
.test-msg { font-size: 12px; line-height: 1.6; color: var(--c-ink-2); }
.test-hint { margin-top: 10px; font-size: 11px; line-height: 1.6; color: var(--c-muted); }

/* ---------- 弹窗 ---------- */
.modal-overlay {
  position: fixed; inset: 0; z-index: 100;
  display: grid; place-items: center; padding: 20px;
  background: rgba(20, 30, 50, 0.36);
}
.modal-card { width: 100%; max-width: 360px; padding: 22px 20px; }
.modal-title { margin: 0 0 6px; font-size: 17px; font-weight: 650; color: var(--c-ink); }
.modal-desc { margin: 0 0 16px; font-size: 12px; line-height: 1.6; color: var(--c-muted); }
.modal-actions { display: flex; gap: 10px; margin-top: 18px; }
.modal-actions button { flex: 1; }
.device-dialog select.field-input { appearance: auto; }
</style>
