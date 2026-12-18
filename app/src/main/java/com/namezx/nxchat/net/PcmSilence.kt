package com.namezx.nxchat.net

/**
 * 判断一段 16-bit 单声道 PCM 里有没有「声音」。
 *
 * 为什么要这个：录音设备可能被系统静音、被别的应用抢占，或者根本没有输入源
 * （模拟器没接麦克风就是这样）——这时 AudioRecord 依然「初始化成功、按 16kHz 正常返回」，
 * 只是每个采样点都是 0。光看「读到多少字节」判断不出这种情况，界面就只能干等到用户松手，
 * 或者发出一次全是静音的请求让服务端回一句空。
 *
 * 判据取「有没有任何一个非零字节」而不是音量阈值：
 * - 真实环境里的环境噪声就足以让采样点非零，真说话更不可能全是 0；
 * - 阈值法需要标定设备灵敏度，换机型就要重调，反而更容易误判成「没说话」。
 */
internal object PcmSilence {

    /** 这段字节里是否至少有一个非零采样字节。 */
    fun hasSound(bytes: ByteArray, length: Int = bytes.size): Boolean {
        val end = if (length < bytes.size) length else bytes.size
        for (index in 0 until end) {
            if (bytes[index].toInt() != 0) return true
        }
        return false
    }
}
