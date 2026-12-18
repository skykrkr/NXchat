# 更新日志

本项目的变更记录，格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，版本号遵循[语义化版本](https://semver.org/lang/zh-CN/)。

## [0.1.0] - 2026-12-19

首个公开版本（`versionCode` 1）。应用名 **NXchat**，包名 `com.namezx.nxchat`。

### 新增

- Android 原生聊天客户端（Kotlin + Jetpack Compose），对照 DeepSeek 官方 App 体验复刻，后端使用 DeepSeek 开放 API。
- 深色 / 浅色主题（跟随系统或手动切换）、三档字号、流式输出、Markdown（标题、列表、引用、表格、链接等）与带语法高亮的代码块。
- 深度思考开关与思考过程展示（完成后自动收起，可展开查看）。
- 分支与多版本切换、多根会话、修改提问并创建分支。
- 重新生成（页脚刷新按钮单击直接重新生成，旧回答保留为另一版本）与继续生成（对已停止或被截断的回答接着写，支持带图片或文档附件的会话）。
- 智能搜索：调用 DeepSeek 联网搜索工具，展示搜索关键词、阅读网页与来源，正文引用可点开查看来源。
- 语音输入（按住说话）与回答朗读（顶栏自动朗读开关、单条朗读、两种音色）。
- 图片与文档附件：拍照、相册、文件；图片可点开全屏查看、缩放。
- 本地会话库与搜索：按标题与消息内容搜索并定位消息，支持置顶、重命名、删除。
- 归档导入导出：兼容官方 App 与 chat-demo 导出的 ZIP 归档（`export_format_version` 3）；导出写入手机「下载」目录并拉起系统分享。
- 设置：系统提示词、人格提示词、位置信息（手动选择国家 / 地区 / 省 / 市）、语言、朗读音色、安全审核、API Key 填写与校验、数据管理。

### 范围与声明

- 仅支持 DeepSeek 开放 API；不接入其他 AI 模型或服务商。
- 当前仅支持 `deepseek-flash`；`deepseek-v4-pro` 暂未开放。
- 非官方项目，与 DeepSeek 无隶属关系，也未获其背书或支持。
- 部分实现与若干图标、短文案移植自 DeepSeek 开源项目 [chat-demo](https://github.com/deepseek-ai/chat-demo)（MIT 许可，`Copyright (c) 2026 DeepSeek`）；本项目不含 DeepSeek 官方 App 的图标、字标、截图、字体等私有素材。
- 本项目以 MIT 许可发布，`Copyright (c) 2026 namezx`。

### 已知限制

- `deepseek-v4-pro` 暂未开放，当前仅支持 `deepseek-flash`。
- 文档附件不提供预览或下载，仅图片支持全屏查看；文档附件只显示文件卡。
- 导出的归档包含全部历史对话与本地图片原件，其他附件仅保留文件信息，不包含 API Key。
- 导入归档会覆盖当前全部本地对话与附件，导入前请先导出备份。
- 界面与提示文案目前为中文；需要 Android 8.0 及以上。
- 预构建安装包通过 GitHub Releases 提供，也可以按 README 从源码构建。
