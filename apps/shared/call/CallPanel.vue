<script setup>
import { computed, onBeforeUnmount, reactive, ref, watch } from "vue";
// 共享组件：鉴权请求由各宿主应用通过 @app 别名提供（apps/*/src/utils/request.js）。
import { request, uploadBlob } from "@app/utils/request";
import { CallClient } from "./call-client.js";
import { CallRecorder, extensionFor } from "./call-recorder.mjs";
import { MeshRtc } from "./webrtc-mesh.js";
import { LiveKitMedia } from "./livekit-media.js";
import CallVideo from "./CallVideo.vue";
import CallAudio from "./CallAudio.vue";

const props = defineProps({
  active: { type: Boolean, default: false },
  members: { type: Array, default: () => [] },
  maxParticipants: { type: Number, default: 8 }
});

const visible = ref(false);
const stage = ref("dial");
const kind = ref("VIDEO");
const call = ref(null);
const picked = ref([]);
const busy = ref(false);
const errorText = ref("");
const rosterError = ref("");
const endedText = ref("");
const self = ref(null);
const roster = ref([]);
const seconds = ref(0);
const micOn = ref(true);
const camOn = ref(true);
const facing = ref("user");
const localStream = ref(null);
// 录音状态以服务端广播为准：本机只是执行者，不能让「谁在录」变成各端各说各话
const recording = ref(false);
const recordOwner = ref(null);
const recordBusy = ref(false);
// 媒体链路状态：ok / reconnecting / lost，供 UI 提示与 E2E 断言（data-media-status）
const mediaStatus = ref("ok");

const streams = reactive({});
const peerStates = reactive({});
const micState = reactive({});
const camState = reactive({});

let client = null;
let mesh = null;
let livekit = null;
let liveJoined = false;
let recorder = null;
let preparing = null;
let ticker = null;
let resetTimer = null;

// 媒体栈开关由服务端下发；默认 false，未拉到配置时一律走原 mesh，绝不擅自切 SFU。
const sfuEnabled = ref(false);
const sfuUrl = ref("");
const livekitMax = ref(0);
const maxPeople = computed(() =>
  sfuEnabled.value && livekitMax.value > 0 ? livekitMax.value : props.maxParticipants
);
const mediaReady = () => (sfuEnabled.value ? !!livekit : !!mesh);

const selfId = computed(() => String(self.value?.userId ?? ""));
const liveParticipants = computed(() => (call.value?.participants || []).filter(item => item.state === "JOINED"));

function nameOf(id) {
  if (String(id) === selfId.value) return "我";
  const found = roster.value.find(item => String(item.id) === String(id));
  return found?.displayName || "家人";
}

const tiles = computed(() =>
  liveParticipants.value.map(item => {
    const id = String(item.userId);
    const isSelf = id === selfId.value;
    return {
      userId: id,
      name: nameOf(id),
      initial: nameOf(id).slice(0, 1),
      isSelf,
      stream: isSelf ? localStream.value : streams[id],
      mic: micState[id] ?? item.micOn,
      cam: camState[id] ?? item.camOn,
      state: peerStates[id] || ""
    };
  })
);

const timerText = computed(() => {
  const total = Math.max(0, seconds.value);
  const mm = String(Math.floor(total / 60)).padStart(2, "0");
  const ss = String(total % 60).padStart(2, "0");
  return mm + ":" + ss;
});
const incomingName = computed(() => nameOf(call.value?.callerId));
const stageTitle = computed(() => {
  if (stage.value === "outgoing") return "正在呼叫…";
  if (stage.value === "active") return timerText.value;
  if (stage.value === "ended") return endedText.value;
  return "";
});

watch(
  () => props.active,
  value => {
    if (value) boot();
    else shutdown();
  },
  { immediate: true }
);

async function boot() {
  if (!props.active || client) return;
  loadRoster();
  await loadMediaConfig();
  // await 期间面板可能已被关闭/切换：此时不能再建连接，否则泄漏一条 /ws/call 长连接
  if (!props.active || client) return;
  client = new CallClient({ onEvent: handleEvent });
  try {
    await client.connect();
  } catch {
    // 连接失败由客户端自动退避重连
  }
}

function shutdown() {
  resetMedia();
  client?.close();
  client = null;
  visible.value = false;
  call.value = null;
  stage.value = "dial";
}

/** 媒体栈由服务端决定；读取失败一律退回 mesh，不能因为配置接口抖动就中断通话。 */
async function loadMediaConfig() {
  try {
    const config = await request("/media/config");
    // 小程序端没有浏览器 WebRTC，livekit-client 依赖 window/MediaStream，不能加载；
    // 这里强制保持 mesh，避免服务端全局开关打开后小程序白屏。
    const webrtcAvailable =
      typeof window !== "undefined" &&
      typeof navigator !== "undefined" &&
      !!navigator.mediaDevices?.getUserMedia;
    sfuEnabled.value = !!config?.sfuEnabled && webrtcAvailable;
    sfuUrl.value = config?.publicUrl || "";
    livekitMax.value = Number(config?.maxParticipants) || 0;
  } catch (error) {
    sfuEnabled.value = false;
    sfuUrl.value = "";
    livekitMax.value = 0;
    warn("读取媒体配置失败，退回 mesh", error);
  }
}

async function loadRoster(force = false) {
  if (!force && roster.value.length) return;
  rosterError.value = "";
  try {
    const me = await request("/auth/session");
    self.value = me;
    if (props.members?.length) {
      roster.value = props.members.filter(item => String(item.id) !== String(me.userId));
      return;
    }
    const list = await request("/users/members");
    roster.value = (list || []).filter(item => String(item.id) !== String(me.userId));
    if (!roster.value.length) rosterError.value = "家庭里还没有其他成员";
  } catch (error) {
    // 拨号面板必须说明为什么选不到人，否则只显示「正在加载」会让人以为卡死
    rosterError.value = "成员加载失败：" + (error?.message || "网络异常");
  }
}

function openDial() {
  if (!props.active) return;
  if (!roster.value.length) loadRoster(true);
  errorText.value = "";
  picked.value = [];
  stage.value = "dial";
  visible.value = true;
  boot();
}

function closeDial() {
  if (stage.value === "dial") visible.value = false;
}

/** 从聊天面板直接呼叫某位家人：预选成员并停留在语音/视频选择这一步。 */
function openDialWith(id) {
  openDial();
  if (id != null) picked.value = [String(id)];
}

function togglePick(id) {
  const key = String(id);
  picked.value = picked.value.includes(key)
    ? picked.value.filter(item => item !== key)
    : [...picked.value, key];
}

function pickAll() {
  picked.value = roster.value.slice(0, Math.max(1, maxPeople.value - 1)).map(item => String(item.id));
}

async function handleEvent(message) {
  switch (message.type) {
    case "call.invited":
      return onInvited(message);
    case "call.accepted":
      return onAccepted(message);
    case "call.rejected":
      uni.showToast({ title: nameOf(message.user) + "拒绝了通话", icon: "none" });
      if (message.call) applySnapshot(message.call);
      if (call.value?.mode === "DIRECT") endLocal("对方已拒绝");
      return;
    case "call.left":
      if (message.call) applySnapshot(message.call);
      dropPeer(message.user);
      return;
    case "call.ended":
      if (message.call) applySnapshot(message.call);
      endLocal(reasonText(message.reason));
      return;
    case "call.state":
      micState[String(message.user)] = message.mic;
      camState[String(message.user)] = message.cam;
      return;
    case "call.record":
      if (message.call) applySnapshot(message.call);
      recording.value = !!message.recording;
      recordOwner.value = message.recording ? message.by : null;
      // 别人开的录音必须当面告知，静默录音是这条功能最不能踩的线
      if (message.recording && String(message.by) !== selfId.value) {
        uni.showToast({ title: nameOf(message.by) + " 开启了通话录音", icon: "none", duration: 2600 });
      }
      return;
    // SFU 模式下媒体协商由 LiveKit SDK 完成，这三类 mesh 信令一律忽略；
    // 保留分支是为了关掉开关后能立刻退回 mesh，不需要重新发版。
    case "webrtc.offer":
      if (sfuEnabled.value) return;
      mesh?.handleOffer(message.from, message.sdp).catch(error => warn("处理 offer 失败", error));
      return;
    case "webrtc.answer":
      if (sfuEnabled.value) return;
      mesh?.handleAnswer(message.from, message.sdp).catch(error => warn("处理 answer 失败", error));
      return;
    case "webrtc.ice":
      if (sfuEnabled.value) return;
      mesh?.handleIce(message.from, message.candidate).catch(error => warn("处理 ICE 失败", error));
      return;
    case "error":
      errorText.value = message.message || "通话异常";
      // 服务端说「已经有人在录」时，本地刚开的录音必须停掉，
      // 否则会录下一份永远不会被提交的音频，用户还以为自己录上了
      if (recording.value && /已经在录音/.test(errorText.value)) {
        stopRecording();
        uni.showToast({ title: "已有成员在录音，无需重复录制", icon: "none" });
      }
      return;
    default:
      return;
  }
}

/** 通话链路的问题不该静默：只打日志，不打断通话。 */
function warn(message, error) {
  console.warn("[call] " + message + "：" + (error?.message || error));
}

function reasonText(reason) {
  if (reason === "NO_ANSWER") return "无人接听";
  if (reason === "REJECTED") return "对方已拒绝";
  if (reason === "HANGUP") return "通话已结束";
  if (reason === "LEFT") return "通话已结束";
  return "通话已结束";
}

async function onInvited(message) {
  if (stage.value === "active" || stage.value === "outgoing" || stage.value === "incoming") {
    // 正在通话中：自动拒接，避免双呼叫互相打断
    request(`/media/calls/${message.call.id}/reject`, { method: "POST" }).catch(() => {});
    return;
  }
  errorText.value = "";
  call.value = message.call;
  kind.value = message.call.kind;
  applySnapshot(message.call);
  stage.value = "incoming";
  visible.value = true;
}

async function onAccepted(message) {
  if (message.call) applySnapshot(message.call);
  if (stage.value === "outgoing") {
    stage.value = "active";
    startTimer();
  }
  try {
    if (String(message.user) === selfId.value) {
      // 我是接听方：mesh 下由我向房间内已有成员发起 offer；SFU 下则是拿 token 入房
      await startMedia(true);
    } else if (!mediaReady()) {
      await startMedia(false);
    }
  } catch (error) {
    // 信令层状态是对的，但媒体没接上必须让用户知道，不能假装通话正常
    errorText.value = mediaError(error);
    warn("加入媒体房间失败", error);
    uni.showToast({ title: "媒体连接失败，请检查网络后重拨", icon: "none", duration: 2600 });
  }
}

function applySnapshot(snapshot) {
  call.value = snapshot;
  recording.value = !!snapshot.recording;
  recordOwner.value = snapshot.recording ? snapshot.recordedBy : null;
  (snapshot.participants || []).forEach(item => {
    const id = String(item.userId);
    micState[id] = item.micOn;
    camState[id] = item.camOn;
  });
}

/**
 * 本地采集与 MeshRtc 构建必须幂等。
 *
 * <p>接听时会同时触发「HTTP 应答返回」与「call.accepted 信令回执」两条路径，
 * 两者都会调用 startMedia；如果并发进入，会各自 new 一个 MeshRtc 并互相覆盖，
 * 后一个还没采集完就被拿去做 offer，导致 SDP 没有 m-line（max-bundle 报错、对方永远收不到画面）。
 */
/** 远端流统一入口：两种媒体栈都走这里，录音器无需知道自己接的是 mesh 还是 SFU。 */
function handleRemoteStream(id, stream) {
  const key = String(id);
  if (!stream) {
    // 只赋 null 会留下 Web Audio source，重订阅时 addStream 幂等跳过 → 永久漏话
    delete streams[key];
    recorder?.removeStream(key);
    return;
  }
  // 同一成员的多条轨会分次到达（video 后到、audio 后到）：先摘旧源再接新流，
  // 保证录音器始终持有「含最新全部轨」的那条流，不会卡在纯视频的零音轨源上。
  if (streams[key]) recorder?.removeStream(key);
  streams[key] = stream;
  // 录音中后加入的成员也要进混音，否则他那段话在纪要里会凭空消失
  recorder?.addStream(key, stream);
}

function handlePeerState(id, state) {
  peerStates[id] = state;
}

async function prepareMedia() {
  if (mediaReady()) return;
  if (preparing) return preparing;
  preparing = (async () => {
    if (sfuEnabled.value) {
      const candidate = new LiveKitMedia({
        kind: kind.value,
        selfId: selfId.value,
        onStream: handleRemoteStream,
        onPeerState: handlePeerState,
        onDisconnected: () => {
          mediaStatus.value = "lost";
          warn("LiveKit 连接已断开");
        },
        onReconnecting: () => {
          mediaStatus.value = "reconnecting";
        },
        onReconnected: () => {
          mediaStatus.value = "ok";
        }
      });
      try {
        localStream.value = await candidate.openLocal();
        livekit = candidate;
      } catch (error) {
        candidate.close();
        throw error;
      }
      return;
    }
    const iceServers = await request("/media/ice-servers");
    const candidate = new MeshRtc({
      iceServers,
      kind: kind.value,
      selfId: selfId.value,
      send: payload => client?.send({ ...payload, callId: call.value?.id }),
      onStream: handleRemoteStream,
      onPeerState: handlePeerState
    });
    try {
      await candidate.openLocal();
      mesh = candidate;
      localStream.value = candidate.local;
    } catch (error) {
      candidate.close();
      throw error;
    }
  })();
  try {
    await preparing;
  } finally {
    preparing = null;
  }
}

async function startMedia(initiator) {
  await prepareMedia();
  if (sfuEnabled.value) {
    // SFU 下不区分谁发起：每个参与者拿自己的凭证进同一个房间，SDK 自动订阅其他人
    await joinLiveKit();
    return;
  }
  if (!initiator || !mesh) return;
  const others = liveParticipants.value.filter(item => String(item.userId) !== selfId.value);
  for (const person of others) {
    try {
      await mesh.offerTo(person.userId);
    } catch (error) {
      // 单个对端失败不影响其他人，但必须留痕，否则表现为「能接通却没有画面」
      warn("发起 SDP 协商失败", error);
    }
  }
}

/** 用当前会话兑换入房凭证；服务端会校验参与者身份，身份不取客户端参数。 */
async function joinLiveKit() {
  if (!livekit || !call.value?.id || liveJoined) return;
  const vo = await request(`/media/calls/${call.value.id}/livekit-token`, { method: "POST" });
  await livekit.join({ url: vo.url || sfuUrl.value, token: vo.token });
  liveJoined = true;
}

async function dial(kindWanted) {
  if (busy.value || !picked.value.length) return;
  busy.value = true;
  errorText.value = "";
  kind.value = kindWanted;
  try {
    const ids = picked.value.map(Number);
    await prepareMedia();
    const created = await request("/media/calls", {
      method: "POST",
      header: { "Content-Type": "application/json" },
      data: {
        mode: ids.length > 1 ? "GROUP" : "DIRECT",
        kind: kindWanted,
        calleeId: ids[0],
        participantIds: ids
      }
    });
    call.value = created;
    visible.value = true;
    stage.value = "outgoing";
    seconds.value = 0;
  } catch (error) {
    errorText.value = mediaError(error);
    resetMedia();
  } finally {
    busy.value = false;
  }
}

function mediaError(error) {
  const text = String(error?.message || "");
  if (/Permission|NotAllowed|denied/i.test(text)) return "未获得麦克风/摄像头权限，请在浏览器或系统设置中允许后重试";
  return text || "通话发起失败";
}

async function accept() {
  if (busy.value || !call.value) return;
  busy.value = true;
  try {
    const answered = await request(`/media/calls/${call.value.id}/answer`, { method: "POST" });
    applySnapshot(answered);
    stage.value = "active";
    seconds.value = 0;
    startTimer();
    await startMedia(true);
  } catch (error) {
    errorText.value = mediaError(error);
    await hangup();
  } finally {
    busy.value = false;
  }
}

async function reject() {
  const current = call.value;
  if (!current) return reset();
  try {
    await request(`/media/calls/${current.id}/reject`, { method: "POST" });
  } catch {
    // 已结束
  }
  reset();
}

async function hangup() {
  const current = call.value;
  // 先停录音再发挂断：反过来的话服务端可能先结束会话，最后一段音频就成了孤儿
  const segments = await stopRecording();
  if (current) {
    const isCaller = String(current.callerId) === selfId.value;
    const action = stage.value === "incoming" ? "reject" : isCaller ? "end" : "leave";
    try {
      await request(`/media/calls/${current.id}/${action}`, { method: "POST" });
    } catch {
      // 网络异常时以本地清理为准，服务端有超时回收
    }
  }
  reset();
  await submitMinutes(current?.id, segments);
}

function endLocal(text) {
  endedText.value = text || "通话已结束";
  stage.value = "ended";
  stopTimer();
  const current = call.value;
  // 录音器要先 flush 再拆流，否则最后一段会缺尾巴
  stopRecording()
    .then(segments => {
      resetMedia();
      clearTimeout(resetTimer);
      resetTimer = setTimeout(reset, 1500);
      return submitMinutes(current?.id, segments);
    })
    .catch(() => {});
}

function reset() {
  stopTimer();
  clearTimeout(resetTimer);
  resetMedia();
  call.value = null;
  stage.value = "dial";
  visible.value = false;
  seconds.value = 0;
  picked.value = [];
}

function resetMedia() {
  // 兜底：页面卸载、网络中断这类路径也要把录音停掉，不能让麦克风一直录
  if (recorder) {
    recorder.stop().catch(() => {});
    recorder = null;
  }
  recording.value = false;
  recordOwner.value = null;
  recordBusy.value = false;
  mesh?.close();
  mesh = null;
  livekit?.close();
  livekit = null;
  liveJoined = false;
  mediaStatus.value = "ok";
  localStream.value = null;
  Object.keys(streams).forEach(key => delete streams[key]);
  Object.keys(peerStates).forEach(key => delete peerStates[key]);
  micOn.value = true;
  camOn.value = true;
  facing.value = "user";
}

function dropPeer(userId) {
  mesh?.dropPeer(userId);
  recorder?.removeStream(String(userId));
  delete streams[String(userId)];
  delete peerStates[String(userId)];
}

function startTimer() {
  stopTimer();
  ticker = setInterval(() => (seconds.value += 1), 1000);
}

function stopTimer() {
  if (ticker) clearInterval(ticker);
  ticker = null;
}

async function toggleMic() {
  const media = sfuEnabled.value ? livekit : mesh;
  if (!media) return;
  micOn.value = !micOn.value;
  media.setMic(micOn.value);
  if (call.value) {
    request(`/media/calls/${call.value.id}/state`, {
      method: "POST",
      header: { "Content-Type": "application/json" },
      data: { mic: micOn.value, cam: camOn.value }
    }).catch(() => {});
  }
}

async function toggleCam() {
  const media = sfuEnabled.value ? livekit : mesh;
  if (!media) return;
  camOn.value = !camOn.value;
  media.setCam(camOn.value);
  if (call.value) {
    request(`/media/calls/${call.value.id}/state`, {
      method: "POST",
      header: { "Content-Type": "application/json" },
      data: { mic: micOn.value, cam: camOn.value }
    }).catch(() => {});
  }
}

async function flipCamera() {
  const media = sfuEnabled.value ? livekit : mesh;
  if (kind.value !== "VIDEO" || !media || typeof navigator === "undefined") return;
  facing.value = facing.value === "user" ? "environment" : "user";
  try {
    const fresh = await navigator.mediaDevices.getUserMedia({
      video: { facingMode: facing.value },
      audio: false
    });
    const track = fresh.getVideoTracks()[0];
    const updated = await media.replaceVideoTrack(track);
    localStream.value = updated;
  } catch {
    facing.value = facing.value === "user" ? "environment" : "user";
    uni.showToast({ title: "当前设备无法切换摄像头", icon: "none" });
  }
}

function askConfirm(title, content) {
  return new Promise(resolve => {
    uni.showModal({
      title,
      content,
      confirmText: "开启",
      cancelText: "取消",
      success: res => resolve(!!res.confirm),
      fail: () => resolve(false)
    });
  });
}

/**
 * 录音开关。录音在本地完成，但状态必须经服务端广播——
 * 「谁在录」不能各端各说各话，否则就成了偷偷录音。
 */
async function toggleRecord() {
  if (recordBusy.value || !call.value) return;
  if (recording.value) {
    if (String(recordOwner.value) !== selfId.value) {
      uni.showToast({ title: "只有开启录音的人可以停止", icon: "none" });
      return;
    }
    const segments = await stopRecording();
    client?.send({ type: "call.record", on: false, callId: call.value.id });
    uni.showToast({
      title: segments.length ? "录音已停止，挂断后生成纪要" : "录音已停止",
      icon: "none"
    });
    return;
  }
  const ok = await askConfirm(
    "开启通话纪要",
    "开启后所有参与者都会看到「录音中」。挂断后录音会转成文字并由 AI 生成纪要，仅家庭成员可见。"
  );
  if (!ok) return;
  recordBusy.value = true;
  try {
    await prepareMedia();
    recorder = new CallRecorder({ segmentMs: 180000 });
    await recorder.start(localStream.value);
    // 已在房间里的远端流要立刻接入，晚一步就会漏掉开头的话
    Object.keys(streams).forEach(id => recorder.addStream(id, streams[id]));
    recording.value = true;
    recordOwner.value = selfId.value;
    client?.send({ type: "call.record", on: true, callId: call.value.id });
    uni.showToast({ title: "已开始录音", icon: "none" });
  } catch (error) {
    await stopRecording();
    uni.showToast({ title: error?.message || "无法开启录音", icon: "none" });
  } finally {
    recordBusy.value = false;
  }
}

/** 停止录音并取回分段；重复调用安全。 */
async function stopRecording() {
  recording.value = false;
  recordOwner.value = null;
  const active = recorder;
  recorder = null;
  if (!active) return [];
  try {
    return await active.stop();
  } catch {
    return [];
  }
}

/**
 * 分段上传 + 登记。音频先落到私有文件服务，转写与纪要由媒体服务在后台跑，
 * 因此这里成功只代表「已提交」，正文要等几秒到几分钟。
 */
async function submitMinutes(callId, segments) {
  if (!callId || !segments?.length) return;
  try {
    const uploaded = [];
    for (let index = 0; index < segments.length; index++) {
      const segment = segments[index];
      const type = segment.blob?.type || "audio/webm";
      const file = await uploadBlob(
        "/files",
        segment.blob,
        `call-${callId}-${index + 1}.${extensionFor(type)}`,
        { visibility: "FAMILY" }
      );
      if (!file?.id) throw new Error("文件服务未返回文件标识");
      uploaded.push({ fileId: file.id, durationMs: Math.max(0, Math.round(segment.durationMs || 0)) });
    }
    const total = uploaded.reduce((sum, item) => sum + (item.durationMs || 0), 0);
    await request(`/media/calls/${callId}/recording`, {
      method: "POST",
      header: { "Content-Type": "application/json" },
      data: { consent: true, durationMs: total, segments: uploaded }
    });
    uni.showToast({ title: "纪要生成中，稍后到通话记录查看", icon: "none", duration: 2600 });
  } catch (error) {
    uni.showToast({
      title: "录音已保存，但纪要提交失败：" + (error?.message || "网络异常"),
      icon: "none",
      duration: 3200
    });
  }
}

onBeforeUnmount(() => {
  stopTimer();
  clearTimeout(resetTimer);
  resetMedia();
  client?.close();
});

defineExpose({ openDial, openDialWith, mediaStatus });
</script>

<template>
  <view v-if="visible" class="call-layer">
    <view class="call-card" :data-media-status="mediaStatus">
      <!-- 拨号面板 -->
      <template v-if="stage === 'dial'">
        <view class="head">
          <text class="title">发起通话</text>
          <text class="sub">最多 {{ maxPeople }} 人同时在线 · {{ sfuEnabled ? '媒体经自建 SFU 转发，隐私可控' : '媒体点对点直连，服务器只做信令' }}</text>
        </view>
        <view class="pick-head">
          <text class="pick-label">选择家人（已选 {{ picked.length }} 人）</text>
          <text class="pick-all" @click="pickAll">选全家</text>
        </view>
        <scroll-view scroll-y class="member-list">
          <view
            v-for="item in roster"
            :key="item.id"
            :class="['member', { on: picked.includes(String(item.id)) }]"
            @click="togglePick(item.id)"
          >
            <view class="avatar">{{ (item.displayName || '家').slice(0, 1) }}</view>
            <view class="member-body">
              <text class="member-name">{{ item.displayName || '家人' }}</text>
              <text class="member-role">{{ item.role === 'ADMIN' ? '管理员' : '家庭成员' }}</text>
            </view>
            <view class="check">{{ picked.includes(String(item.id)) ? '✓' : '' }}</view>
          </view>
          <view v-if="!roster.length" class="empty">{{ rosterError || '正在加载家庭成员…' }}</view>
        </scroll-view>
        <text v-if="errorText" class="error">{{ errorText }}</text>
        <view class="actions">
          <button class="ghost" :disabled="busy" @click="closeDial">取消</button>
          <button class="ghost" :disabled="!picked.length || busy" @click="dial('AUDIO')">语音</button>
          <button class="primary" :disabled="!picked.length || busy" @click="dial('VIDEO')">视频通话</button>
        </view>
      </template>

      <!-- 来电 -->
      <template v-else-if="stage === 'incoming'">
        <view class="incoming">
          <view class="pulse-ring"><view class="avatar xl">{{ incomingName.slice(0, 1) }}</view></view>
          <text class="incoming-name">{{ incomingName }}</text>
          <text class="incoming-sub">{{ kind === 'VIDEO' ? '邀请你视频通话' : '邀请你语音通话' }}</text>
          <text v-if="errorText" class="error">{{ errorText }}</text>
          <view class="incoming-actions">
            <button class="danger-round" :disabled="busy" @click="reject">拒绝</button>
            <button class="accept-round" :loading="busy" :disabled="busy" @click="accept">接听</button>
          </view>
        </view>
      </template>

      <!-- 呼叫中 / 通话中 / 已结束 -->
      <template v-else>
        <view class="head live">
          <view class="live-left">
            <text class="title">{{ kind === 'VIDEO' ? '视频通话' : '语音通话' }}</text>
            <text class="sub">{{ stageTitle }}</text>
            <!-- 断线态必须让用户看得见：重连中 / 已断开分别提示，正常挂断时 mediaStatus 已复位为 ok -->
            <text v-if="mediaStatus === 'reconnecting'" class="media-state reconnecting">媒体重连中…</text>
            <text v-else-if="mediaStatus === 'lost'" class="media-state lost">网络不稳定，可挂断重拨</text>
            <!-- 录音必须有醒目状态：房间里每个人都该一眼看到自己正在被录 -->
            <text v-if="recording" class="rec-badge">
              ● 录音中{{ String(recordOwner) === selfId ? '（由我录制）' : '（' + nameOf(recordOwner) + ' 录制）' }}
            </text>
          </view>
          <text class="count">{{ tiles.length }} 人在线</text>
        </view>

        <view :class="['frame', { duo: tiles.length === 2, single: tiles.length === 1 }]">
          <view v-for="tile in tiles" :key="tile.userId" :class="['tile', { 'is-self': tile.isSelf }]">
            <CallVideo
              v-if="kind === 'VIDEO' && tile.stream && tile.cam"
              :stream="tile.stream"
              :muted="tile.isSelf"
              :mirror="tile.isSelf"
            />
            <view v-else class="audio-tile">
              <view class="avatar lg">{{ tile.initial }}</view>
              <text class="audio-name">{{ tile.name }}</text>
              <text v-if="!tile.cam && kind === 'VIDEO'" class="camera-off">摄像头已关闭</text>
              <!-- 没有视频画面时（语音通话 / 对方关摄像头）由这里承载远端声音 -->
              <CallAudio v-if="!tile.isSelf && tile.stream" :stream="tile.stream" />
            </view>
            <view class="tile-bar">
              <text class="who">{{ tile.isSelf ? '我' : tile.name }}</text>
              <text v-if="!tile.mic" class="muted-badge">静音</text>
            </view>
          </view>
          <view v-if="!tiles.length" class="waiting">
            <text class="waiting-text">{{ stage === 'outgoing' ? '正在等待家人接听…' : '正在连接…' }}</text>
          </view>
        </view>

        <text v-if="stage === 'outgoing'" class="tip">响铃最长 45 秒，无人接听会自动结束</text>

        <view class="controls">
          <view :class="['ctrl', { off: !micOn }]" @click="toggleMic">
            <text class="ctrl-icon">{{ micOn ? '🎙' : '🔇' }}</text>
            <text class="ctrl-label">{{ micOn ? '麦克风' : '已静音' }}</text>
          </view>
          <view v-if="kind === 'VIDEO'" :class="['ctrl', { off: !camOn }]" @click="toggleCam">
            <text class="ctrl-icon">{{ camOn ? '📷' : '🚫' }}</text>
            <text class="ctrl-label">{{ camOn ? '摄像头' : '已关闭' }}</text>
          </view>
          <view v-if="kind === 'VIDEO'" class="ctrl" @click="flipCamera">
            <text class="ctrl-icon">🔄</text>
            <text class="ctrl-label">切换</text>
          </view>
          <view :class="['ctrl', { rec: recording }]" @click="toggleRecord">
            <text class="ctrl-icon">{{ recording ? '⏹' : '📝' }}</text>
            <text class="ctrl-label">{{ recordBusy ? '处理中' : recording ? '停止录音' : '通话纪要' }}</text>
          </view>
          <view class="ctrl hangup" @click="hangup">
            <text class="ctrl-icon">✕</text>
            <text class="ctrl-label">挂断</text>
          </view>
        </view>
      </template>
    </view>
  </view>
</template>

<style scoped>
.call-layer {
  position: fixed;
  inset: 0;
  z-index: 900;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(20, 43, 83, 0.42);
  backdrop-filter: blur(8px);
  -webkit-backdrop-filter: blur(8px);
  padding: 20px;
  box-sizing: border-box;
}
.call-card {
  width: min(560px, 100%);
  max-height: 92vh;
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 24px;
  border-radius: 30px;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid rgba(255, 255, 255, 0.8);
  box-shadow: 0 16px 40px rgba(134, 187, 255, 0.35);
  backdrop-filter: blur(20px);
  -webkit-backdrop-filter: blur(20px);
  box-sizing: border-box;
}
.head {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.head.live {
  flex-direction: row;
  align-items: flex-start;
  justify-content: space-between;
}
.live-left {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.title {
  font-size: 17px;
  font-weight: 650;
  color: var(--c-ink);
}
.sub {
  font-size: 11px;
  color: var(--c-muted);
  line-height: 1.6;
}
.count {
  font-size: 11px;
  color: var(--c-primary);
  background: var(--c-primary-soft);
  border-radius: 3px;
  padding: 4px 10px;
}
.pick-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.pick-label,
.pick-all {
  font-size: 12px;
  color: var(--c-ink-2);
}
.pick-all {
  color: var(--c-primary);
}
.member-list {
  max-height: 300px;
  display: flex;
  flex-direction: column;
}
.member {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 12px;
  border-radius: 14px;
  margin-bottom: 8px;
  background: var(--c-surface-2);
  border: 1px solid transparent;
}
.member.on {
  background: var(--c-primary-soft);
  border-color: rgba(196, 121, 90, 0.4);
}
.avatar {
  width: 38px;
  height: 38px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #fff;
  font-size: 15px;
  background: var(--c-primary-deep);
  flex-shrink: 0;
}
.avatar.lg {
  width: 64px;
  height: 64px;
  font-size: 24px;
}
.avatar.xl {
  width: 92px;
  height: 92px;
  font-size: 34px;
}
.member-body {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}
.member-name {
  font-size: 14px;
  font-weight: 600;
  color: var(--c-ink);
}
.member-role {
  font-size: 11px;
  color: var(--c-muted);
}
.check {
  width: 22px;
  height: 22px;
  border-radius: 50%;
  border: 1px solid var(--c-line);
  color: #fff;
  font-size: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
}
.member.on .check {
  background: var(--c-primary);
  border-color: var(--c-primary);
}
.actions {
  display: flex;
  gap: 10px;
}
.actions button {
  flex: 1;
  margin: 0;
  font-size: 13px;
  border-radius: 30px;
  height: 42px;
  line-height: 42px;
}
.ghost {
  background: rgba(255, 255, 255, .54);
  color: #142B53;
  border: 1px solid rgba(255, 255, 255, .8);
}
.primary {
  background: #4F7DC6;
  color: #F4F7FF;
  border: 1px solid rgba(255, 255, 255, .8);
  box-shadow: 0 8px 20px rgba(134, 187, 255, .45);
}
.incoming {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 26px 0 12px;
}
.pulse-ring {
  padding: 14px;
  border-radius: 50%;
  background: var(--c-primary-tint);
  animation: pulse 1.8s ease-in-out infinite;
}
@keyframes pulse {
  0%, 100% { box-shadow: 0 0 0 0 rgba(196, 121, 90, 0.35); }
  50% { box-shadow: 0 0 0 18px rgba(196, 121, 90, 0); }
}
.incoming-name {
  font-size: 20px;
  font-weight: 650;
  color: var(--c-ink);
}
.incoming-sub {
  font-size: 12px;
  color: var(--c-muted);
}
.incoming-actions {
  display: flex;
  gap: 40px;
  margin-top: 18px;
}
.incoming-actions button {
  width: 84px;
  height: 84px;
  border-radius: 50%;
  margin: 0;
  font-size: 14px;
  color: #fff;
  line-height: 84px;
  padding: 0;
}
.danger-round {
  background: #a8543f;
}
.accept-round {
  background: #5f8772;
}
.frame {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
  min-height: 260px;
  max-height: 52vh;
  position: relative;
}
.frame.duo {
  display: block;
  min-height: 320px;
}
.frame.single {
  display: block;
  min-height: 300px;
}
.frame.single .tile {
  height: 100%;
}
.frame.duo .tile:not(.is-self) {
  height: 100%;
}
.frame.duo .tile.is-self {
  position: absolute;
  right: 10px;
  bottom: 10px;
  width: 30%;
  height: 34%;
  border: 2px solid rgba(255, 255, 255, 0.85);
  box-shadow: 0 6px 18px rgba(0, 0, 0, 0.25);
}
.tile {
  position: relative;
  border-radius: 16px;
  overflow: hidden;
  background: #2b2421;
  min-height: 130px;
}
.audio-tile {
  height: 100%;
  min-height: 130px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  background: linear-gradient(160deg, #4b3c35, #2b2421);
}
.audio-name {
  color: rgba(255, 255, 255, 0.86);
  font-size: 12px;
}
.camera-off {
  color: rgba(255, 255, 255, 0.55);
  font-size: 10px;
}
.tile-bar {
  position: absolute;
  left: 8px;
  bottom: 8px;
  right: 8px;
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.who {
  font-size: 11px;
  color: #fff;
  background: rgba(0, 0, 0, 0.4);
  border-radius: 8px;
  padding: 2px 8px;
}
.muted-badge {
  font-size: 10px;
  color: #fff;
  background: rgba(185, 106, 91, 0.85);
  border-radius: 8px;
  padding: 2px 6px;
}
.waiting {
  grid-column: 1 / -1;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 16px;
  background: var(--c-surface-2);
  min-height: 240px;
}
.waiting-text {
  font-size: 13px;
  color: var(--c-muted);
}
.tip {
  font-size: 11px;
  color: var(--c-muted);
  text-align: center;
}
.controls {
  display: flex;
  justify-content: center;
  gap: 18px;
  padding-top: 6px;
}
.ctrl {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
}
.ctrl-icon {
  width: 48px;
  height: 48px;
  line-height: 48px;
  text-align: center;
  border-radius: 50%;
  background: var(--c-surface-2);
  border: 1px solid var(--c-line);
  font-size: 18px;
}
.ctrl.off .ctrl-icon {
  background: var(--c-danger-soft);
  border-color: rgba(185, 106, 91, 0.35);
}
.ctrl.hangup .ctrl-icon {
  background: #a8543f;
  color: #fff;
  border-color: transparent;
}
/* 录音中：红点 + 红底，和静音/关摄像头这类「关掉某个输入」区分开 */
.ctrl.rec .ctrl-icon {
  background: rgba(216, 86, 107, 0.14);
  border-color: rgba(216, 86, 107, 0.5);
}
.rec-badge {
  margin-top: 2px;
  font-size: 10px;
  line-height: 1.6;
  color: #c24055;
  font-weight: 600;
}
.media-state {
  margin-top: 2px;
  font-size: 10px;
  line-height: 1.6;
  font-weight: 600;
}
.media-state.reconnecting { color: #b8791f; }
.media-state.lost { color: #c24055; }
.ctrl-label {
  font-size: 10px;
  color: var(--c-muted);
}
.error {
  font-size: 11px;
  color: var(--c-danger);
  text-align: center;
}
.empty {
  text-align: center;
  color: var(--c-muted);
  font-size: 12px;
  padding: 24px 0;
}
</style>
