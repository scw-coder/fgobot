package fgobot.app

import fgobot.script.Axis
import fgobot.script.ResolveResult
import fgobot.script.resolveByName
import fgobot.vision.Frame
import fgobot.vision.NameMatcher
import fgobot.vision.Roi
import fgobot.vision.TeamBarNames
import fgobot.vision.crop
import fgobot.vision.ocr.RecResult

class LineupCheck(
    private val matcher: NameMatcher,
    private val store: NameTemplateStore,
    private val index: DisplayNameIndex,
    private val ocr: ((Frame) -> String?)?,
    private val fallbackFactory: (() -> NameOcr?)? = null,
) {

    fun check(frame: Frame, axis: Axis): ResolveResult {
        val names = MutableList<String?>(3) { matcher.match(frame, it + 1) }

        if (ocr != null && names.any { it == null }) {
            var added = false
            val fallback = lazy { fallbackFactory?.invoke() }
            try {
                for (i in names.indices) {
                    if (names[i] != null) continue
                    val crop = frame.crop(TeamBarNames.roi(i + 1))
                    val official = ocr.invoke(crop)?.let(index::officialNameOf)
                        ?: fallback.value?.let { readAgain(it, crop) }
                        ?: continue
                    // 即使补读使用了窄框，也只用原始完整裁图学习模板。
                    store.add(official, crop)
                    names[i] = official
                    added = true
                }
            } finally {
                if (fallback.isInitialized()) fallback.value?.close()
            }
            // 有同名从者时，同一帧里其他位置新学到的模板可能补齐最后一位。
            if (added && names.any { it == null }) {
                val fresh = NameMatcher(store.load())
                for (i in names.indices) if (names[i] == null) names[i] = fresh.match(frame, i + 1)
            }
        }

        return resolveByName(axis, names)
    }

    /** 补读只接受高置信度的完整名称，不根据轴里的期望名单猜人。 */
    private fun readAgain(reader: NameOcr, crop: Frame): String? {
        fun resolve(result: RecResult): String? =
            result.takeIf { it.score >= 0.90f }?.let { index.officialNameOf(it.text) }

        val full = reader.read(crop) ?: return null
        resolve(full)?.let { return it }
        // 队伍栏左边有时带入等级末位的右半边。仅对补读去掉这条边，参考宽 217 px 时为 5 px。
        val narrow = crop.crop(Roi(5f / 217, 0f, 212f / 217, 1f))
        return reader.read(narrow)?.let(::resolve)
    }
}
