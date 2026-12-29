# Lunacia · 轻言 2.0

这是 Android 客户端、单人云端伙伴服务和网页管理台的完整源码。安装 APK 可使用本地直连聊天。自主活动和跨时间记忆需要部署 cloud 目录中的服务。服务器由你控制，软件内没有内置公共账号。

[从买服务器到手机连接](docs/deploy-ubuntu.md) · [云端功能与运维](cloud/README.md) · [管理台预览](docs/admin.png) · [手机对话预览](docs/chat.png)

首次上云建议从 Ubuntu 24.04 LTS、2 核 4 GB 的轻量服务器起步。跟着 [中文部署教程](docs/deploy-ubuntu.md) 配好域名、HTTPS、模型和备份。也可以下载 [离线命令助手](docs/deploy-helper.html)，用浏览器打开，输入公网 IP 和域名即可生成对应命令。

想先了解动机如何变化，可以下载并用浏览器打开 [离线动机模拟器](docs/motives.html)。它在本机计算，无需 API Key。预览图使用模拟数据。

## 使用两个模式

- **手机直连** 沿用原有的聊天方式。安装 Qingyan-2.0.apk，选择 DeepSeek、通义千问、Kimi、豆包、智谱 GLM、OpenAI、Claude、Gemini、硅基流动或自定义兼容接口，填入对应服务的 API Key 和已开通的模型 ID。费用由服务商按实际调用结算。
- **云端伙伴** 在首页点「云端伙伴」，填入你自托管的 HTTPS 域名与设备令牌。使用云端独立配置的模型。手机能看到消息、动态、日记入口和操作申请，密钥、管理权限和未分享的日记正文不会通过设备接口返回。
- **管理台** 用浏览器打开自己的域名下的 /admin/，输入管理令牌。支持动机控制、人格、私有记录、开关、预算、急停。首次在电脑本机测试无需公网，详见 [部署、接入与运维说明](cloud/README.md)。

## 这版可以做什么

- 由十项动机、时间、已完成活动和模型反馈共同选择任务，允许休息。基础资料都可以留空。支持间歇唤醒、原创短文、随机联想、愿望接续、日记、模拟梦境、读书和检索。
- 手机只在原生授权后执行一次受限操作。支持打开指定应用、搜索关键词、进入闹钟界面。没有申请无障碍或屏幕录制权限，不支持后台自由点击其他应用、代发消息或支付。过期和撤销只能阻止未执行的操作。
- 安卓通知为可选的周期同步，不保证即时到达。主动来信和操作申请均可在管理台关闭。手机通知关闭后，云端的运行开关不会随之改变。
- 本轮未实现图像、音乐、视频生成、通用代码执行沙箱、Unity 形象和房间。云端暂时每个实例共用一个伙伴和一套模型。记忆检索使用本地中文双字词和关键词评分，节省向量模型费用。

## 数据与升级

本次提供的 APK 与前一版包名、签名一致，版本码由 1 升至 2。支持 Android 8.0 及以上，需要系统 WebView。应用保留原本的本地直连模式，每家服务最多保留 30 轮，单次发送最多 12 轮上下文，超长文本会进一步裁剪。本机密钥和记录使用 Android Keystore 管理密钥进行加密保存。切换云端不会上传本地模式的历史。卸载会失去本机保存的数据。

## 构建安卓客户端

解压后直接用 Android Studio 打开含 settings.gradle 的目录。环境为 JDK 17、Android SDK 35、Build Tools 35.0.0、Gradle 8.9、Android Gradle Plugin 8.7.3。Gradle 首次同步需要网络。可用以下任一方式构建。

- Android Studio 同步后运行 app，或使用 Windows 命令 `.\gradlew.bat :app:assembleDebug`。调试包位于 `app/build/outputs/apk/debug/`。
- Windows 也可在已有本地 JDK 和 SDK 时使用 `.\build-local.ps1`，由 JAVA_HOME 和 ANDROID_HOME 定位，或传入 `-Jdk`、`-Platform`（含 android.jar 的目录）、`-Tools`（含 aapt2.exe 的目录）。脚本调用 aapt2、javac、D8、zipalign 与 apksigner。生成的 APK、签名文件和密码留在 build-local 目录，请单独妥善保管，勿分享或提交。

随附的个人安装包通过 build-local.ps1 构建并签名，源码不含该签名私钥。自行构建将使用其他签名，无法直接覆盖原签名版本。若需与原应用同时安装，可在 app/build.gradle 中修改 applicationId 后用 Gradle 构建。

## 检查结果及复测

- Android 35 构建、签名 v2/v3 与 ZIP 对齐已核对。345 项 JVM 离线检查覆盖接入、数据隔离、响应解析、读书和授权。手机页面使用独立的 Edge 模拟设备消息端口进行测试。
- 服务器运行过 18 项离线测试，包含模拟一个月的活动。管理台使用真实本机接口和模拟数据做浏览器测试。测试期间没有用真实密钥请求第三方模型，也未进行 Android 真机安装或公网云部署。Docker Compose 文件供部署使用，未在本机实际运行。
- checks/ 内文件不会参与 APK 打包。JDK 17 和 org.json 20240303 可独立运行离线逻辑测试。把测试库放在 checks/json.jar，在根目录用 PowerShell 执行以下命令。

~~~powershell
$src = 'app/src/main/java/cn/qingyan/chat'
$files = (Get-ChildItem checks/*.java).FullName
javac --release 8 -encoding UTF-8 -cp checks/json.jar -d checks/bin "$src/ChatClient.java" "$src/ChatBook.java" "$src/StudyRemote.java" "$src/BookReader.java" "$src/PhoneAction.java" $files
foreach ($test in 'BookTest','ChatClientTest','StudyRemoteTest','BookReaderTest') {
    java -cp 'checks/json.jar;checks/bin' "cn.qingyan.chat.$test" app/src/main/assets/providers.json
}
~~~

手机页面测试使用 Windows Edge、Node.js 和 Playwright Core 1.56.1。在根目录运行 npm install --prefix checks --ignore-scripts playwright-core@1.56.1 后运行 node checks/ui.cjs。服务端测试命令见 cloud/README.md。
