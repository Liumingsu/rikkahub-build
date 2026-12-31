package me.rerere.rikkahub.data.voice

/**
 * 进程内麦克风归属约定：实时通话 > 语音唤醒。
 *
 * #129 的通话侧归属契约：控制器 start/stop（含重连、焦点暂停）持有/释放 token，本对象即当前进程内
 * 唯一的通话占麦事实。唤醒侧在真正开麦前必须检查 [canWakeCapture] 并记 WAKE_HANDOFF_*（接线点见 handoff）；
 * 在唤醒侧接线前，它不会改变唤醒行为，只记录归属，因此不能据此声称已阻止唤醒抢麦。
 */
class VoiceMicrophoneHandoff {
    private var callToken: Long? = null

    @Synchronized
    fun acquireCall(token: Long): Boolean {
        val current = callToken
        if (current != null && current != token) return false
        callToken = token
        return true
    }

    @Synchronized
    fun releaseCall(token: Long) {
        if (callToken == token) callToken = null
    }

    @Synchronized
    fun callOwnsMic(): Boolean = callToken != null

    /** 唤醒识别器开麦前必须为 true；通话（含重连、焦点暂停）期间恒为 false。 */
    @Synchronized
    fun canWakeCapture(): Boolean = callToken == null

    @Synchronized
    fun currentCallToken(): Long? = callToken

    companion object {
        val shared: VoiceMicrophoneHandoff = VoiceMicrophoneHandoff()
    }
}
