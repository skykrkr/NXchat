# 常见问题

## NXchat 是 DeepSeek 官方 App 吗？

不是。NXchat 是个人开发的非官方第三方客户端，与 DeepSeek 无隶属关系，也未获其背书或支持。界面与交互体验参照 DeepSeek 官方 App 复刻，部分实现移植自 DeepSeek 的开源项目 chat-demo（MIT 许可）。

## 支持其他 AI 或模型吗？

不支持。NXchat 只使用 DeepSeek 开放 API，不接入其他 AI 服务商或模型。目前仅支持 `deepseek-flash`；`deepseek-v4-pro` 暂未开放。

## 需要 API Key 吗？怎么收费？

需要。请在「设置 → 数据管理」中填入你自己的 DeepSeek API Key（接口密钥），可点「校验」确认可用。模型调用产生的费用由 DeepSeek 按其官方计费规则向你的账号收取；NXchat 不经手、不代收任何费用，应用本身也不收取费用。NXchat 以 MIT 许可开源。

## 聊天记录存在哪里？会不会上传？

聊天记录、设置与本地附件都保存在你的设备上（应用私有存储），不会上传到本项目运营的服务器（本项目没有服务器）。发送消息、上传附件、语音输入与朗读时，应用会用你的 API Key 直接请求 DeepSeek 开放 API，所需内容会发送给 DeepSeek，受 DeepSeek 的隐私政策约束；显示搜索来源的站点图标与回答中的远程图片时，应用会从对应域名加载图片资源（不携带 API Key）。卸载应用或在系统设置中清除应用数据会丢失本地记录，建议先在「设置 → 数据管理 → 导出所有历史对话」备份。

## NXchat 和 DeepSeek 官方 App、chat-demo 是什么关系？

体验和界面参照 DeepSeek 官方 App 复刻，但 NXchat 是非官方项目，与 DeepSeek 无隶属关系，也未获其背书或支持。部分实现（消息树、事件流解码、接口客户端、设计令牌、地区数据等）以及部分图标与短文案移植自 DeepSeek 开源项目 [chat-demo](https://github.com/deepseek-ai/chat-demo)（MIT 许可，`Copyright (c) 2026 DeepSeek`），署名与许可全文见 [THIRD-PARTY-NOTICES.md](../THIRD-PARTY-NOTICES.md)。本项目不含 DeepSeek 官方 App 的图标、字标、截图、字体等私有素材。

## 能导入官方 App 导出的对话吗？

可以。NXchat 兼容导入官方 App 与 chat-demo 导出的归档 ZIP（`export_format_version` 3），也能导出相同格式的归档用于备份。注意：导入会覆盖当前全部本地对话和附件，导入前请先导出备份；导出的归档包含全部历史对话与本地图片原件，其他附件只保留文件信息，不包含 API Key。

## 为什么没有 deepseek-v4-pro？

当前版本仅启用 `deepseek-flash`，`deepseek-v4-pro` 暂未开放。后续是否支持将视模型开放情况与服务端兼容性而定。

## 文档附件能预览吗？

文档附件只显示文件卡（文件名与大小），不提供预览或下载；只有图片可以点开全屏查看、缩放。文档卡片的交互与 DeepSeek 官方 App 的行为一致。
