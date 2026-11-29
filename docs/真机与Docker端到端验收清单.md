# 真机与 Docker 端到端验收清单

- 用途：本轮代码体检只做到「代码层 + 构建层 + 配置层」全绿。本文档是发布前必须在**真实环境**执行的验收清单，供在有 Docker daemon、微信开发者工具与真机的环境上逐项打勾。
- 与 `docs/正式环境验收执行方案.md` 的关系：那份是完整的背景与整改说明；本清单是按执行顺序整理的可操作步骤，并补充了 2026-11-29 这轮修复引入的注意事项。
- 前提：所有示例密钥必须替换（`infra/.env` 中的 JWT / Nacos token / IoT 加密密钥 / 档案密钥 / TURN 密钥）。

---

## 阶段 0：配置预检（本机即可，无需 Docker daemon）

```bash
cd infra
docker compose config --quiet
```

- [ ] 通过（无任何插值/语法错误）
- 本轮变更点：新增 `NACOS_USERNAME/NACOS_PASSWORD/NACOS_AUTH_IDENTITY_KEY/VALUE` 注入（默认 nacos 可启动）、`FAMILY_MEDIA_AI_URL` 指向 ai 容器、mysql/redis/rabbitmq 改为 `condition: service_healthy`、`restart: unless-stopped`、Prometheus/LiveKit 的 `host.docker.internal` 与 `extra_hosts`。
- [ ] 已把 `.env.example` 复制为 `.env` 并替换全部示例密钥
- [ ] IoT 加密密钥已配置（`FAMILY_IOT_ENCRYPTION_KEY`，32 字节随机密钥的 Base64）——本轮改为 fail-closed，留空 iot-svc 会直接启动失败，这是预期行为。

## 阶段 1：基础设施与服务启动

```bash
cd infra
docker compose up -d nacos mysql redis rabbitmq
docker compose ps            # 等 mysql/redis/rabbitmq 全部 healthy
docker compose up -d         # 启动全部 19 个服务
docker compose ps            # 确认无 Exited / Restarting
```

- [ ] 全部容器 healthy 或 up，无反复重启
- [ ] Nacos 控制台（http://localhost:8848/nacos，账号密码为 `.env` 中的 `NACOS_USERNAME/NACOS_PASSWORD`）能看到 **10 个服务全部注册成功**
  - 本轮重点：此前 compose 开了鉴权却没配客户端凭据，服务注册会 403。若此项失败，先核对各服务 yml 的 `spring.cloud.nacos.discovery.username/password` 与 compose 注入是否一致。
- [ ] MySQL 中 10 个库均已建表，`flyway_schema_history` 每个库版本为最新
- [ ] 网关健康：`curl http://localhost:8080/actuator/health` 返回 UP

## 阶段 2：接口冒烟

```bash
node scripts/api-smoke.mjs          # 指向容器化网关 http://localhost:8080
node scripts/verify-all.mjs         # 六项后端/前端门禁 + 入口守卫
```

- [ ] api-smoke 全通过（登录 → 各业务模块 CRUD → 文件上传/元数据/下载/删除闭环）
- [ ] verify-all 全绿（backend verify / shared 单测 / 四端构建 / entry:guard）
- [ ] 重点回归本轮修复项：
  - [ ] 普通成员查看用药提醒：看不到他人 PRIVATE 用药计划
  - [ ] 普通成员查看通话纪要列表：只看到自己参与过的通话；管理员可看全部
  - [ ] 给自己的 PRIVATE 动态点赞：不再 404
  - [ ] IoT 场景触发失败：接口返回失败（非"成功但没动作"）
  - [ ] IoT 加密密钥留空时 iot-svc 启动失败（fail-closed 生效）

## 阶段 3：401 统一登出（三端）

- [ ] 登录任一端后，在另一个浏览器清掉后端 session 或等 token 过期
- [ ] 触发任意请求（列表、成员、公告、动态、相册、上传图片）后：自动退回登录页，不是停在空列表 + toast
- [ ] 本轮改动：请求层统一派发 `session-ended` 事件，mini-family / mobile-app / mini-archive 三个宿主订阅。重点覆盖此前漏掉的 MembersPanel / NoticesPanel / DynamicsPanel / AlbumsPanel。

## 阶段 4：公网 TURN 与 SFU 多人通话（最大缺口）

- [ ] 按 `docs/正式环境验收执行方案.md` 第 4 节配置公网 TURN，实网穿透测试通过（对称 NAT / 移动网络）
- [ ] `scripts/call-browser-smoke.mjs` 双人通话闭环：呼叫 → 接听 → 音视频 → 挂断
- [ ] `scripts/call-browser-group.mjs` 逐步加压到 8 人以上：
  - [ ] mesh 模式在 8 人时达到预设瓶颈（确认需切 SFU）
  - [ ] 开启 `FAMILY_LIVEKIT_ENABLED=true` 后，LiveKit 容器正常启动并注册
  - [ ] 8 人以上通话音视频流畅
  - [ ] 本轮注意：`LIVEKIT_INTERNAL_URL` 已改为 `host.docker.internal:7880`，media-svc 与 prometheus 已加 `extra_hosts: host.docker.internal:host-gateway`。若 Linux 宿主名解析失败，确认 `extra_hosts` 是否生效。
- [ ] 通话录音 → 转写 → 纪要全链路：
  - [ ] 挂断后纪要状态从 UPLOADED → TRANSCRIBING → READY
  - [ ] 本轮重点：异步任务改用 24h 有效期的异步专用 JWT，不再复用用户 60 分钟 token。**验收方法**：提交录音后故意等待/模拟超过 1 小时再让任务执行（或在测试中把 token 过期时间调短），确认转写不因 401 失败。

## 阶段 5：双小程序真机回归

- [ ] 用 HBuilderX / 微信开发者工具分别构建 `mini-family`、`mini-archive`、`mobile-app` 的微信小程序版本
- [ ] 真机（iOS + Android 各一台）逐项：
  - [ ] 登录、退出、token 过期自动退回登录页
  - [ ] 聊天：文字/图片/文件/语音发送，快速切换会话不串消息
  - [ ] 分页列表：加载更多 → 刷新 → 再加载更多，不卡死
  - [ ] 用药复诊：单个接口失败时其他区块仍显示
  - [ ] 文件预览与下载（鉴权 URL 在小程序端可用）
  - [ ] 通话（若真机环境允许）
- [ ] 本轮改动涉及共享面板与请求层，需特别验证 IotPanel 在小程序端的标签渲染（审查中曾提示 HTML 原生标签在小程序端可能不渲染，若真机出现问题需按 `view/text/button` 改造）。

## 阶段 6：监控告警与证据留存

- [ ] Prometheus 能抓到所有服务的 `/actuator/prometheus`（含 LiveKit `host.docker.internal:6789`）
- [ ] Grafana 面板显示 AI 指标（`family_ai_model_exhausted_total`、`family_ai_first_token_duration_seconds_bucket`）
- [ ] 告警规则（family-change-guard / family-ai-guard）能触发并投递到指定 Webhook
- [ ] 留存证据：`docker compose ps` 输出、Nacos 服务列表、MySQL 表结构、api-smoke 结果 JSON、SFU 压测数据、真机截图

---

## 验收通过的定义

以上 6 个阶段全部打勾，才算「真机/Docker 端到端验收完成」。在此之前，项目的正确表述是：**代码层与构建层已验证通过，部署真实环境验收进行中**。
