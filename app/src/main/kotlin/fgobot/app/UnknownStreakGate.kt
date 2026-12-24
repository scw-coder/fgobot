package fgobot.app

/**
 * 连续 UNKNOWN 帧计数器的状态机，从 [ObserveLoop] 里抽出来做纯逻辑单测——
 * 循环本身依赖 [ScreenCapturer]/线程调度，只有这个计数规则是可以脱离 Android
 * 独立验证的部分。
 *
 * spec §7：连续达到 [limit] 帧识别不出场景，才应该报错。两个细节决定了这不是
 * 一个简单的计数器：
 *
 * 1. 中途只要出现一帧非 UNKNOWN，就说明识别恢复了，必须清零重新累计，不能
 *    继续沿用旧计数——否则会把「偶尔一帧看不清」和「持续 30 帧看不清」混为一谈。
 * 2. 跨过阈值之后，如果继续保持 UNKNOWN，不应该每一帧都重新报错一次（那样会
 *    把 [ObserveLoop.onError] 变成刷屏），而是只在**恰好达到阈值的那一帧**报一次，
 *    直到出现非 UNKNOWN 帧把状态清零，才允许再次报错。
 */
class UnknownStreakGate(private val limit: Int) {

    private var streak = 0
    private var alreadyReported = false

    /**
     * 喂入这一帧的场景是否为 UNKNOWN。
     *
     * @return true 当且仅当这一帧让连续计数**首次**达到/超过 [limit]——调用方应
     * 在此时报错一次；此后即使继续喂入 UNKNOWN，也会持续返回 false，直到喂入一次
     * `isUnknown = false` 把状态清零。
     */
    fun onFrame(isUnknown: Boolean): Boolean {
        if (!isUnknown) {
            streak = 0
            alreadyReported = false
            return false
        }
        streak++
        if (streak >= limit && !alreadyReported) {
            alreadyReported = true
            return true
        }
        return false
    }

    /** [ObserveLoop.stop] 调用，避免下一次 start() 复用上一轮残留的计数状态。 */
    fun reset() {
        streak = 0
        alreadyReported = false
    }
}
