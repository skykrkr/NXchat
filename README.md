<p align="left">
  <img src="docs/images/icon.png" alt="NXchat 图标" width="96" height="96">
</p>

# NXchat

复刻 DeepSeek 官方 App 体验的 Android 原生第三方客户端。后端使用 DeepSeek 开放 API，仅支持 DeepSeek，目前仅支持 `deepseek-flash`。

**非官方项目，与 DeepSeek 无隶属关系，也未获其背书或支持。**

![平台](https://img.shields.io/badge/Android-8.0%2B-3DDC84)
![许可](https://img.shields.io/badge/License-MIT-blue.svg)

## 特性

- **原生聊天界面**：Kotlin + Jetpack Compose 编写，对照 DeepSeek 官方 App 体验复刻；深色 / 浅色主题（跟随系统或手动切换）、三档字号、流式输出、思考过程展示（完成后自动收起，可展开查看）。
- **消息渲染**：Markdown（标题、列表、引用、表格、链接等）；代码块带语言标签与语法高亮，可一键复制，超过 15 行可折叠；过长的提问可折叠。
- **分支与版本**：同一提问下可保存多个回答版本并切换；修改提问会创建新分支；修改最早一条提问时形成新的根，可在首条提问下方切换多根会话。
- **重新生成与继续生成**：页脚刷新按钮单击直接重新生成，旧回答保留为另一版本；被停止或被截断的回答可点「继续生成」接着写，支持带图片或文档附件的会话。
- **深度思考与智能搜索**：输入条提供「深度思考」开关；开启「智能搜索」后调用 DeepSeek 联网搜索工具（`deepseek_web_search`），展示搜索关键词、阅读网页与来源，正文引用可点开查看来源。
- **语音**：按住说话进行语音输入（松手识别、上滑取消）；顶栏可开关自动朗读，也可对单条回答点「朗读」，提供两种音色。
- **附件**：通过拍照、相册或文件添加图片与文档；图片可点开全屏查看、缩放。
- **本地会话管理**：侧栏按今天 / 昨天 / 更早分组，支持按标题与消息内容搜索并定位、置顶、重命名、删除。
- **归档导入导出**：导出全部会话为 ZIP（`export_format_version` 3，与官方 App、chat-demo 导出一致），也可导入官方 App 或 chat-demo 导出的归档；导出写入手机「下载」目录并拉起系统分享。
- **设置**：模型（当前仅 `deepseek-flash`）、系统提示词、人格提示词、主题、字号、语言、朗读音色、位置信息（手动选择国家 / 地区 / 省 / 市）、安全审核；数据管理页可填写并校验 API Key、导入、导出、删除所有对话。
- **数据在本地**：无统计上报、无广告；对话、文件与语音请求只发往 DeepSeek 开放 API，展示站点图标与远程图片时会从对应域名加载资源。

## 截图

<p align="center">
  <img src="docs/images/screenshot-home.jpg" alt="新对话" width="30%">
  &nbsp;
  <img src="docs/images/screenshot-chat.jpg" alt="对话与深度思考" width="30%">
  &nbsp;
  <img src="docs/images/screenshot-settings.jpg" alt="设置与关于入口" width="30%">
</p>

<p align="center"><sub>新对话 · 对话与深度思考 · 设置与关于入口</sub></p>

## 安装与构建

预构建安装包见 [GitHub Releases](https://github.com/skykrkr/NXchat/releases)：`NXchat-0.1.0.apk`（Android 8.0 及以上）。下载后请按 Release 说明核对 SHA256 摘要与签名证书指纹。也可以从源码构建；自行构建发布版与校验方法见 [docs/RELEASE.md](docs/RELEASE.md)。

### 环境要求

- JDK 17
- Android SDK：platform `android-35`、build-tools `35.0.0`
- 运行设备：Android 8.0 及以上（API 26）

用环境变量指向 JDK 与 Android SDK：

| 变量 | 指向 |
|---|---|
| `JAVA_HOME` | JDK 17 安装目录 |
| `ANDROID_HOME` | Android SDK 安装目录（其下有 `platform-tools/`、`platforms/`） |

Windows（PowerShell）：

```powershell
$env:JAVA_HOME = '<JDK 17 安装目录>'
$env:ANDROID_HOME = '<Android SDK 安装目录>'
```

macOS / Linux 用 `export JAVA_HOME=...`、`export ANDROID_HOME=...` 设置同名变量即可。

### 构建

仓库自带 Gradle wrapper，不需要预先安装 Gradle；首次构建会下载 Gradle 8.7 与依赖，需要联网。

```bash
./gradlew assembleDebug
```

Windows：

```powershell
.\gradlew.bat assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`

### 安装到设备

连接已开启 USB 调试的 Android 设备后：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.namezx.nxchat/.MainActivity
```

`adb` 位于 `platform-tools/` 下；同时连接多个设备时加 `-s <设备序列号>`。

### 指定 Android SDK

构建时按以下顺序定位 Android SDK，二选一即可：

1. 项目根目录的 `local.properties` 里的 `sdk.dir`；
2. 该文件不存在时，退回环境变量 `ANDROID_HOME`（也兼容旧变量名 `ANDROID_SDK_ROOT`）。

`local.properties` 只对本机有效，已列入 `.gitignore`，不要提交。内容一行：

```properties
sdk.dir=<Android SDK 安装目录>
```

Windows 路径中的反斜杠要写成 `\\`，或全部换成正斜杠。

### 构建注意

- 项目路径不要包含中文等非 ASCII 字符，否则 Android Gradle 插件会拒绝构建；请放在纯 ASCII 路径下（Windows 可以用 `mklink /J` 建立目录联接）。
- 以上是调试构建（debug）的命令。

## 使用

1. **填写 API Key**：首次启动如果还没有 API Key，应用会直接打开设置并落在「数据管理」页。在「输入 API Key 开始使用」处填入自己的 DeepSeek API Key（接口密钥），点「校验」可确认是否可用。Key 只保存在本机。
2. **开始对话**：模型当前仅支持 `deepseek-flash`。输入条左侧的「深度思考」「智能搜索」是当轮开关；「⊕」可选择拍照、相册、文件；输入框为空时右侧是麦克风，有内容时是发送按钮，生成中是停止按钮。
3. **继续与重来**：回答被停止或被截断时，页脚会出现「继续生成」；点页脚刷新按钮可直接重新生成；回答下方可切换版本、复制或朗读。长按消息可复制、选择文本；长按用户提问可「编辑并新建分支」，长按助手回答可「重新生成」。
4. **会话与备份**：侧栏可搜索、重命名、置顶、删除会话。聊天记录、设置和本地附件都保存在本机；卸载应用或清除应用数据会丢失，可在「设置 → 数据管理 → 导出所有历史对话」备份。
5. **需要联网**：应用通过 DeepSeek 开放 API 生成回答、上传文件和处理语音输入 / 朗读。

## 兼容范围与已知限制

- 仅支持 DeepSeek 开放 API；不接入其他 AI 模型或服务商。
- 当前仅支持 `deepseek-flash`；`deepseek-v4-pro` 暂未开放。
- 运行环境为 Android 8.0 及以上；界面与提示文案目前为中文。
- 文档附件只显示文件卡（文件名与大小），不提供预览或下载；仅图片可点开全屏查看。
- 导出的归档包含全部历史对话与本地图片原件，其他附件只保留文件信息，不包含 API Key。
- 导入归档会覆盖当前全部本地对话与附件；导入前请先导出备份。

## 隐私

NXchat 不收集统计与广告数据，也不接入第三方分析服务。会话、设置与附件保存在设备本地（应用私有存储）；你的 DeepSeek API Key 保存在本机应用设置中，不会上传到本项目运营的服务器；对话、文件上传与语音请求仅发往 DeepSeek 开放 API，受 DeepSeek 的隐私政策约束；显示来源站点图标与回答中的远程图片时，应用会向对应域名加载图片资源。详见 [docs/PRIVACY.md](docs/PRIVACY.md)。

## 开源声明与致谢

本应用为个人开发的非官方客户端，部分实现移植自 DeepSeek 开源项目 [chat-demo](https://github.com/deepseek-ai/chat-demo)（MIT 许可，`Copyright (c) 2026 DeepSeek`）。

非官方项目，与 DeepSeek 无隶属关系，也未获其背书或支持。

- **本项目许可**：MIT，`Copyright (c) 2026 namezx`，全文见 [`LICENSE`](LICENSE)。
- **第三方依赖与移植来源**：见 [`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md)。
- **素材来源**：本项目不含 DeepSeek 官方 App 的图标、字标、截图、字体等私有素材；应用图标为项目自有。界面中部分工具行与输入区图标、短文案移植自 MIT 开源的 chat-demo，来源与署名见 [`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md)。

## 文档

- [隐私说明](docs/PRIVACY.md)
- [常见问题](docs/FAQ.md)
- [更新日志](CHANGELOG.md)
- [发布版构建与校验](docs/RELEASE.md)
- [MIT 许可全文](LICENSE)
- [第三方许可与署名](THIRD-PARTY-NOTICES.md)

问题反馈与建议请提交到 [GitHub Issues](https://github.com/skykrkr/NXchat/issues)。
