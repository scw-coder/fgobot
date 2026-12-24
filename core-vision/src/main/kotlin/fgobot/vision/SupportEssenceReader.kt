package fgobot.vision

import java.util.Base64
import kotlin.math.abs

enum class EssenceSlot(val cn: String, internal val offset: Int) {
    MAIN("概念礼装", 0), BOND("牵绊礼装", 70), REWARD("报酬提升礼装", 139),
}

/** 助战列表只显示礼装横条。普通排版取头像下方，戴冠战排版取头像右侧三栏。 */
object SupportEssenceReader {
    const val WIDTH = 72
    const val HEIGHT = 22
    private const val BYTES = WIDTH * HEIGHT * 3

    /**
     * 头像有无留言会带来约 21 px 的纵向差。在两组候选位置找横跨礼装上沿的明暗跳变。
     * 只在同一栏内取图，不能把相邻栏当成目标。戴冠战首栏被裁时仍可定位下面的礼装。
     */
    fun read(frame: Frame, entry: SupportEntry): Map<EssenceSlot, String> {
        if (!SupportList.isReference(frame) || entry.npc) return emptyMap()
        val x = if (entry.grandLayout) 592 else 337
        val slots = if (entry.grandLayout) EssenceSlot.entries else listOf(EssenceSlot.MAIN)
        val expected = entry.labelY + if (entry.grandLayout) -79 else 64
        val offsets = listOf(-22, -21, -20, -19, -1, 0, 1, 2)
        val anchor = slots.firstOrNull { expected - 22 + it.offset > Rois.SUPPORT_VIEWPORT_TOP }
            ?: return emptyMap()
        val edges = offsets.map { dy ->
            val top = expected + dy
            val y = top + anchor.offset
            val strength = if (y >= Rois.SUPPORT_VIEWPORT_BOTTOM) 0 else (x until x + 236).sumOf { col ->
                val p = frame.pixel(col, y)
                val q = frame.pixel(col, y - 1)
                abs((p and 255) - (q and 255)) +
                    abs(((p shr 8) and 255) - ((q shr 8) and 255)) +
                    abs(((p shr 16) and 255) - ((q shr 16) and 255))
            }
            top to strength
        }
        val (top, score) = edges.maxBy { it.second }
        if (score < 24 * 236 * 3) return emptyMap()
        return buildMap {
            for (slot in slots) {
                val y = top + slot.offset
                if (y < Rois.SUPPORT_VIEWPORT_TOP || y + 68 > Rois.SUPPORT_VIEWPORT_BOTTOM) continue
                val bytes = sample(frame, x + 42, y + 4)
                if (hasArt(bytes)) put(slot, Base64.getEncoder().encodeToString(bytes))
            }
        }
    }

    // 避开左侧徽记、底部活动加成和右侧满破星。2×2 平均色同时用作编辑器预览。
    private fun sample(frame: Frame, left: Int, top: Int): ByteArray {
        val out = ByteArray(BYTES)
        var i = 0
        for (y in top until top + HEIGHT * 2 step 2) for (x in left until left + WIDTH * 2 step 2) {
            val a = frame.pixel(x, y)
            val b = frame.pixel(x + 1, y)
            val c = frame.pixel(x, y + 1)
            val d = frame.pixel(x + 1, y + 1)
            for (shift in 16 downTo 0 step 8) {
                val sum = ((a shr shift) and 255) + ((b shr shift) and 255) +
                    ((c shr shift) and 255) + ((d shr shift) and 255)
                out[i++] = (sum / 4).toByte()
            }
        }
        return out
    }

    // 空槽的灰色底纹、图标和「牵绊礼装」「报酬提升礼装」字样都没有色彩。
    private fun hasArt(bytes: ByteArray): Boolean {
        var color = 0
        for (i in bytes.indices step 3) {
            val r = bytes[i].toInt() and 255
            val g = bytes[i + 1].toInt() and 255
            val b = bytes[i + 2].toInt() and 255
            color += maxOf(r, g, b) - minOf(r, g, b)
        }
        return color >= 5 * WIDTH * HEIGHT
    }

    fun isValid(code: String): Boolean = code.length == BYTES / 3 * 4 && runCatching {
        val bytes = Base64.getDecoder().decode(code)
        bytes.size == BYTES && hasArt(bytes)
    }.getOrDefault(false)

    fun matches(template: String, actual: String?): Boolean {
        if (actual == null || actual.length != BYTES / 3 * 4 || template.length != actual.length) return false
        val a = Base64.getDecoder().decode(template)
        val b = Base64.getDecoder().decode(actual)
        var error = 0
        for (i in a.indices) {
            error += abs((a[i].toInt() and 255) - (b[i].toInt() and 255))
            if (error > BYTES * 14) return false
        }
        return true
    }
}
