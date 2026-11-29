// 会话失效的全局通知通道。
//
// 背景：请求层（uni-client / mini-archive 的 request）在 401 时只能清掉本地 token，
// 但「跳回登录页」属于宿主的职责。此前靠每个面板 defineEmits('session-ended')
// 再让宿主逐个绑定， MembersPanel / NoticesPanel / DynamicsPanel / AlbumsPanel
// 四个面板漏了，导致 token 过期后界面停在空列表 + toast，不会自动退出。
//
// 用一个模块级订阅表统一派发：请求层只管 emit，宿主只管 subscribe，面板完全不用感知。
// 不依赖 uni.$emit/$on（各端 uniApi 封装未代理这两个方法，且 H5 模块初始化时裸 uni 是残缺对象）。

const listeners = new Set();

/** 请求层检测到 401 时调用：清 token 已完成，这里只负责通知宿主收尾。 */
export function emitSessionEnded() {
  for (const fn of [...listeners]) {
    try { fn(); } catch { /* 单个宿主订阅出错不能影响其他订阅者 */ }
  }
}

/** 宿主订阅；返回退订函数，供 onUnmounted 调用。 */
export function subscribeSessionEnded(fn) {
  if (typeof fn !== "function") return () => {};
  listeners.add(fn);
  return () => listeners.delete(fn);
}
