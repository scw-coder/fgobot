package fgobot.app

/**
 * 判断新读到的采集尺寸和当前画布尺寸是否不同——用来决定
 * [DisplayManager.DisplayListener] 收到的 `onDisplayChanged` 是否真的需要重建
 * VirtualDisplay。
 *
 * `onDisplayChanged` 不是只在旋转/分辨率变化时才触发——亮度、刷新率、HDR 状态等
 * 变化也会回调这个方法，而重建 VirtualDisplay 代价不小（要重新创建
 * ImageReader，还得先停一次 `ObserveLoop` 的工作线程等它 join），所以必须先判断
 * "尺寸真的变了"，尺寸没变的回调要直接跳过。
 *
 * 单独抽成纯函数：这是本次修复里"要不要重建画布"这个决策唯一的判断依据，
 * 用 JVM 单测把边界情况（完全没变、只变宽、只变高、两个都变）锁死，
 * 比每次改动都要转手机触发一次真实的 onDisplayChanged 稳妥。
 */
fun captureSizeChanged(currentWidth: Int, currentHeight: Int, newWidth: Int, newHeight: Int): Boolean =
    currentWidth != newWidth || currentHeight != newHeight

fun isHollowFrame(frame: fgobot.vision.Frame): Boolean {
    var transparent = 0
    var total = 0
    for (y in 0 until frame.height step HOLLOW_SAMPLE_STEP) {
        for (x in 0 until frame.width step HOLLOW_SAMPLE_STEP) {
            if (frame.pixels[y * frame.width + x] ushr 24 == 0) transparent++
            total++
        }
    }
    return transparent * 2 > total
}

private const val HOLLOW_SAMPLE_STEP = 37

class HollowWatch(private val persistMs: Long = 2000, private val maxGapMs: Long = 1000) {
    private var since: Long? = null
    private var last = 0L

    /** 当前处在残帧里（已经报过）。 */
    var stuck = false
        private set

    /** 喂一帧；返回 true 表示这一帧刚确认是残帧（每段只返回一次）。 */
    fun onFrame(hollow: Boolean, nowMs: Long): Boolean {
        if (!hollow) {
            reset()
            return false
        }
        val start = since?.takeIf { nowMs - last <= maxGapMs } ?: nowMs
        since = start
        last = nowMs
        if (stuck || nowMs - start < persistMs) return false
        stuck = true
        return true
    }

    fun reset() {
        since = null
        stuck = false
    }
}
