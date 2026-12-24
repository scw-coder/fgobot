package fgobot.app

import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.util.Log
import fgobot.vision.Frame

class MediaProjectionCapturer(
    private val projection: MediaProjection,
    private var width: Int,
    private var height: Int,
    private val density: Int,
) : ScreenCapturer {

    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private val frameDecoder = RgbaFrameDecoder()

    /**
     * 现在卡在残帧里（透明画面已持续 2 s，[HollowWatch]）。透明帧一律不交给识别，[capture] 返回 null；
     * 确认是残帧的那一下调 [onHollow]（在截屏的工作线程上，调用方自己切回主线程）。
     */
    @Volatile
    var hollow: Boolean = false
        private set

    private val hollowWatch = HollowWatch()

    @Volatile
    var onHollow: (() -> Unit)? = null

    companion object {
        private const val TAG = "MediaProjectionCapturer"
    }

    @Synchronized
    override fun start(): Boolean {
        // 保证 start() 可重入安全：不先收尾旧资源就直接覆盖 reader/display 字段，
        // 会让上一次的 ImageReader/VirtualDisplay 永远无法被 close()/release()。
        stop()

        // acquireLatestImage 丢弃旧帧时临时需要两个名额；读取/释放与重建全程互斥，
        // 不允许另一个 capture 占着一张图时再来申请，maxImages 无需调大。
        val r = try {
            ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        } catch (e: Exception) {
            Log.e(TAG, "ImageReader.newInstance 失败：${width}x$height", e)
            return false
        }
        val d = try {
            projection.createVirtualDisplay(
                "fgobot-capture",
                width,
                height,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                r.surface,
                null,
                null,
            )
        } catch (e: Exception) {
            Log.e(TAG, "createVirtualDisplay 失败：${width}x$height", e)
            null
        }
        if (d == null) {
            // 建虚拟显示失败（返回 null 或抛异常）：r 从未真正派上用场，必须显式关掉，
            // 否则原生资源泄漏——只赋给局部变量、不落到 reader 字段，就是为了让这条路径
            // 好写：失败直接 return，不需要再判断"是不是已经赋过值"。
            r.close()
            return false
        }
        reader = r
        display = d
        return true
    }

    @Synchronized
    override fun capture(): Frame? {
        val r = reader ?: return null
        val frame = r.readLatestFrame(frameDecoder) ?: return null
        val transparent = isHollowFrame(frame)
        val confirmed = hollowWatch.onFrame(transparent, System.currentTimeMillis())
        if (hollow && !transparent) Log.i(TAG, "画面恢复正常")
        hollow = hollowWatch.stuck
        if (!transparent) return frame
        if (confirmed) {
            Log.w(TAG, "残帧：画面大半透明已持续 2 s（${frame.width}x${frame.height}）")
            onHollow?.invoke()
        }
        // 切走时一闪而过的透明帧也不交给识别：反正什么也认不出
        return null
    }

    @Synchronized
    override fun stop() {
        display?.release()
        display = null
        reader?.close()
        reader = null
        frameDecoder.clear()
    }

    @Synchronized
    fun restart(newWidth: Int, newHeight: Int): Boolean {
        val d = display
        if (d == null) {
            // 还没建立过 VirtualDisplay（比如上一次 start() 失败），走完整初始化。
            width = newWidth
            height = newHeight
            return start()
        }

        val newReader = try {
            ImageReader.newInstance(newWidth, newHeight, PixelFormat.RGBA_8888, 2)
        } catch (e: Exception) {
            Log.e(TAG, "ImageReader.newInstance 失败（重建）：${newWidth}x$newHeight", e)
            return false
        }
        return try {
            d.setSurface(newReader.surface)
            d.resize(newWidth, newHeight, density)
            reader?.close()
            reader = newReader
            frameDecoder.clear()
            // 新画布上还没截过帧：再出残帧要能重新通知一次（OverlayService 据此判断重排救没救回来）
            hollowWatch.reset()
            hollow = false
            width = newWidth
            height = newHeight
            true
        } catch (e: Exception) {
            Log.e(TAG, "VirtualDisplay.resize/setSurface 失败：${newWidth}x$newHeight", e)
            newReader.close()
            false
        }
    }

    @Synchronized
    fun relayout(): Boolean {
        if (display == null) return false
        val w = width
        val h = height
        if (!restart(w, h - 2)) return false
        return restart(w, h)
    }
}

/** 最新帧读取始终释放 Image；平台负责丢弃积压帧，并串行化同一个 reader 的读取。 */
internal fun ImageReader.readLatestFrame(decoder: RgbaFrameDecoder): Frame? = synchronized(this) {
    val image = acquireLatestImage() ?: return@synchronized null
    image.use { img ->
        val plane = img.planes[0]
        decoder.decode(plane.buffer, img.width, img.height, plane.rowStride, plane.pixelStride)
    }
}
