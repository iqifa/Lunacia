# Lunacia 3.2.4

聊天头像会随她的心情变化。顶部显示当前表情，每条回复保留当时的表情。点头像可以放大查看。九种表情随应用安装，桌面图标保持不变。完整体验需要同时更新 Android 和云端，详见[表情与升级说明](docs/expressions.md)。

<img src="docs/example-expressions.png" alt="同一次聊天里的生气、委屈和开心表情" width="260"> <img src="docs/example-expression-detail.png" alt="点头像查看发消息时的表情" width="260">

[分条发消息与稍后再想](docs/result-chat.md) · [聊天示例](docs/example-result-chat.png)

普通聊天、主动问候和拿到结果后的接话都支持分条发送。伙伴可以决定每条之间停多久，也可以过几分钟结合当时的对话和记忆重新考虑要不要再聊。3.2 手机端即可接收。管理台「自动调度」里可设置每组条数和稍后再想的次数上限。

[3.2 升级与手机工具](docs/native-3.2.md) · [单张照片分享预览](docs/example-native-camera.png)

手电筒、相机、单句语音、音量、电量、媒体、城市和公开通知摘要都由伙伴决定是否申请。你在手机上按次授权。普通聊天也会复用可用的模型连接，开启向量模型后会在服务启动时异步预热。

[先读使用指南和真机验收清单](docs/guide-3.1.md) · [架构、接口和离线测试](docs/architecture-3.1.md)

[记忆工作台与服务器更新步骤](docs/memory-desk.md) · [短期记忆预览](docs/example-desk-window.png) · [工作进度预览](docs/example-desk-work.png)

打开管理台的「记忆工作台」，可以修改对话摘要、她正在做的事以及要持续留意的事项。默认保留 3 份详细摘要，第 4 份写入时，最早的一份会压缩到近期记忆。

从「记忆与记录 → 五层记忆」查看近期对话、长期记忆、核心记忆和她逐渐形成的自我与关系认识。支持本地语义检索、情感与回忆强化、睡眠整理。[升级与使用](docs/memory-layers.md) · [管理台模拟预览](docs/example-memory-layers.png)

管理台新增 [对你的印象](cloud/README.md#对你的印象)。打开「记忆与记录」可以查看她记住的相处细节、原话和时间，确认、修正或删除她的理解。[查看模拟页面](docs/example-impressions.png)

Lunacia 是一个单人使用的云端 AI 伙伴。Android 客户端负责对话、查看动态与日记、接收主动来信和处理操作申请。云端保存记忆、调用模型、安排自主活动。管理台可以调整性格、权限和预算，也可以暂停运行。

[部署指南](docs/deploy-ubuntu.md) · [云端配置与数据说明](cloud/README.md) · [部署命令助手](docs/deploy-helper.html) · [离线动机模拟器](docs/motives.html) · [管理台预览](docs/example-topics.png)

<img src="docs/cloud-setup.png" alt="Lunacia 连接页" width="260"> <img src="docs/chat.png" alt="与自定义名字为小朵的伙伴聊天" width="260">

预览使用模拟数据。伙伴名字可以留空。显示时先用你设置的名字，其次用伙伴自己取的名字，最后才用 Lunacia。

## 连接手机

1. 在自己的服务器配置 [cloud 服务](cloud/README.md)、模型 API 密钥和 HTTPS 域名。只想体验管理台时可以先在电脑上用 `init.py --empty` 初始化空实例。
2. 在浏览器打开 `https://你的域名/admin/`，使用 `ADMIN_TOKEN` 登录。首次运行时自动活动、联网检索、主动来信和手机操作默认关闭。
3. 在 Android 8.0 或以上设备安装 APK，打开 Lunacia，填写 HTTPS 服务器地址和 `DEVICE_TOKEN`，点「保存并连接」。手机地址末尾不要加 `/admin/` 或 `/api`。
4. 先发送一句消息。需要后台来信时，在手机「设置」里开启「后台实时连接与消息提醒」，并在管理台按需开启主动发消息和自动运行。关闭手机提醒后，服务器仍可独立运行。

## 从旧版升级

从 3.0 升级时先读[本版指南](docs/guide-3.1.md)，两端需要配套使用。从 3.0 起只连接云端，已移除在手机上直接选择模型和输入供应商密钥的入口。旧版直连聊天和密钥不会自动迁移到云端，在 3.0 中也没有查看入口。请先用旧版另存需要的内容，避免直接卸载。若先前开过云端提醒，升级后请检查后台连接和通知设置。

| 安装包 | 用途 |
| --- | --- |
| `Lunacia-3.2.4-preview.apk` | 体验版使用 `cn.qingyan.chat.preview`，可以与正式版同时安装，需单独配对。连接同一个云端时共享伙伴和记忆。 |
| `Lunacia-3.2.4.apk` | 正式版沿用 `cn.qingyan.chat`，版本号 3.2.4，版本码 8。覆盖安装要求签名一致。 |

工程保留了旧版包名、密钥别名、通信标识和云端环境变量，方便现有安装继续使用。更新 APK 不会更新云端。请按[云端升级步骤](docs/expressions.md)备份并更新服务。

## 自主活动与权限

- 服务器按时间和十项动机安排唤醒，可以阅读、检索、写日记、做梦、整理记忆、主动发消息或休息。模型可以给出动机变化建议，程序限制幅度，缺少有效建议时按活动规则计算。
- 云端预算是估算值。Gemini 原生搜索的生成调用可能漏计。需要控制开支时请同时设置服务商限额。
- 对话无需无障碍权限。实验性操控需 Android 14 或更高版本，手动选择应用和时长。所选窗口画面与控件会发送至服务器及模型。音频需要另行配置和单次授权。敏感操作交还本人，仍有误判风险，请避开敏感应用。
- 关闭记忆提炼不会停止写入明文角色日志。数据保留和备份请查看 [云端说明](cloud/README.md)。

## 构建与复测

使用 JDK 17、Android SDK 35 和 Build Tools 35.0.0。Android Studio 打开含 `settings.gradle` 的目录，或在 Windows 运行 `.\gradlew.bat :app:assembleDebug`。首次同步 Gradle 需要联网。

也可以设置 `JAVA_HOME` 和 `ANDROID_HOME` 后在 Windows PowerShell 运行以下命令。

```powershell
.\build-local.ps1
.\build-local.ps1 -Preview
```

可用 `-Jdk`、`-Platform` 和 `-Tools` 指定 JDK、含 android.jar 的平台目录和含 aapt2.exe 的工具目录。默认输出到 build-local。首次构建会创建本地签名材料，请私下备份 `local.p12` 和 `local.pass`，不要提交或分享。源码不含私钥，自行生成的新签名不能覆盖其他签名的安装。

- Java 离线测试使用 JDK 17 和 org.json 20240303。将测试库放在 `checks/json.jar` 后运行 `.\checks\run-jvm.ps1`。
- 手机页面模拟测试需要 Node.js 与 Edge。先执行 `npm install --prefix checks --ignore-scripts playwright-core@1.56.1`，再执行 `node checks/ui.cjs`。也可用 `QINGYAN_BROWSER` 指定 Chromium 路径。
- 云端测试在 `cloud` 目录安装 requirements.txt 的依赖后执行 `python -B -m unittest discover -v`。管理台测试在工程根目录执行 `node checks/admin.cjs`，需要上面所列的本地测试依赖。只使用模拟数据和临时数据库。
