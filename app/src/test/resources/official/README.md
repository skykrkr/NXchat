# 导出包样本（合成）

`OfficialArchiveImportTest` 用的条目，结构按归档格式（`export_format_version` 3，
与开源 chat-demo 的导出格式一致）构造，全部为合成数据。

## 覆盖了什么（就是被测的东西）

- ZIP 条目集合与顺序：`manifest.json` → `user.json` → 全部 `chat_sessions/{id}.json`
  → `chat_session_index.json` → `chat_sessions/{id}_files/*`；
- `manifest.json` 内容：`{"export_format_version":3}`；
- 所有字段名、字段集合、必填/可选、取值域（角色、消息状态、片段 `type`、
  `TIP`/`CONTENT_RISK` 的 `style`、`TOOL_*` 的 `status`）；
- 片段类型：`REQUEST` / `RESPONSE` / `TEMPLATE_RESPONSE` / `THINK` /
  `CONTENT_RISK` / `TOOL_SEARCH` / `TOOL_OPEN` / `TOOL_FIND` / `TOOL_IMAGE_SEARCH` / `FILE`；
- 本端不建模但格式里可选出现的键：`stage_id`、`site_icon`；
- 时间格式两种写法：3 位毫秒（`...T02:31:36.123Z`）与不带小数秒（`...T02:31:36Z`）；
- 消息树形状：带分支（`current_message_id` 指向的分支与一条被放弃的分支）；
- `accumulated_token_usage` 每条消息都有（读取端把它当必填）；
- `user.json` 的账号字段形状（`user_id` / `email` / `mobile` / `oauth_profiles`）。

## 合成方式

- 全部正文、标题、思考、模板、URL、站点名、检索词使用「…占位」形式的假文本；
- 会话 ID 使用固定占位 UUID（`1111…` / `2222…`），文件 ID 使用 `aaaa…` / `bbbb…`；
- 账号字段的取值使用 `placeholder@example.invalid`、`+00 000 0000 0000` 一类假值，
  字段名保持原样——被测的行为正是「读到 `user.json` 就跳过，不写库」；
- 图片使用 1×1 的透明 PNG（70 字节），只用于验证「条目被识别、字节原样落盘」；
  因为仓库 `.gitignore` 排除了 `*.png`，这张图的字节以 base64 文本存放
  （`chat_sessions/…_files/…placeholder.png.b64`），由测试解码成原始 PNG 写进归档。

本目录不含任何真实用户内容、文件 ID 或账号信息。
