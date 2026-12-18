package com.namezx.nxchat.net

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * 模拟流式数据源（前端渲染阶段用，不连网）。
 *
 * 目的：在数据层还没接之前，用「一段思考 + 一条很长的回答」校准前端的渲染与滚动：
 * 回答足够长（十几段），可以观察「一屏内跟随、超过一屏停住」的滚动效果。
 * 节奏按流式推送的常见形态模拟：每条增量 1–2 个字，间隔约 12 毫秒。
 * 界面不再额外按字数放行，收到多少显示多少，
 * 所以模拟模式看到的节奏与真实流一致（都是服务端/数据源的推送节奏）。
 */
object MockStream {
    const val THINKING: String = "用户想看的是一段描写山谷晨雾的文字。先确定段落结构：雾起、雾动、雾散、颜色，最后收尾。" +
        "每段之间空一行，方便验证分段渲染；中间放一个代码块，验证等宽字体与自动换行。" +
        "句子要短一些，不要堆砌形容词，节奏稳一点。"

    const val LONG_ANSWER: String = """清晨的山谷还笼着一层薄雾，光线从杉树顶端一层层落下来。

雾气先是贴着地面，随后被第一缕阳光推着往上爬，像有人把一整匹白布慢慢提起。

远处的林线在雾里时隐时现，近处的草叶上挂着水珠，风一过就滚落下去。

等到雾散，山谷里的颜色才真正显出来：深绿、浅绿、带黄边的绿，还有被谁踩出的小路。

如果要在程序里表示这段雾，可以这样写：

```kotlin
data class Fog(val thickness: Float, val lift: Float)

fun liftMorning(fog: Fog, sun: Float): Fog {
    return fog.copy(lift = (sun * 0.6f).coerceIn(0f, fog.thickness))
}
```

第六段：山谷里的溪水从石缝间挤出来，绕过一块长满青苔的石头，再往低处走。水声不大，却能一直跟着人走，像有人在耳边低声说话。

第七段：正午的光最硬，树影缩成圆点落在苔藓上。等到下午，光变软，影子被拉长，整片林子像被人轻轻推了一把，什么都在慢慢移动。

第八段：傍晚的风从山脊上下来，带着凉意和松脂的味道。鸟叫零星，先是远处几声，后来近处也应和，最后一起安静下来。

第九段：夜里能看见星，越高的地方星越多。山谷把天收窄成一线，星星挤在那里闪，看久了会觉得它们离得很近。

第十段：第二天清晨雾又起来了，和前一天几乎一样。山谷不记得昨天来过谁，它只是按自己的节奏，把雾升起、散开、再升起。

第十一段：住在山下的人说，这山谷一年四季都这样，春天的雾薄，夏天的雾重，秋天的雾带着甜味，冬天的雾最冷，扑在脸上像针。

第十二段：最后，山谷会安静下来，只剩下鸟声和水声交替出现。"""

    fun events(answer: String = LONG_ANSWER): Flow<StreamEvent> = flow {
        var t = 0
        while (t < THINKING.length) {
            val step = if (t + 2 <= THINKING.length) 2 else 1
            emit(StreamEvent.Thinking(THINKING.substring(t, t + step)))
            t += step
            delay(12)
        }
        delay(400)

        var index = 0
        while (index < answer.length) {
            val step = if (index + 2 <= answer.length) 2 else 1
            emit(StreamEvent.Text(answer.substring(index, index + step)))
            index += step
            delay(12)
        }
        // 模拟的是「正常说完」的一轮，所以带上 end_turn；真实链路上这个值决定落库状态。
        // 这里写死字符串而不引 data 层的常量：网络层不该反向依赖数据库层。
        emit(StreamEvent.Finished("end_turn"))
    }
}
