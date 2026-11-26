/**
 * LiveKit 远端轨 → MediaStream 的收敛逻辑（纯函数，可在 node --test 下直接断言）。
 *
 * 背景：LiveKit 对同一个 participant 的 audio 与 video 各触发一次 TrackSubscribed，
 * 若都用 identity 作 key 覆盖写入，video 后到就会把 audio 冲掉——表现为「听不到声音」
 * 和「纪要漏话」。这里按 (identity, kind) 分槽保存，取值时再合成一条含全部可用轨的
 * MediaStream，保证 CallVideo / CallAudio / CallRecorder 拿到的流永远带音轨。
 *
 * 状态是可序列化的普通对象：{ [identity]: { audio: track|null, video: track|null } }
 * 两轨皆空时删除该 identity，等价于「该成员流已移除」。
 */

function normalizeKind(kind) {
  const text = String(kind || "").toLowerCase();
  if (text.includes("audio") || text.includes("microphone")) return "audio";
  if (text.includes("video") || text.includes("camera")) return "video";
  return "";
}

/** 写入/替换某成员某类轨道，返回新 state（不可变）。 */
export function mergeTracks(state, id, kind, track) {
  const key = String(id == null ? "" : id);
  const slot = normalizeKind(kind);
  if (!key || !slot) return state;
  const prev = state[key] || { audio: null, video: null };
  return { ...state, [key]: { ...prev, [slot]: track || null } };
}

/** 删除某成员的某一类轨道；两轨皆空时移除该成员，返回新 state。 */
export function removeRemoteStream(state, id, kind) {
  const key = String(id == null ? "" : id);
  const slot = normalizeKind(kind);
  if (!key || !slot) return state;
  const prev = state[key];
  if (!prev) return state;
  const next = { ...prev, [slot]: null };
  if (!next.audio && !next.video) {
    const out = { ...state };
    delete out[key];
    return out;
  }
  return { ...state, [key]: next };
}

/** 成员离开：清空其全部轨道，返回新 state。 */
export function dropParticipant(state, id) {
  const key = String(id == null ? "" : id);
  if (!key || !(key in state)) return state;
  const out = { ...state };
  delete out[key];
  return out;
}

/** 取某成员的全部可用轨（audio 在前，保证混音先看到音轨）。 */
export function tracksOf(state, id) {
  const entry = state[String(id == null ? "" : id)];
  if (!entry) return [];
  return [entry.audio, entry.video].filter(Boolean);
}

/**
 * 合成某成员的 MediaStream。无轨返回 null。
 * StreamCtor 可注入（node 测试无全局 MediaStream 时传 fake）。
 */
export function buildRemoteStream(state, id, StreamCtor) {
  const tracks = tracksOf(state, id);
  if (!tracks.length) return null;
  const Ctor = StreamCtor || globalThis.MediaStream;
  if (!Ctor) return null;
  return new Ctor(tracks);
}

/**
 * 录音输入：只收录含 audio 轨的成员，且把 audio+video 合成一条流。
 * 纯视频成员绝不进入混音（Web Audio 会建出零音轨 source，该成员在纪要里静默）。
 */
export function collectRecorderStreams(state, StreamCtor) {
  const out = {};
  Object.keys(state).forEach(id => {
    if (!state[id]?.audio) return;
    const stream = buildRemoteStream(state, id, StreamCtor);
    if (stream) out[id] = stream;
  });
  return out;
}

// —— 兼容别名：与 qa-engineer 约定的命名，指向同一实现 ——
export const applyRemoteStream = mergeTracks;
export const removeParticipant = dropParticipant;
