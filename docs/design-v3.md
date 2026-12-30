# Lunacia 3.0 设计方案与实施规范

> 这份文档保留 3.0 的历史设计。3.1 的并行处理、媒体采样、单窗口授权与敏感操作规则见[当前架构](architecture-3.1.md)和[使用指南](guide-3.1.md)。

> 本文档汇总主对话与 `/grill-me` 梳理定案，作为第 1 步（云端重构）与第 2 步（手机端重构）的唯一设计与协议基准。

## 1. 核心产品形态

- **统一云端大脑**：真正的「她」完全运行在云端（人格、记忆、情绪、动机、内心思考、日记、自主活动、看手机截图决策全部由云端单一多模态模型承担）。
- **手机端为纯粹窗口、眼睛和手**：打开 Lunacia直接进入「只和她聊」的专属云端对话，不再维护本地直连聊天模型与独立屏幕任务表单。
- **实时到达与中途交互**：
  - 手机与云端保持轻量实时长连接（SSE）+ Android 双通知通道（静默保活通道可折叠隐藏图标 + 正常消息/申请弹窗通道）。
  - 聊天消息内直接嵌入「同意 / 拒绝」操作卡片（拒绝时可选填理由，回流云端大脑触发她按性格即时反应）。
  - 操控手机中途，她可在任意一步决定继续操作、暂停弹顶部轻悬浮气泡问你/确认、或觉得够了主动结束并写入记忆。

---

## 2. 第 1 步：云端重构规范（`cloud/`）

### 2.1 统一多模态网关（`cloud/gateway.py`）

- 扩展 `Gateway.ask(prompt, cap, images=None)` 与 `Gateway.quote(prompt, cap, images=None)`：
  - `images` 可选（默认 `None`，完全兼容既有双参数调用与单测）。
  - 每张图片支持 `{"mime": "image/jpeg"|"image/png"|"image/webp", "data": "<base64>"}` 或 `data:image/...;base64,...` 字符串；校验 MIME 与大小上限（单张不超过 4MB，单次最多 2 张）。
  - `protocol == "openai"`（含 OpenAI、Gemini OpenAI 兼容端点、Qwen 等）：有图时构造多模态 `content` 数组（`{"type":"text",...}` + `{"type":"image_url","image_url":{"url":"data:<mime>;base64,<data>"}}`）。
  - `protocol == "anthropic"`：有图时构造 `content` 数组（`{"type":"image","source":{"type":"base64","media_type":mime,"data":data}}` + `{"type":"text","text":prompt}`）。
  - `quote` 在包含图片时保守加计图片 token 估算（例如每张图 +1500 input tokens）用于预算预占。
- 保留既有能力：`max_tokens >= 4096`、截断 JSON 恢复、Gemini Google Search Grounding → Tavily → DuckDuckGo/Wikipedia 联网搜索路由。

### 2.2 内心思考 + 按天日志文件 + 精简滑动心流

- **单次调用先思考再输出**：每轮对话、自主活动、拒绝回应、看屏决策仍只算 **1 次 API 调用**；同一 JSON 响应中先产出 `"thought"`（内心独白），再产出 `"text"` / 动作 / 数值变化。严禁在 `text` 中泄露内部推理。
- **按天落盘思考日志**：
  - 路径：`<data_dir>/logs/thoughts-YYYY-MM-DD.jsonl`（UTF-8 JSONL，日期按 `mind.ZONE` 计算；`Service` 从 `store` 所在目录推导 `log_dir`，避免单测污染 `cloud/data/`）。
  - 每行记录：`at`（ms）、`time`（ISO 字符串）、`kind`（`chat`/`phone_reject`/`screen_step`/`create` 等）、`thought`、`summary`、`drive_delta`、`affect_delta`、`drive_reason`。
- **滑动工作心流窗口**：
  - 绝不把历史所有思考塞进上下文。
  - 状态中维护 `workingThoughts`（最多保留最近 3 条极简思路，每条 `thought` 截断至 ≤180 字），提示词只带最近 2–3 条；旧思考交给定期记忆压缩消化。
  - 保留原有 `s["thoughts"]`（未完成愿望）语义不变。
- **管理台可见**：`admin` 视图返回 `workingThoughts` 与当日最近思考日志（如 `thoughtLog` 最近 30 条），在 `cloud/static/admin.js` 中可读展示（手机端 `sync` 视图不暴露内心思考）。

### 2.3 模型自主判断动机与情绪 + 物理防抖限幅（`cloud/mind.py`）

- 升级 `apply_event(s, kind, t, reaction=None)`：
  - 若 `reaction` 中包含有效字典 `drive_delta`：仅接受 `LABELS` 内的合法键与有限数值，**每个动机单次限幅 `[-25, +25]`**，总值保持 `0..100`；替代写死的 `EFFECTS[kind]`。
  - 若 `reaction` 未提供有效 `drive_delta`（或全空/非法）：自动回退到原有 `EFFECTS[kind]`，保持向后兼容（并确保既有单测如 `test_time` 全部通过）。
  - 若 `reaction` 中包含有效字典 `affect_delta`：仅接受 `joy`、`energy`，**单次限幅 `[-0.35, +0.35]`**，总值保持 `[-1, 1]`；未提供时回退原有 `tone`/`novel` 逻辑。
  - 记录可选 `drive_reason`（≤160 字）写入 `driveLog` 条目的 `reason` 字段（以及思考日志）。
  - 保留时间自然衰减 `decay()` 作为生物钟；预算与调用上限（`monthly`、`baseCost`、`dailyCalls`、`dailyMessages`、`usage`）始终硬控，模型不可修改。

### 2.4 申请/拒绝闭环与聊天内嵌卡片（`cloud/notebook.py`、`cloud/service.py`）

- **聊天内嵌关联**：
  - 聊天中产生操控申请时，将 `request["id"]` 写入对应 assistant 消息的 `requestId` 字段，并在 `request` 上记录 `messageId`，便于手机端直接在消息下方渲染「同意 / 拒绝」卡片。
  - `decision(op="approve")` 中 `minutes` 改为可选（缺省时 `screen_task` 默认 8 分钟，其它默认 5 分钟；显式传入时仍校验 `1 <= minutes <= 10`）。
- **拒绝带可选理由 → 按性格即时回应**：
  - `decision` 支持 `{"op":"decision","id":...,"decision":"reject","reason":"可选理由"}`。
  - 标记申请为 `rejected` 并记录 `rejectReason`。
  - 若模型已就绪、未暂停且当前不忙，立即触发一次单轮大脑回应（`phone_reject`），将她的性格、记忆、近期心流、被拒申请内容及用户拒绝理由送入云端模型：
    - 她产出 `thought`、`text`（按自身性格自然回应：如撒娇再求、傲娇吐槽、或体谅退让）、`drive_delta` / `affect_delta` / `drive_reason`，以及可选的再次申请 `request`（受 `settings["phone"]` 开关与连续重申上限保护，防止死循环）。
    - 将回应追加到 `messages`（若再次发起申请则绑定 `requestId`）、落盘思考日志、推送实时事件。
    - 若本次回应模型调用出错或超预算，不能回滚用户的拒绝决定，优雅降级并保留 `rejected` 状态。

### 2.5 云端看屏会话状态机（`act` / `ask` / `confirm` / `done`）

- 新增设备端 `op`（加入 `DEVICE` 白名单）：`screen_start`、`screen_step`、`screen_stop`。
- **`screen_start`**：
  - 参数：`{op:"screen_start", requestId?, goal?, target?, approve?:bool}`。
  - 校验 `settings["phone"]` 开启且未暂停；若带 `requestId` 且为 `pending` 且 `approve=True` 可一步批准启动；若为 `approved` 则直接启动。
  - 初始化会话：`sessionId`、`requestId`、`goal`、`target`、`startedAt`、`round=0`、`maxRounds=30`、`maxDurationMs=480000`（8 分钟）、`status="running"`、`steps=[]`、`pendingPrompt=None`。
- **`screen_step`**：
  - 参数：`{op:"screen_step", sessionId, image?, pkg?, appLabel?, nodes?, screen?, userReply?, confirmed?, lastActionResult?}`。
  - **无隐私词/App 黑名单硬拦截**；仅保留技术防失控护栏（超过 30 轮或 8 分钟自动收尾 `done`）。
  - 走 `charge(...)` 扣费并调用多模态 `api.ask(prompt, cap=1200, images=...)`。
  - 提示词明确边界：**只有「通讯软件对外发送消息」和「付款/转账/下单支付」才输出 `decision: "confirm"`**，其余刷手机、浏览、搜索、切应用直接放开；任何时候想问用户可输出 `decision: "ask"`；觉得完成或看够了可输出 `decision: "done"`。用户点拒绝/回复后不粗暴杀会话，而是把 `confirmed` / `userReply` 交回大脑决定下一步。
  - 结构化返回：`thought`、`decision`（`act` / `ask` / `confirm` / `done`）、`caption`、`action`（`type` 限于 `open_app`/`click`/`tap`/`input`/`scroll_forward`/`scroll_backward`/`back`/`home`/`wait`）、`confirm_kind`（`send_message`/`payment`/空）、`summary`、`reply`、`drive_delta`、`affect_delta`、`drive_reason`。
  - `done` 时：标记会话与关联 `request` 为 `done`，将 `summary` 写入 `activities` 与（若开启 `remember`）`memories`（`episode`），按 `drive_delta`/`affect_delta` 更新状态，若含 `reply` 则发到 `messages`，并推送 SSE 事件。
- **`screen_stop`**：
  - 参数：`{op:"screen_stop", sessionId, reason?}`，立即结束会话并记录结果与推送事件。

### 2.6 实时推送通道（SSE `GET /api/events`）

- 在 `Service` 中维护轻量线程安全事件总线（环形缓冲最近 100 条，单调递增 `seq` + `threading.Condition`），在消息新增、请求变化、看屏会话更新、状态变动时发布事件。
- 在 `cloud/server.py` 中新增 `GET /api/events`（`Authorization: Bearer <token>` 鉴权，支持 `device`/`admin` 角色、`?since=<seq>` 或 `Last-Event-ID` 断点续推、`?once=1` 单次非阻塞拉取便于测试）：
  - 响应 `Content-Type: text/event-stream; charset=utf-8`，定期发送 `: ping\n\n` 心跳。
  - `waitress` 线程数提升至 `threads=12`，确保长连接不阻塞常规 `/api` POST 请求。
- 更新 `cloud/Caddyfile` 为 `reverse_proxy companion:8787 { flush_interval -1 }`，避免反向代理缓冲 SSE 流。
- 若新增 `.py` 文件，同步更新 `cloud/Dockerfile` 的 `COPY` 指令。

### 2.7 验收标准（第 1 步）

1. 原有 `cloud/test_life.py` 18 项测试全部保持通过。
2. 新增离线单元测试全面覆盖：
   - 多模态 `Gateway.ask`（OpenAI / Anthropic 图片结构与 `quote` 估算）；
   - `thoughts-YYYY-MM-DD.jsonl` 按天落盘与 `workingThoughts` 最多保留 3 条、上下文不膨胀；
   - `drive_delta`（±25 限幅）、`affect_delta`（±0.35 限幅）、`drive_reason` 与缺省回退；
   - 聊天内嵌 `requestId`、拒绝带理由触发性格化回应（含再次申请与异常降级）；
   - 云端看屏会话完整状态机（`act` / `ask` / `confirm` / `done` / `screen_stop`、通讯发送与付款确认、用户拒绝确认后继续适配、轮次/超时自动收尾、记忆写回）；
   - `GET /api/events` 鉴权、实时推送与 `?since=` / `?once=1` 行为。
3. `node --check cloud/static/admin.js` 语法检查通过，`cloud/Dockerfile` 与 `cloud/Caddyfile` 保持干净可用。

---

## 3. 第 2 步：手机端重构规范（`app/` 与 `checks/`）

> **实现约束**：Android 客户端保持 **纯 Java 8 + Android SDK（compileSdk 35 / targetSdk 35 / minSdk 26）+ `org.json`**，不引入任何第三方依赖库；必须能通过本地脚本 `build-local.ps1`（常规版与 `-Preview` 体验版）无报错编译打包与签名。版本号升级至 `versionCode = 4`、`versionName = "3.0.0"`（同步更新 `app/build.gradle` 和 `build-local.ps1` 输出文件名 `Lunacia-3.0.apk` / `Lunacia-3.0-preview.apk`）。

### 3.1 纯云端单主界面（移除本地直连聊天与独立屏幕任务表单）

- **主界面结构（`app/src/main/assets/index.html`、`app.css`、`app.js`）**：
  - 彻底移除首页的「本地直连模型聊天」、模型供应商选择/配置页、`providers.json` 本地密钥流程，以及独立的「屏幕任务」表单入口。
  - 打开 Lunacia直接进入 **「和她的云端对话」**（若尚未连接服务器，则直接显示简洁的云端连接配置页：HTTPS 服务器地址 + 设备令牌）。
  - 顶部显示她的名字、实时状态与心情（`activity` · `mood`），并保留清晰顶栏切换：**对话 / 动态 / 日记 / 设置**（不再保留单独的「权限」标签页）。
  - **动态页**：展示 `activities` 与「一起读书」（上传 TXT/MD/EPUB、阅读进度、移除书籍）。
  - **日记页**：展示 `diary` 列表与「请求分享」功能（严禁展示未分享私人日记正文）。
  - **设置页**：
    - 云端连接信息（修改服务器/令牌、断开连接）；
    - **后台实时连接与消息提醒**开关（控制 `CloudStreamService` 与双通知通道）；
    - **屏幕操控无障碍状态卡片**：实时显示「Lunacia 屏幕操控」无障碍服务是否已连接（Android 14+），提供一键跳转系统无障碍设置按钮，以及可选跳转应用通知/电池优化设置按钮（方便在 ColorOS 上折叠保活通道图标与允许后台运行）。
- **聊天内嵌操控申请卡片与拒绝理由闭环**：
  - 聊天消息若关联 `msg.requestId`，直接在该条助手消息气泡下方渲染内嵌操控卡片；若存在尚未关联聊天消息的独立申请（例如她自主发起的 `phone` 申请，无 `messageId` 或对应消息不在当前窗口内），在聊天流末尾（或待处理区）同样渲染卡片，确保不会漏看。
  - `pending` 状态的申请卡片显示操作类型、目标与理由，提供 **「同意」** 与 **「拒绝」** 两个按钮（**去掉旧版 1/5/10 分钟原生弹窗**）：
    - 点 **「同意」**：一步直接批准并触发执行（对 `screen_task` 直接走云端 `screen_start(requestId, approve=true)` 并启动 `ScreenTaskService`；对旧版 `open_app`/`web_search`/`alarms` 保持兼容执行或回退）。
    - 点 **「拒绝」**：弹出轻量输入对话框（可填写拒绝理由，也可留空直接点确认拒绝），调用 `decision(id, "reject", reason)`；云端返回她按性格生成的即时回应后，自动渲染在聊天流中（若她再次发起申请，也会自动内嵌新卡片）。
  - `approved` / `done` / `rejected` / `revoked` / `expired` 卡片清晰显示当前状态、拒绝理由（若有）与操控结果 `result`（若有）。
  - 若当前正在执行看屏会话（`screen.status === "running"` 或本地 `ScreenTaskService.running()`），在聊天顶部显示醒目状态条及 **「停止操控」** 按钮。
- **清理冗余代码（`MainActivity.java` 等）**：
  - 移除 `MainActivity.java` 中本地直连聊天分发（`load`/`select`/`configure`/`forget`/`clear`/`ask`/`cancel`、`ChatBook`、`ChatClient` 调用）及 `ScreenTaskActivity` 入口；仅保留纯云端桥接（`cloud`、`copy`、`exit`、跳转无障碍/通知系统设置、主题与返回键处理）。
  - 移除无用的 `ScreenTaskActivity`（以及 `AndroidManifest.xml` 中对其的声明）；若移除 `ChatBook`/`ChatClient`/`ScreenPlanner`/`providers.json` 时，需同步清理或更新 `checks/` 下对应测试，确保所有留存代码与测试干净一致。

### 3.2 实时 SSE 长连接与双通知通道（`StudyRemote.java`、`CloudStreamService.java`、`CloudJob.java`、`AndroidManifest.xml`）

- **`StudyRemote.java` 新增 SSE 订阅与超时适配**：
  - 新增 `streamEvents(String origin, String token, long sinceSeq, EventListener listener)`（`GET <origin>/api/events?since=<seq>`，携带 `Authorization: Bearer <token>` 与 `Accept: text/event-stream`），逐行解析 SSE `id:`、`event:`、`data:` 与 `: ping` 心跳，支持可靠中断与关闭。
  - `request()` 的读超时对 `chat`、`decision`（含拒绝性格回应）、`screen_step` 均给予充足超时（如 90s–120s），避免多模态看屏推理误判超时；兼容 `screen_step` 响应体积与字段。
- **双通知通道（类微信体验，不依赖外网代理）**：
  - **通道 1（保活在线通道）**：`cloud_online_v3`，名称 `在线状态（可折叠隐藏图标）`，`NotificationManager.IMPORTANCE_MIN`，静默无声音无震动，仅用于前台服务防 ColorOS 冻结，文案简洁（如「Lunacia · 实时陪伴在线」）。
  - **通道 2（消息与申请通道）**：`cloud_messages_v3`，名称 `她的消息与申请`，`NotificationManager.IMPORTANCE_HIGH`，正常弹窗提醒；收到新的助手/主动消息或新的 `pending` 手机操控申请时弹出通知，点击直达 `MainActivity` 聊天界面（携带对应动作/打开聊天）。
- **后台实时连接服务（`CloudStreamService.java`）**：
  - 在 `AndroidManifest.xml` 中声明 `FOREGROUND_SERVICE` 与 `FOREGROUND_SERVICE_REMOTE_MESSAGING` 权限，并注册 `CloudStreamService`（`android:exported="false"`，`android:foregroundServiceType="remoteMessaging"`）。
  - 开启「后台实时连接与消息提醒」时启动前台服务维持 SSE 长连接（断线指数退避重连：2s → 5s → 15s → 30s，收到帧即重置）；在系统阻止后台启动前台服务时捕获异常优雅降级，并保留 `CloudJob` 作为 15 分钟兜底保活。
  - 收到 SSE `message` / `request` / `screen` / `state` 事件时：
    - 若 App 在前台，实时回调 `CloudController` 触发静默 `sync` 刷新界面；
    - 若 App 在后台且未处于免打扰（`!quiet`），拉取 `sync` 比对游标 `seen`，发现新的助手消息或待确认手机申请时通过通道 2 发弹窗通知并更新 `seen`。
  - 即使未开启后台常驻，只要 App 在前台打开并已连接云端，也在前台维持轻量 SSE 监听，确保聊天与申请实时刷新。

### 3.3 纯执行体 `ScreenTaskService.java` + 顶部轻悬浮气泡

- **彻底移除本地模型推理**：`ScreenTaskService` 不再读取本地模型密钥或直连任何第三方 LLM；所有看屏判断完全由云端 `POST /api`（`screen_start` / `screen_step` / `screen_stop`）完成。
- **启动流程**：
  - `CloudController` 在用户点「同意」后（无需再次校验本地视觉模型）：
    1. 检查 Android 14+ 及 `ScreenTaskService.connected()`（未连接时给出明确提示并可一键跳无障碍设置）；
    2. 调用云端 `op: "screen_start"`（带 `requestId` 与 `approve: true`），获取 `sessionId`、目标 `goal` 与可选 `target`；
    3. 调用 `ScreenTaskService.beginCloud(context, origin, token, sessionId, goal, target, completionCallback)` 启动执行循环。
  - 若 `target` 或 `goal` 能解析出明确初始应用，可先启动该应用（或若留空则回到桌面 / 保持当前界面让云端看图决定 `open_app`）。
- **单步云端闭环（`screen_step`）**：
  - 每轮循环：
    1. 通过 `takeScreenshotOfWindow`（失败/受限时自动降级全屏 `takeScreenshot(Display.DEFAULT_DISPLAY, ...)`）截屏，缩放压缩为清晰适中的 JPEG（例如长边 ≤1080px、质量 70，严格远小于 4MB）并 Base64 编码；同时调用 `ScreenWindow.inspect` 采集当前包名、应用名、屏幕宽高与精简控件列表（`nodes`，保留 `edit`/`scroll`/`click`，**无任何隐私词或 App 黑名单拦截**）。
    2. 发送 `op: "screen_step"`（携带 `sessionId`、`image: {mime:"image/jpeg", data}`、`pkg`、`appLabel`、`nodes`、`screen`、`lastActionResult` 以及如有用户回复时的 `userReply` / `confirmed`）。
    3. 按云端返回 `decision` 处理：
       - **`act`**：更新右上角状态胶囊（`Lunacia N/30 · caption`），执行 `action`（支持全部 9 种：`open_app` / `click` / `tap` / `input` / `scroll_forward` / `scroll_backward` / `back` / `home` / `wait`），记录 `lastActionResult`，等待界面稳定后进入下一轮。
       - **`ask`**：暂停循环，展开 **顶部轻悬浮气泡卡片**（基于无障碍服务自带 `TYPE_ACCESSIBILITY_OVERLAY`，无需额外悬浮窗权限），展示她的 `caption` 问题、文本输入框与按钮 **「发送回复」 / 「继续」 / 「结束操控」**。展开输入时临时去掉 `FLAG_NOT_FOCUSABLE` 允许打字，提交后立即恢复 `FLAG_NOT_FOCUSABLE` 收起卡片并用 `userReply` 继续下一轮 `screen_step`。
       - **`confirm`**：暂停循环，展开 **顶部轻悬浮气泡卡片**，醒目标注确认类别（`send_message` →「确认发送消息」；`payment` →「确认付款 / 转账」），展示她的 `caption` 详情、可选附言输入框与按钮 **「确认执行」**（`confirmed: true`）/ **「拒绝这步」**（`confirmed: false` + 可选 `userReply`，不杀会话，交给云端大脑调整）。
       - **`done`**：收起悬浮窗，回调 `CloudController` 触发同步（聊天里立刻出现她的回复与结果），弹出简短 Toast 提示。
- **随时急停与异常收尾**：
  - 右上角常驻紧凑 **「停止」** 按钮；用户点击停止、收到息屏广播、服务断开、或从 Lunacia 聊天页点「停止操控」时，均立即收起悬浮窗并在后台向云端发送 `op: "screen_stop"`（带 `sessionId` 与 `reason`），确保云端会话及时结束、绝不挂死。

### 3.4 第 2 步验收标准

1. **构建与签名**：使用本地工具链执行 `build-local.ps1`（常规版）与 `build-local.ps1 -Preview`（体验版），均 0 警告报错地生成并验签 `Lunacia-3.0.apk` 与 `Lunacia-3.0-preview.apk`（`versionCode=4`, `versionName=3.0.0`，应用名分别为「Lunacia」和「Lunacia 体验版」）。
2. **语法与单元测试**：
   - `node --check app/src/main/assets/app.js` 通过；
   - 更新并跑通 `checks/` 下的 JVM 单元测试（如 `StudyRemoteTest` 覆盖 SSE 解析与 `screen_step` 协议、`ScreenGuardTest`、`BookReaderTest` 等，确保全部编译并通过）；
   - 更新 `checks/ui.cjs` 覆盖纯云端 3.0 UI（直进连接/聊天、无本地模型入口、聊天内嵌申请卡片、1 步同意、拒绝弹窗可选理由、无障碍状态与设置页、动态/读书/日记、暗黑/紧凑屏无溢出），并通过语法检查（若本机可运行 Edge/Playwright 则直接跑通）。
3. **代码边界**：不得回退第 1 步 `cloud/` 的改动与 38 项通过的云端测试。

