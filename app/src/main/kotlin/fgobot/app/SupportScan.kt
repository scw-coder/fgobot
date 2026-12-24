package fgobot.app

import fgobot.vision.SupportScrollPosition

/**
 * 助战列表上一条条目这一屏读到的东西。
 *
 * @param tap 选它的点击点（归一化，`SupportList.tapPoint`）。
 * @param text 名字 OCR 读到的原文；没读（客将、或没标助战时不认名字）为空。只给停机报文用。
 */
data class ScreenEntry(val reading: EntryReading, val tap: Pair<Float, Float>, val text: String = "")

/**
 * 一屏助战列表的读数。
 *
 * @param unchangedSinceLastDrag 上一下拖动前后列表区没变（`SupportList.listUnchanged`）= 拖到头了。
 *   没拖过（刚进列表、刚刷新完）为 false。
 * @param scroll 滚动条位置。不可见时从当前屏往后找，拖动前后的画面差异仍可判底。
 */
data class ScreenReading(
    val entries: List<ScreenEntry>,
    val unchangedSinceLastDrag: Boolean,
    val scroll: SupportScrollPosition = SupportScrollPosition.UNKNOWN,
) {
    val hasRowsAbove get() = scroll == SupportScrollPosition.MIDDLE || scroll == SupportScrollPosition.BOTTOM
}

/** [SupportScan] 的下一步，由 `SessionLoop` 执行。 */
sealed interface ScanAction {
    /** 点这一条（归一化坐标）。 */
    data class Tap(val nx: Float, val ny: Float) : ScanAction

    /** 回顶方向拖一下（手指往下，`SupportList.DRAG_UP`）。 */
    data object DragUp : ScanAction

    /** 看后面的条目（手指往上，`SupportList.DRAG_DOWN`）。 */
    data object DragDown : ScanAction

    /** 点「列表更新」→ 弹窗「是」（`SessionLoop` 经 `SessionPolicy` 走完这两下）。 */
    data object Refresh : ScanAction

    /** 停机，停在列表上不点。 */
    data class Halt(val message: String) : ScanAction
}

/**
 * 在助战列表上找人（spec 决定 1、2）。只管「下一步做什么」，不碰像素、不碰注入：每屏读数由 `SessionLoop` 喂进来。
 *
 * 阶段：**CURRENT**（认当前屏）→ **TO_TOP**（仅滚动条显示上方还有条目时回顶，途中也认）→ **DOWN**（往后拖到滑块到底或画面不变）→
 * 到底仍没有就 [ScanAction.Refresh]（至多 [MAX_REFRESHES] 次，第 4 次需要刷新时停机）→ 回 CURRENT。
 * 连续出击通常从列表顶部进入，首屏没有就直接往后找，避免为确认到顶反复拖动。
 *
 * [target] 为 `null`（轴里没标助战）：直接点当前屏**第一条非客将**的条目，不认名字（spec 决定 1）。当前屏全是客将
 * （主线关卡列表顶上就是三条客将）时往后拖着找，不回顶——回顶只会看到更多客将。
 *
 * 认不认得出一条由 [isSupportHit] 定（决定 11：过滤后的候选全部落在目标里才算；决定 12：设了下限的那一项
 * 读不出或不够也不算），读不准只会变成「没找到」。
 *
 * @param targetDisplay 停机报文里的目标名，「名字（职介）」（[SupportTarget.Ok.display]）。
 */
class SupportScan(
    private val target: SupportTarget.Ok?,
    private val byId: Map<Int, ServantEntry>,
    private val targetDisplay: String,
) {
    private enum class Phase { CURRENT, TO_TOP, DOWN }

    private var phase = Phase.CURRENT
    private var refreshes = 0

    /** 当前阶段（TO_TOP / DOWN）里已经拖了几下；换阶段清零（裁定 R45）。 */
    private var drags = 0

    fun next(screen: ScreenReading): ScanAction {
        if (screen.entries.isEmpty()) return ScanAction.Halt("助战列表上找不到条目")
        screen.entries.firstOrNull { isTarget(it.reading) }?.let { return ScanAction.Tap(it.tap.first, it.tap.second) }

        return when (phase) {
            Phase.CURRENT -> if (target != null && screen.hasRowsAbove) enter(Phase.TO_TOP) else enter(Phase.DOWN)

            // 到顶那一屏就是这一屏，上面已经认过了。
            Phase.TO_TOP -> if (!screen.hasRowsAbove || screen.unchangedSinceLastDrag) enter(Phase.DOWN) else drag()

            Phase.DOWN -> when {
                screen.scroll != SupportScrollPosition.BOTTOM && !screen.unchangedSinceLastDrag -> drag()
                refreshes < MAX_REFRESHES -> {
                    refreshes++
                    phase = Phase.CURRENT
                    ScanAction.Refresh
                }
                else -> ScanAction.Halt("刷新 $MAX_REFRESHES 次未见 $targetDisplay\n最后一屏：" + screen.entries.joinToString("；") { describe(it) })
            }
        }
    }

    private fun enter(p: Phase): ScanAction {
        phase = p
        drags = 0
        return drag()
    }

    /**
     * 本阶段再拖一下；已经拖满 [MAX_DRAGS_PER_PHASE] 下还没到头就停机（裁定 R45）——「拖了没变」一直不成立
     * （列表区有动画、判据失灵）时不至于无限拖下去。
     */
    private fun drag(): ScanAction {
        if (drags >= MAX_DRAGS_PER_PHASE) {
            val end = if (phase == Phase.TO_TOP) "到头" else "到底"
            return ScanAction.Halt("助战列表拖了 $MAX_DRAGS_PER_PHASE 次仍未$end")
        }
        drags++
        return if (phase == Phase.TO_TOP) ScanAction.DragUp else ScanAction.DragDown
    }

    internal fun isTarget(r: EntryReading): Boolean =
        if (target == null) !r.npc else isSupportHit(r, target, byId)

    private fun describe(e: ScreenEntry): String {
        val r = e.reading
        if (r.npc) return "客将从者"
        val name = e.text.ifBlank { "名字未读出" }
        val cls = r.cls?.cn ?: "职介未认出"
        val rarity = r.rarity?.let { "·$it★" } ?: ""
        val grand = if (r.grand) "·冠位" else ""
        val read = listOfNotNull(
            r.matchedEssences?.let { matched ->
                target?.essences?.keys?.joinToString(" ") { it.cn + if (it in matched) "符合" else "不符或未读出" }
            },
            target?.takeIf { readsLevel(r, it, byId) }?.let { "Lv${r.level ?: "未读出"}" },
            target?.takeIf { readsNp(r, it, byId) }?.let { "宝具${r.np ?: "未读出"}" },
        ).joinToString(" ")
        return "$name（$cls$rarity$grand）$read"
    }

    companion object {
        /** 刷新至多几次（spec 决定 2：刷新计数 ≤ 3，第 4 次需要刷新时停机）。 */
        const val MAX_REFRESHES = 3

        /** 回顶、往下各至多拖几下（裁定 R45）。一屏拖 ~550 px，40 下远超任何一栏的长度。 */
        const val MAX_DRAGS_PER_PHASE = 40
    }
}
