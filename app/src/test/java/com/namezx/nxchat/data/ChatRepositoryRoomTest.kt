package com.namezx.nxchat.data

import org.junit.Ignore
import org.junit.Test

/**
 * 测什么（暂不执行）：ChatRepository 的「建会话 → 追加用户消息 → 追加助手消息 → 按顺序取回」，
 * 也就是数据层对外的核心契约：顺序号由 Repository 统一分配、读取顺序稳定。
 *
 * 为什么暂时跳过（这是有意的取舍，不是漏写）：
 *  - ChatRepository 在构造函数里用 Room 建库，需要真实的 android.content.Context 与
 *    android.database.sqlite；在 JVM 单测里要跑起来必须引入 Robolectric，
 *    并额外打开 testOptions.unitTests.isIncludeAndroidResources —— 后者是构建配置，
 *    目前测试依赖里还没有补这两项；
 *  - 与数据库无关的纯函数层（树与计划等）已有单测覆盖，优先钉牢这些不会随实现漂移的部分；
 *  - 顺序契约中与数据库无关的那一半（写库合流器）已由 MessageStreamWriterTest 覆盖。
 *
 * 启用条件：补上受测依赖（robolectric + androidx.test:core）并打开 isIncludeAndroidResources 之后，
 * 把本文件改成 Room.inMemoryDatabaseBuilder(context, ChatDb::class.java) 的真实用例：
 *   1. createSession() 返回非空 id，sessionsOnce() 里能查到、来源为 local；
 *   2. addMessage(用户消息) / addMessage(助手消息) 后 messagesOnce() 按 0、1 的 ordinal 顺序返回；
 *   3. 同一 id 再次 addMessage 不改动原 ordinal（不会把它顶到末尾）；
 *   4. messageCountOnce() 与 messagesOnce().size 一致。
 * 上面四条断言即是恢复时应当逐条落实的验收点。
 */
class ChatRepositoryRoomTest {

    @Test
    @Ignore("需要 Robolectric 与 testOptions.isIncludeAndroidResources，启用步骤见文件头")
    fun 建会话_追加用户与助手消息_按顺序取回() {
        // 占位：恢复方式见文件头注释
    }
}
