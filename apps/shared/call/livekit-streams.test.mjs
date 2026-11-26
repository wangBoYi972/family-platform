import test from "node:test";
import assert from "node:assert/strict";
import {
  mergeTracks,
  removeRemoteStream,
  dropParticipant,
  tracksOf,
  buildRemoteStream,
  collectRecorderStreams,
  applyRemoteStream,
  removeParticipant
} from "./livekit-streams.mjs";

const A = { id: "a1", kind: "audio" };
const V = { id: "v1", kind: "video" };

// node 环境没有 MediaStream，用最小 fake 替代构造过程。
class FakeStream {
  constructor(tracks) {
    this.tracks = tracks;
  }
}

test("audio-only：写入音轨后 state 可直接 deepEqual", () => {
  const next = mergeTracks({}, "u1", "audio", A);
  assert.deepEqual(next, { u1: { audio: A, video: null } });
});

test("video-only：写入视频轨不影响 audio 槽", () => {
  const next = mergeTracks({}, "u1", "video", V);
  assert.deepEqual(next, { u1: { audio: null, video: V } });
});

test("audio+video 合并共存：两条轨都在同一成员下", () => {
  let state = mergeTracks({}, "u1", "audio", A);
  state = mergeTracks(state, "u1", "video", V);
  assert.deepEqual(state, { u1: { audio: A, video: V } });
  assert.deepEqual(tracksOf(state, "u1"), [A, V]);
});

test("video 后到不覆盖 audio（双轨覆盖回归）", () => {
  let state = mergeTracks({}, "u1", "audio", A);
  state = mergeTracks(state, "u1", "video", V);
  assert.strictEqual(state.u1.audio, A);
  assert.deepEqual(buildRemoteStream(state, "u1", FakeStream).tracks, [A, V]);
});

test("audio 后到同样不覆盖已存在的 video", () => {
  let state = mergeTracks({}, "u1", "video", V);
  state = mergeTracks(state, "u1", "audio", A);
  assert.deepEqual(state, { u1: { audio: A, video: V } });
});

test("单轨退订只删该轨，另一轨保留", () => {
  let state = mergeTracks(mergeTracks({}, "u1", "audio", A), "u1", "video", V);
  const next = removeRemoteStream(state, "u1", "video");
  assert.deepEqual(next, { u1: { audio: A, video: null } });
  assert.strictEqual(next.u1.audio, A);
});

test("删掉最后一轨时移除成员条目", () => {
  let state = mergeTracks({}, "u1", "audio", A);
  state = removeRemoteStream(state, "u1", "audio");
  assert.deepEqual(state, {});
  assert.strictEqual(buildRemoteStream(state, "u1", FakeStream), null);
});

test("成员离开清空全部轨，不影响其他成员", () => {
  let state = mergeTracks(mergeTracks({}, "u1", "audio", A), "u1", "video", V);
  state = mergeTracks(state, "u2", "audio", { id: "a2", kind: "audio" });
  const next = dropParticipant(state, "u1");
  assert.deepEqual(next, { u2: { audio: { id: "a2", kind: "audio" }, video: null } });
});

test("collectRecorderStreams 只收录带音轨的成员（纯视频不进混音）", () => {
  let state = mergeTracks({}, "u1", "video", V);
  state = mergeTracks(state, "u2", "audio", A);
  state = mergeTracks(state, "u2", "video", { id: "v2", kind: "video" });
  const result = collectRecorderStreams(state, FakeStream);
  assert.deepEqual(Object.keys(result), ["u2"]);
  assert.deepEqual(result.u2.tracks, [A, { id: "v2", kind: "video" }]);
});

test("kind 归一：LiveKit 的 Track.Kind 值可识别", () => {
  let state = mergeTracks({}, "u1", "microphone", A);
  state = mergeTracks(state, "u1", "camera", V);
  assert.deepEqual(state, { u1: { audio: A, video: V } });
});

test("别名与实现一致：applyRemoteStream / removeParticipant", () => {
  const a = applyRemoteStream({}, "u1", "audio", A);
  assert.deepEqual(a, mergeTracks({}, "u1", "audio", A));
  assert.deepEqual(removeParticipant(a, "u1"), dropParticipant(a, "u1"));
});
