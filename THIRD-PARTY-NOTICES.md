# 第三方许可与署名（THIRD-PARTY-NOTICES）

本项目（包名 `com.namezx.nxchat`）以 MIT 许可发布，条文见 [`LICENSE`](LICENSE)。本文件列出发行物里用到的全部第三方作品、各自的许可与版权声明，分发时与 `LICENSE` 一并附带。

- **覆盖范围**：应用运行时依赖与测试依赖，即 `app/build.gradle.kts` 依赖块里声明的全部依赖坐标（含测试依赖，见下表）。
- **不覆盖**：Gradle 插件与构建期工具（Android Gradle Plugin、Kotlin 编译插件、Compose 编译插件、KSP）只在本机构建时运行，不进入 APK。
- **传递依赖**：未逐条列举。已核到的传递依赖（okio、kotlin-stdlib、androidx.annotation / collection / lifecycle-core 等）均按 Apache-2.0 发布。
- **核实方式**：依赖许可信息取自本地 Gradle 缓存的构件 POM（`<licenses>` 段）；jar/aar 内附的 `LICENSE` / `NOTICE` 一并记录。核实日期 2026-12-11。

## 一、DeepSeek chat-demo（官方开源前端）

| 项 | 内容 |
|---|---|
| 项目名 | chat-demo |
| 上游仓库 | <https://github.com/deepseek-ai/chat-demo> |
| 参考版本 | v0.1.2（上游 commit `429af5a`；按 `src/` 157 个文件哈希比对确定，`theme.css` 在 v0.1.2 与 v0.1.4 内容相同）；图标与聊天文案对照 v0.1.4（commit `cdf9617`） |
| 许可证 | MIT |
| 版权声明 | **Copyright (c) 2026 DeepSeek** |

### 1.1 我们用了它的什么

| 我们的文件 | 上游文件 | 程度 |
|---|---|---|
| `app/src/main/java/com/namezx/nxchat/data/MessageTree.kt` | `src/services/chat/branches.ts`（117 行、5 个函数） | 逐条移植（全文件对应；这组函数也被数据层的实体与视图模型共用） |
| `app/src/main/java/com/namezx/nxchat/net/Sse.kt` | `src/services/api/sse.ts` | 移植（事件流状态机结构一致；两处文件头注释同义，均只引 WHATWG 事件流规范，未点名上游文件名） |
| `app/src/main/java/com/namezx/nxchat/net/MessageEvent.kt` | `src/services/api/parseEvent.ts` | 移植（事件解析的各类分支逐条对应） |
| `app/src/main/java/com/namezx/nxchat/net/ApiClient.kt` | `src/services/api/client.ts` | 移植（请求发送、错误分档、流式读取三段对应） |
| `app/src/main/java/com/namezx/nxchat/ui/theme/Tokens.kt` | `src/app/theme.css` | 设计令牌直接照搬（尺寸、字号、时长、圆角；全文件对应） |
| `app/src/main/java/com/namezx/nxchat/data/Prefs.kt` | `src/services/locationData.ts`、`src/services/location.ts`、`src/services/settings.ts` | 地区数据**逐字复制**（249 个国家/地区代码、34 个省级行政区），语言与设置项取值移植 |
| `app/src/main/java/com/namezx/nxchat/net/Api.kt` | `src/services/api/types.ts`、`src/services/chat/reply.ts`、`src/services/chat/latestReminder.ts`、`src/utils/format.ts` | 移植（请求/响应 DTO 与「最新提醒」） |
| `app/src/main/java/com/namezx/nxchat/net/ApiErrors.kt` | `src/services/api/errors.ts`、`src/services/api/client.ts` | 移植（错误分类与重试判定） |
| `app/src/main/java/com/namezx/nxchat/net/FilesApi.kt` | `src/services/api/client.ts`、`src/services/attachments.ts`、`src/services/api/types.ts` | 移植（上传用途判定、扩展名表、错误分档） |
| `net/SpeechApi.kt`、`net/TtsApi.kt`、`net/AudioRecorder.kt`、`net/WavEncoder.kt`、`net/TtsReader.kt` | `src/services/api/speech.ts`、`src/services/speech/recorder.ts`、`src/services/speech/readAloud.ts` | 移植（ASR/TTS 端点、采样参数、断句与播放策略） |
| `app/src/main/java/com/namezx/nxchat/net/ToolBlocks.kt` | `src/services/api/types.ts` | 移植（工具名、动作、搜索结果字段） |
| `app/src/main/java/com/namezx/nxchat/data/ChatRepository.kt` | `src/services/chat/search.ts` | 移植（24 字上下文、标题参与搜索） |
| `data/archive/ArchiveFormat.kt`、`ArchiveImporter.kt`、`ArchiveExporter.kt`、`ToolTrace.kt`、`data/db/ReplyOutcome.kt` | `src/services/chat/history/toLocal.ts`、`toArchive.ts`、`format.ts`、`paths.ts`、`schema.ts`、`src/services/api/types.ts` | 移植（归档 schema v3、工具片段映射、token 求和口径） |
| `ui/settings/SettingsPrompts.kt`、`ui/settings/SettingsDialog.kt` | `src/services/chat/store.ts` | 参照（系统提示词与工具声明顺序） |
| `markdown/`、`ui/components/Markdown*.kt` | `src/services/markdown/*`、`src/components/markdown/*` | 参照行为，解析器自写 |
| `ui/components/ToolRowIcons.kt`、`ui/components/Glyphs.kt`、`ui/chat/InputBar.kt`（图标部分） | `src/components/base/icons.tsx` | 图标路径数据按 MIT 许可移植（`IconSearchOutline16`、`IconSearchWarningOutline16`、`IconBrowseOutline16`、`IconBrowseWarningOutline16`、`IconMenuOutline20`、`IconMicOutline16`、`IconSendOutline16`；只做 Compose ImageVector 适配） |

上游原文里 `LICENSE` 的版权行为 `Copyright (c) 2026 DeepSeek`，与上表互相印证；该版权声明与下方 MIT 全文按 MIT 要求随分发一并保留。

### 1.2 MIT 许可全文

```
MIT License

Copyright (c) 2026 DeepSeek

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.
```

## 二、其他第三方依赖

| # | 依赖坐标 | 许可证 | 我们用它的什么 | 本地核实 |
|---|---|---|---|---|
| 2 | `androidx.core:core-ktx:1.13.1` | Apache-2.0 | Android 基础 API 的 Kotlin 扩展 | 是（POM） |
| 3 | `androidx.activity:activity-compose:1.9.2` | Apache-2.0 | 单 Activity + Compose 入口（`MainActivity`、`App`） | 是（POM） |
| 4 | `androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6` | Apache-2.0 | ViewModel 与 Compose 绑定（`ChatViewModel`） | 是（POM） |
| 5 | `androidx.compose.ui:ui:1.7.2` | Apache-2.0 | Compose UI 基础（布局、绘制、输入、选中） | 是（POM） |
| 6 | `androidx.compose.ui:ui-tooling-preview:1.7.2` | Apache-2.0 | 界面预览注解 | 是（POM） |
| 7 | `androidx.compose.ui:ui-tooling:1.7.2` | Apache-2.0 | 仅 `debug` 包内附的调试工具，不进正式包 | 是（POM） |
| 8 | `androidx.compose.material3:material3:1.3.0` | Apache-2.0 | 界面控件与主题（弹窗、抽屉、输入框） | 是（POM） |
| 9 | `androidx.compose.material:material-icons-extended:1.7.2` | Apache-2.0 | 界面图标 | 是（POM） |
| 10 | `org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3` | Apache-2.0 | JSON 序列化（接口报文、归档、数据库字段） | 是（POM） |
| 11 | `com.squareup.okhttp3:okhttp:4.12.0` | Apache-2.0 | HTTP 请求与流式事件流读取 | 是（POM；jar 内含 `okhttp3/internal/publicsuffix/NOTICE`） |
| 12 | `io.coil-kt:coil-compose:2.7.0` | Apache-2.0 | 图片加载与缓存 | 是（POM） |
| 13 | `androidx.room:room-runtime:2.6.1` | Apache-2.0 | 本地数据库运行时 | 是（POM） |
| 14 | `androidx.room:room-ktx:2.6.1` | Apache-2.0 | 本地数据库的 Kotlin 协程扩展 | 是（POM） |
| 15 | `androidx.room:room-compiler:2.6.1` | Apache-2.0 | 编译期代码生成（KSP）；另按 POM 声明捆绑 ANTLR，采用 BSD 许可 | 是（POM；jar 内含 `NOTICE.txt`） |
| 16 | `junit:junit:4.13.2` | **Eclipse Public License 1.0** | 仅单元测试使用，**不进入 APK** | 是（POM） |
| 17 | `androidx.compose:compose-bom:2024.09.02` | Apache-2.0 | 只对齐 Compose 各组件的版本号，本身不含可执行代码 | 是（POM） |
| 18 | `org.xerial:sqlite-jdbc:3.46.1.3` | Apache-2.0 | 仅单元测试使用（JVM SQLite 语义/迁移测试），不进入 APK | 是（POM） |

### 2.1 依赖中随附的 NOTICE

| 来源 | 内容 | 许可 |
|---|---|---|
| `okhttp-4.12.0.jar` 的 `okhttp3/internal/publicsuffix/NOTICE` | `publicsuffixes.gz` 由 Public Suffix List 编译而来（<https://publicsuffix.org/list/public_suffix_list.dat>） | Mozilla Public License 2.0 |
| `room-compiler-2.6.1.jar` 的 `NOTICE.txt` | 捆绑 Apache Commons Codec 1.10（Apache-2.0）等第三方声明 | 见该文件原文 |

## 三、说明

- **chat-demo 移植范围的确定方式**：移植范围按参考版本 v0.1.2（上游 commit `429af5a`）的 `src/` 目录 157 个文件哈希比对确定（上游最新是 v0.1.4 `cdf9617`；`theme.css` 在两版之间内容相同）。图标路径逐项回查 v0.1.4 的 `src/components/base/icons.tsx`，同名函数存在；1.1 节其余上游文件路径以 v0.1.2 为参考。
- **`net/Sse.kt` 的移植判定**：该文件头只引用了 WHATWG 事件流规范，没有点名上游文件 `sse.ts`。移植结论来自结构性比对（事件流状态机、`processLine`/`dispatch` 分层一致），不是文件内的自述。
- **依赖的许可证**：第 2–18 项均取自本地构建缓存里构件 POM 的 `<licenses>` 段，并记录 jar/aar 内附的 `LICENSE` / `NOTICE`；无一项依赖上游仓库的声明推测。

## 四、维护

新增或升级依赖、或再移植上游文件时，在同一次改动里同步更新本文件对应条目；若上游版本升级导致 `LICENSE` 文本或版权行变化，一并替换 1.2 节的全文。第三方许可全文集中放在本文件与 `LICENSE` 里，不另建目录。

## 附录：Apache License 2.0 全文

以下为 Apache License 2.0 官方文本（来源 <https://www.apache.org/licenses/LICENSE-2.0.txt>，2026-12-11 获取）。

```text
                                 Apache License
                           Version 2.0, January 2004
                        http://www.apache.org/licenses/

   TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION

   1. Definitions.

      "License" shall mean the terms and conditions for use, reproduction,
      and distribution as defined by Sections 1 through 9 of this document.

      "Licensor" shall mean the copyright owner or entity authorized by
      the copyright owner that is granting the License.

      "Legal Entity" shall mean the union of the acting entity and all
      other entities that control, are controlled by, or are under common
      control with that entity. For the purposes of this definition,
      "control" means (i) the power, direct or indirect, to cause the
      direction or management of such entity, whether by contract or
      otherwise, or (ii) ownership of fifty percent (50%) or more of the
      outstanding shares, or (iii) beneficial ownership of such entity.

      "You" (or "Your") shall mean an individual or Legal Entity
      exercising permissions granted by this License.

      "Source" form shall mean the preferred form for making modifications,
      including but not limited to software source code, documentation
      source, and configuration files.

      "Object" form shall mean any form resulting from mechanical
      transformation or translation of a Source form, including but
      not limited to compiled object code, generated documentation,
      and conversions to other media types.

      "Work" shall mean the work of authorship, whether in Source or
      Object form, made available under the License, as indicated by a
      copyright notice that is included in or attached to the work
      (an example is provided in the Appendix below).

      "Derivative Works" shall mean any work, whether in Source or Object
      form, that is based on (or derived from) the Work and for which the
      editorial revisions, annotations, elaborations, or other modifications
      represent, as a whole, an original work of authorship. For the purposes
      of this License, Derivative Works shall not include works that remain
      separable from, or merely link (or bind by name) to the interfaces of,
      the Work and Derivative Works thereof.

      "Contribution" shall mean any work of authorship, including
      the original version of the Work and any modifications or additions
      to that Work or Derivative Works thereof, that is intentionally
      submitted to Licensor for inclusion in the Work by the copyright owner
      or by an individual or Legal Entity authorized to submit on behalf of
      the copyright owner. For the purposes of this definition, "submitted"
      means any form of electronic, verbal, or written communication sent
      to the Licensor or its representatives, including but not limited to
      communication on electronic mailing lists, source code control systems,
      and issue tracking systems that are managed by, or on behalf of, the
      Licensor for the purpose of discussing and improving the Work, but
      excluding communication that is conspicuously marked or otherwise
      designated in writing by the copyright owner as "Not a Contribution."

      "Contributor" shall mean Licensor and any individual or Legal Entity
      on behalf of whom a Contribution has been received by Licensor and
      subsequently incorporated within the Work.

   2. Grant of Copyright License. Subject to the terms and conditions of
      this License, each Contributor hereby grants to You a perpetual,
      worldwide, non-exclusive, no-charge, royalty-free, irrevocable
      copyright license to reproduce, prepare Derivative Works of,
      publicly display, publicly perform, sublicense, and distribute the
      Work and such Derivative Works in Source or Object form.

   3. Grant of Patent License. Subject to the terms and conditions of
      this License, each Contributor hereby grants to You a perpetual,
      worldwide, non-exclusive, no-charge, royalty-free, irrevocable
      (except as stated in this section) patent license to make, have made,
      use, offer to sell, sell, import, and otherwise transfer the Work,
      where such license applies only to those patent claims licensable
      by such Contributor that are necessarily infringed by their
      Contribution(s) alone or by combination of their Contribution(s)
      with the Work to which such Contribution(s) was submitted. If You
      institute patent litigation against any entity (including a
      cross-claim or counterclaim in a lawsuit) alleging that the Work
      or a Contribution incorporated within the Work constitutes direct
      or contributory patent infringement, then any patent licenses
      granted to You under this License for that Work shall terminate
      as of the date such litigation is filed.

   4. Redistribution. You may reproduce and distribute copies of the
      Work or Derivative Works thereof in any medium, with or without
      modifications, and in Source or Object form, provided that You
      meet the following conditions:

      (a) You must give any other recipients of the Work or
          Derivative Works a copy of this License; and

      (b) You must cause any modified files to carry prominent notices
          stating that You changed the files; and

      (c) You must retain, in the Source form of any Derivative Works
          that You distribute, all copyright, patent, trademark, and
          attribution notices from the Source form of the Work,
          excluding those notices that do not pertain to any part of
          the Derivative Works; and

      (d) If the Work includes a "NOTICE" text file as part of its
          distribution, then any Derivative Works that You distribute must
          include a readable copy of the attribution notices contained
          within such NOTICE file, excluding those notices that do not
          pertain to any part of the Derivative Works, in at least one
          of the following places: within a NOTICE text file distributed
          as part of the Derivative Works; within the Source form or
          documentation, if provided along with the Derivative Works; or,
          within a display generated by the Derivative Works, if and
          wherever such third-party notices normally appear. The contents
          of the NOTICE file are for informational purposes only and
          do not modify the License. You may add Your own attribution
          notices within Derivative Works that You distribute, alongside
          or as an addendum to the NOTICE text from the Work, provided
          that such additional attribution notices cannot be construed
          as modifying the License.

      You may add Your own copyright statement to Your modifications and
      may provide additional or different license terms and conditions
      for use, reproduction, or distribution of Your modifications, or
      for any such Derivative Works as a whole, provided Your use,
      reproduction, and distribution of the Work otherwise complies with
      the conditions stated in this License.

   5. Submission of Contributions. Unless You explicitly state otherwise,
      any Contribution intentionally submitted for inclusion in the Work
      by You to the Licensor shall be under the terms and conditions of
      this License, without any additional terms or conditions.
      Notwithstanding the above, nothing herein shall supersede or modify
      the terms of any separate license agreement you may have executed
      with Licensor regarding such Contributions.

   6. Trademarks. This License does not grant permission to use the trade
      names, trademarks, service marks, or product names of the Licensor,
      except as required for reasonable and customary use in describing the
      origin of the Work and reproducing the content of the NOTICE file.

   7. Disclaimer of Warranty. Unless required by applicable law or
      agreed to in writing, Licensor provides the Work (and each
      Contributor provides its Contributions) on an "AS IS" BASIS,
      WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or
      implied, including, without limitation, any warranties or conditions
      of TITLE, NON-INFRINGEMENT, MERCHANTABILITY, or FITNESS FOR A
      PARTICULAR PURPOSE. You are solely responsible for determining the
      appropriateness of using or redistributing the Work and assume any
      risks associated with Your exercise of permissions under this License.

   8. Limitation of Liability. In no event and under no legal theory,
      whether in tort (including negligence), contract, or otherwise,
      unless required by applicable law (such as deliberate and grossly
      negligent acts) or agreed to in writing, shall any Contributor be
      liable to You for damages, including any direct, indirect, special,
      incidental, or consequential damages of any character arising as a
      result of this License or out of the use or inability to use the
      Work (including but not limited to damages for loss of goodwill,
      work stoppage, computer failure or malfunction, or any and all
      other commercial damages or losses), even if such Contributor
      has been advised of the possibility of such damages.

   9. Accepting Warranty or Additional Liability. While redistributing
      the Work or Derivative Works thereof, You may choose to offer,
      and charge a fee for, acceptance of support, warranty, indemnity,
      or other liability obligations and/or rights consistent with this
      License. However, in accepting such obligations, You may act only
      on Your own behalf and on Your sole responsibility, not on behalf
      of any other Contributor, and only if You agree to indemnify,
      defend, and hold each Contributor harmless for any liability
      incurred by, or claims asserted against, such Contributor by reason
      of your accepting any such warranty or additional liability.

   END OF TERMS AND CONDITIONS

   APPENDIX: How to apply the Apache License to your work.

      To apply the Apache License to your work, attach the following
      boilerplate notice, with the fields enclosed by brackets "[]"
      replaced with your own identifying information. (Don't include
      the brackets!)  The text should be enclosed in the appropriate
      comment syntax for the file format. We also recommend that a
      file or class name and description of purpose be included on the
      same "printed page" as the copyright notice for easier
      identification within third-party archives.

   Copyright [yyyy] [name of copyright owner]

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License.
```

