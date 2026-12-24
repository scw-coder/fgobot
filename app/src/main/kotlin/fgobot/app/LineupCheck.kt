package fgobot.app

import fgobot.script.Axis
import fgobot.script.ResolveResult
import fgobot.script.resolveByName
import fgobot.vision.Frame
import fgobot.vision.NameMatcher
import fgobot.vision.TeamBarNames
import fgobot.vision.crop

class LineupCheck(
    private val matcher: NameMatcher,
    private val store: NameTemplateStore,
    private val index: DisplayNameIndex,
    private val ocr: ((Frame) -> String?)?,
) {

    fun check(frame: Frame, axis: Axis): ResolveResult {
        val names = MutableList<String?>(3) { matcher.match(frame, it + 1) }

        if (ocr != null) {
            var added = false
            for (i in 0..2) {
                if (names[i] != null) continue          // 已有模板的槽不跑 OCR
                val crop = frame.crop(TeamBarNames.roi(i + 1))
                val text = ocr.invoke(crop) ?: continue
                // 拒识的一律不入库——把错名字烤进库会永久污染，方向不安全
                val official = index.officialNameOf(text) ?: continue
                store.add(official, crop)
                names[i] = official
                added = true
            }
            // 入过库就重建 matcher 再读一遍，让本局立刻受益
            if (added) {
                val fresh = NameMatcher(store.load())
                for (i in 0..2) if (names[i] == null) names[i] = fresh.match(frame, i + 1)
            }
        }

        return resolveByName(axis, names)
    }
}
