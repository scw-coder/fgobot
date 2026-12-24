package fgobot.vision.ocr

import fgobot.vision.Frame
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * RapidOCR（PP-OCRv3 中文识别模型 `ch_PP-OCRv3_rec_infer.onnx`）的纯 JVM 部分：预处理与 CTC 解码。
 *
 * 推理本身由 [RecModel] 提供——App 里是 onnxruntime-android（`fgobot.app.RapidOcr`），
 * core-vision 的单测里是桌面版 onnxruntime。本模块不依赖 onnxruntime，保持纯 JVM。
 *
 * 每一步都与 Python 参照 `rapidocr_onnxruntime` 1.2.3 `ch_ppocr_v3_rec.TextRecognizer`
 * （单张调用）逐项对齐，单测在 145 张助战列表名字裁图上逐字对拍它的输出。
 */

/** 模型输出，形状 1×[steps]×[classes]，行主序；每步是一个 softmax 后的概率分布。 */
class RecOutput(val probs: FloatArray, val steps: Int, val classes: Int) {
    init {
        require(probs.size == steps * classes) { "probs.size=${probs.size} 与 $steps×$classes 不符" }
    }
}

/** 识别模型：[input] 形状 1×3×48×[width]，NCHW，已归一化到 [-1, 1]。 */
fun interface RecModel {
    fun infer(input: FloatArray, width: Int): RecOutput
}

data class RecResult(val text: String, val score: Float)

/**
 * @param charset 字表，见 [recCharset]：类别 i（i ≥ 1）对应 `charset[i - 1]`，类别 0 是 CTC blank。
 */
class TextRecognizer(private val model: RecModel, private val charset: List<String>) {

    /** 识别一条单行文字裁图（不做检测、不做方向分类）。 */
    fun read(crop: Frame): RecResult {
        val (input, width) = recPreprocess(crop)
        return ctcDecode(model.infer(input, width), charset)
    }
}

/**
 * 由模型元数据 `character`（用 [onnxMetadata] 从模型文件读出；**不要**用 onnxruntime 的
 * `OrtSession.metadata.customMetadata`，理由见 [onnxMetadata]）得出字表：
 * 按行切开、末尾补一个空格——与 Python 的 `meta['character'].splitlines()` + `append(' ')` 一致。
 * 末尾若有换行不产生空项（`splitlines` 的语义）。
 */
fun recCharset(metadata: String): List<String> {
    val lines = metadata.lines().let { if (it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it }
    return lines + " "
}

fun onnxMetadata(model: ByteArray): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    val top = ProtoReader(model, 0, model.size)
    while (top.hasMore()) {
        val tag = top.varint()
        val field = (tag ushr 3).toInt()
        val wire = (tag and 7).toInt()
        if (field == 14 && wire == 2) {
            val len = top.varint().toInt()
            val entry = ProtoReader(model, top.pos, top.pos + len)
            top.pos += len
            var key = ""
            var value = ""
            while (entry.hasMore()) {
                val t = entry.varint()
                val f = (t ushr 3).toInt()
                val w = (t and 7).toInt()
                if (w == 2 && (f == 1 || f == 2)) {
                    val n = entry.varint().toInt()
                    val s = String(model, entry.pos, n, Charsets.UTF_8)
                    entry.pos += n
                    if (f == 1) key = s else value = s
                } else {
                    entry.skip(w)
                }
            }
            out[key] = value
        } else {
            top.skip(wire)
        }
    }
    return out
}

/** 极简 protobuf 读取器：只够解析 [onnxMetadata] 需要的 varint 与 length-delimited 字段。 */
private class ProtoReader(private val buf: ByteArray, var pos: Int, private val end: Int) {

    fun hasMore() = pos < end

    fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            check(pos < end) { "protobuf varint 越界" }
            val b = buf[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
            check(shift < 64) { "protobuf varint 过长" }
        }
    }

    fun skip(wire: Int) {
        when (wire) {
            0 -> varint()
            1 -> pos += 8
            2 -> {
                // 先读长度再加：写成 `pos += varint()` 会先取旧 pos，丢掉长度前缀本身的字节数
                val n = varint().toInt()
                pos += n
            }
            5 -> pos += 4
            else -> error("不支持的 protobuf wire type $wire")
        }
        check(pos <= end) { "protobuf 字段越界" }
    }
}

/** 模型输入高度（rec_img_shape 的 H）。 */
private const val REC_HEIGHT = 48

/**
 * 把裁图缩放到高 48、宽 `W = floor(48 × w / h)`，归一化成 NCHW 的 `(v / 255 − 0.5) / 0.5`，通道次序 B、G、R。
 *
 * - 单张调用时 Python 的 `resized_w` 恒等于 `W`（`ceil(48·r)` 不是等于 `W` 就是大于它），所以没有右侧补零。
 * - 缩放按 cv2 `INTER_LINEAR` 的口径：半像素中心 `src = (dst + 0.5) × scale − 0.5`，
 *   左/上越界夹到 0 号像素，右/下越界夹到最后一个像素（cv2 在这两种情况下把权重置 0）；
 *   结果先四舍五入成 0..255 整数——cv2 对 uint8 输入输出就是整数——再归一化。
 * - 通道是 B、G、R：Python 端用 `cv2.imread` 读图，模型是按 BGR 训练/调用的。
 * - 极端瘦高的图（`48·w/h < 1`）Python 会直接报错；这里把 W 夹到至少 1。
 *
 * @return (input, W)
 */
internal fun recPreprocess(crop: Frame): Pair<FloatArray, Int> {
    val srcW = crop.width
    val srcH = crop.height
    val dstH = REC_HEIGHT
    val dstW = (REC_HEIGHT * (srcW.toDouble() / srcH)).toInt().coerceAtLeast(1)

    // 与 cv2::resize 相同：scale = 1 / (dst / src)，逐像素的 fx 以 float 计算。
    val scaleX = 1.0 / (dstW.toDouble() / srcW)
    val scaleY = 1.0 / (dstH.toDouble() / srcH)
    val xs = IntArray(dstW)
    val xf = FloatArray(dstW)
    for (dx in 0 until dstW) {
        val (s, f) = linearTap(dx, scaleX, srcW)
        xs[dx] = s; xf[dx] = f
    }

    val plane = dstH * dstW
    val out = FloatArray(3 * plane)
    val px = crop.pixels
    for (dy in 0 until dstH) {
        val (sy, fy) = linearTap(dy, scaleY, srcH)
        val sy1 = if (sy + 1 < srcH) sy + 1 else sy
        val row0 = sy * srcW
        val row1 = sy1 * srcW
        for (dx in 0 until dstW) {
            val sx = xs[dx]
            val sx1 = if (sx + 1 < srcW) sx + 1 else sx
            val fx = xf[dx]
            val p00 = px[row0 + sx]; val p01 = px[row0 + sx1]
            val p10 = px[row1 + sx]; val p11 = px[row1 + sx1]
            val o = dy * dstW + dx
            // 通道 0 = B（ARGB 的最低字节），1 = G，2 = R
            for (c in 0 until 3) {
                val shift = 8 * c
                val top = (1 - fx) * ((p00 ushr shift) and 0xFF) + fx * ((p01 ushr shift) and 0xFF)
                val bottom = (1 - fx) * ((p10 ushr shift) and 0xFF) + fx * ((p11 ushr shift) and 0xFF)
                val v = ((1 - fy) * top + fy * bottom).roundToInt().coerceIn(0, 255)
                out[c * plane + o] = (v / 255f - 0.5f) / 0.5f
            }
        }
    }
    return out to dstW
}

/** cv2 INTER_LINEAR 的一个采样位：返回 (左侧源像素下标, 右侧权重)。 */
private fun linearTap(dst: Int, scale: Double, srcSize: Int): Pair<Int, Float> {
    val f = ((dst + 0.5) * scale - 0.5).toFloat()
    var s = floor(f).toInt()
    var w = f - s
    if (s < 0) {
        s = 0; w = 0f
    }
    if (s >= srcSize - 1) {
        s = srcSize - 1; w = 0f
    }
    return s to w
}

/**
 * CTC 贪心解码：逐步 argmax，跳过 blank（类别 0）与「与前一步相同」的类别；
 * score = 被保留各步最大概率的平均，一步都没保留时为 0。
 *
 * 与 Python 的一处有意出入：Python 是 `np.mean(conf_list + [1e-50])`，即分母多算了一项
 * （n 个字时得分是本函数的 n/(n+1) 倍）；这里按任务规格取真正的平均。文本完全一致。
 */
internal fun ctcDecode(out: RecOutput, charset: List<String>): RecResult {
    // 类别数必须正好是「blank + 字表」：字表少一项（例如元数据解坏）时不报错就会整体错位、静默读错字。
    require(out.classes == charset.size + 1) {
        "模型类别数 ${out.classes} 与字表 ${charset.size} 项 + blank 不符（应为 ${charset.size + 1}）"
    }
    val sb = StringBuilder()
    var sum = 0.0
    var kept = 0
    var prev = -1
    for (t in 0 until out.steps) {
        val base = t * out.classes
        var best = 0
        var bestP = out.probs[base]
        for (k in 1 until out.classes) {
            val p = out.probs[base + k]
            if (p > bestP) {
                best = k; bestP = p
            }
        }
        if (best != 0 && best != prev) {
            sb.append(charset[best - 1])
            sum += bestP
            kept++
        }
        prev = best
    }
    return RecResult(sb.toString(), if (kept == 0) 0f else (sum / kept).toFloat())
}
