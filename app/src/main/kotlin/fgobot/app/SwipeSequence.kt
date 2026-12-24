package fgobot.app

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * [InjectService.swipe] 两笔续接手势的等待 / 截止 / 中断处理，不依赖 Android，可以离线测。
 *
 * 两笔的派发函数由调用方传入：参数是结果回调（`true` = onCompleted，`false` = onCancelled），
 * 返回值是 `dispatchGesture` 的返回值。回调可以从任意线程触发。
 */
internal object SwipeSequence {

    /**
     * 派发 [move]（willContinue），等它完成后派发 [hold]（松手）并等它完成。两笔共用一个
     * [timeoutMs] 的总截止时间。
     *
     * @return 两笔都 onCompleted → `true`；任一笔没派发出去、被取消、超过截止时间 → `false`。
     * @throws InterruptedException 调用线程被打断（抛出前恢复中断标志）。如果是在等第一笔时被打断，
     *   **不会立刻抛**：第一笔是 willContinue，手指还按着，这时直接走会把注入的手指留在列表条目上，
     *   长按会弹出从者详情（controller 裁定 R12）。所以先记下中断，继续等第一笔直到截止时间；
     *   第一笔没被取消就补派 [hold]（不等它完成）把手指抬起来，然后才抛。停机因此最坏晚到 [timeoutMs]
     *   截止（`InjectService.swipe` 传 `moveMs + holdMs + 2 s`，会话那一笔 800 + 400 + 2000 ≈ 3.2 s）；
     *   第一笔正常完成时只晚它剩下的那段。
     */
    fun run(
        timeoutMs: Long,
        move: ((Boolean) -> Unit) -> Boolean,
        hold: ((Boolean) -> Unit) -> Boolean,
        log: (String) -> Unit,
    ): Boolean {
        val deadline = nowMs() + timeoutMs

        val moveDone = Result()
        if (!move(moveDone::finish)) {
            log("拖动段 dispatchGesture 返回 false")
            return false
        }
        val moveFinished = try {
            moveDone.await(deadline)
        } catch (e: InterruptedException) {
            val finished = moveDone.awaitUninterruptibly(deadline)
            // 被取消 = 系统已抬手，不用再补；完成或超时都补派松手，免得手指停在条目上。
            // （超时时第一笔可能还在进行，新派发的手势会让系统取消它，手指同样会抬起。）
            if (!(finished && moveDone.completed == false)) {
                log("拖动段途中被打断，补派松手后退出")
                hold {}
            }
            Thread.currentThread().interrupt()
            throw e
        }
        if (!moveFinished) {
            log("拖动段等完成超时")
            return false
        }
        if (moveDone.completed != true) {
            log("拖动段被取消")
            return false
        }

        val holdDone = Result()
        if (!hold(holdDone::finish)) {
            log("停顿段 dispatchGesture 返回 false")
            return false
        }
        val holdFinished = try {
            holdDone.await(deadline)
        } catch (e: InterruptedException) {
            // 停顿段本身 willContinue = false，系统会自己松手，不必再补。
            Thread.currentThread().interrupt()
            throw e
        }
        when {
            !holdFinished -> log("停顿段等完成超时")
            holdDone.completed != true -> log("停顿段被取消")
        }
        return holdFinished && holdDone.completed == true
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000

    /** 一笔手势的结局：回调触发前 [completed] 为 `null`。 */
    private class Result {
        private val latch = CountDownLatch(1)

        @Volatile
        var completed: Boolean? = null
            private set

        fun finish(ok: Boolean) {
            completed = ok
            latch.countDown()
        }

        /** @return 截止前回调已触发。被打断时抛 [InterruptedException]（标志已被清掉）。 */
        fun await(deadline: Long): Boolean =
            latch.await((deadline - nowMs()).coerceAtLeast(0L), TimeUnit.MILLISECONDS)

        /** 同 [await]，但被打断时继续等到截止时间，不抛。中断标志由调用方负责恢复。 */
        fun awaitUninterruptibly(deadline: Long): Boolean {
            while (true) {
                try {
                    return await(deadline)
                } catch (_: InterruptedException) {
                    // 继续等；调用方已经记下这次中断。
                }
            }
        }
    }
}
