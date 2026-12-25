package fgobot.vision

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * 模板的二进制存取。
 *
 * 格式：magic(4B) + width(4B) + height(4B) + ARGB int 数组，全部大端。
 *
 * 不用 PNG，是因为 :core-vision 要同时在 JVM 测试与 Android 运行时工作：
 * javax.imageio 在 Android 上不存在，BitmapFactory 在 JVM 上不存在。
 * DataInputStream 两边都有，行为一致。
 */
object TemplateIO {

    /** ASCII "FGBT"。 */
    private const val MAGIC = 0x46474254

    fun read(input: InputStream): Frame {
        val d = DataInputStream(BufferedInputStream(input))
        val magic = d.readInt()
        require(magic == MAGIC) { "不是合法的 .tpl 文件，魔数为 0x${magic.toString(16)}" }
        val w = d.readInt()
        val h = d.readInt()
        val px = IntArray(w * h)
        for (i in px.indices) px[i] = d.readInt()
        return Frame(w, h, px)
    }

    fun write(output: OutputStream, frame: Frame) {
        val d = DataOutputStream(BufferedOutputStream(output))
        d.writeInt(MAGIC)
        d.writeInt(frame.width)
        d.writeInt(frame.height)
        for (p in frame.pixels) d.writeInt(p)
        d.flush()
    }

    // 桌面测试走 classpath。Android 在 Application 启动时切换到 AssetManager，
    // 让所有识别器（包括由服务启动的工作线程）都通过同一个入口读模板。
    @Volatile
    private var openResource: (String) -> InputStream = { path ->
        TemplateIO::class.java.classLoader?.getResourceAsStream(path)
            ?: error("classpath 中找不到模板：$path")
    }

    @Synchronized
    fun setResourceOpener(opener: (String) -> InputStream) {
        openResource = opener
        generation = Any()
    }

    @Volatile private var generation = Any()

    /** Rebuild derived images on first use after a resource switch, including singleton readers. */
    internal fun <T : Any> cached(load: () -> T) = ResourceCache(load)

    internal class ResourceCache<T : Any>(private val load: () -> T) {
        @Volatile private var entry: Pair<Any, T>? = null

        operator fun getValue(owner: Any?, property: kotlin.reflect.KProperty<*>): T {
            entry?.let { if (it.first === generation) return it.second }
            return synchronized(TemplateIO) {
                entry?.takeIf { it.first === generation }?.second
                    ?: load().also { entry = generation to it }
            }
        }
    }

    internal fun open(path: String): InputStream = openResource(path)

    /** 读取内置模板，路径形如 "fgobot/templates/anchor_attack.tpl"。 */
    fun loadResource(path: String): Frame {
        return openResource(path).use(::read)
    }
}
