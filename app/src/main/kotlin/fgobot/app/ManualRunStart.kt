package fgobot.app

import fgobot.script.SessionConfig

/**
 * 仅用于悬浮窗手动开跑。弹窗关闭时游戏可能还在恢复输入，等退场后再启动战斗线程。
 * 全部调用都在主线程，等待时不阻塞停止按钮，也不影响连战中的下一局。
 */
internal class ManualRunStart(
    private val postDelayed: (Runnable, Long) -> Unit,
    private val remove: (Runnable) -> Unit,
    private val start: (SessionConfig) -> Unit,
) {
    private var task: Runnable? = null
    val pending: Boolean get() = task != null

    fun onDismiss(confirmed: SessionConfig?) {
        if (confirmed == null || pending) return
        val next = object : Runnable {
            override fun run() {
                if (task !== this) return
                task = null // 先解除占用，才能通过 startSession / startBattle 的 running 检查。
                start(confirmed)
            }
        }
        task = next
        postDelayed(next, 500L)
    }

    fun cancel() {
        val old = task ?: return
        task = null
        remove(old)
    }
}
