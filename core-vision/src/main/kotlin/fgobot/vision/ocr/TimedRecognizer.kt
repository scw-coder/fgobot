package fgobot.vision.ocr

import fgobot.vision.Frame
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

class TimedRecognizer(
    private val recognizer: TextRecognizer,
    threadName: String = "rapid-ocr",
    private val onWarn: (String, Throwable?) -> Unit = { _, _ -> },
    private val onClose: () -> Unit = {},
) : AutoCloseable {

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, threadName).apply { isDaemon = true }
    }
    private val closed = AtomicBoolean(false)

    /** 识别一条单行文字裁图；超时、出错、已关闭返回 `null`；调用线程被打断时抛 [InterruptedException]。 */
    @Throws(InterruptedException::class)
    fun read(crop: Frame, timeoutMs: Long): RecResult? {
        val future = try {
            executor.submit(Callable { recognizer.read(crop) })
        } catch (e: RejectedExecutionException) {
            onWarn("已关闭，忽略识别请求", e)
            return null
        }
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw e
        } catch (e: TimeoutException) {
            // 不打断工作线程：ORT 不理会中断，打断只会让下一个任务开始前多一次无谓的标志清理。
            future.cancel(false)
            onWarn("识别超时 ${timeoutMs}ms（${crop.width}×${crop.height}）", null)
            null
        } catch (e: ExecutionException) {
            onWarn("识别出错（${crop.width}×${crop.height}）", e.cause ?: e)
            null
        } catch (e: CancellationException) {
            onWarn("识别被取消（${crop.width}×${crop.height}）", e)
            null
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        executor.execute {
            try {
                onClose()
            } catch (e: Exception) {
                onWarn("关闭时出错", e)
            }
        }
        executor.shutdown()
    }
}
