package fgobot.app

import fgobot.script.Phase
import fgobot.script.QueueStep
import fgobot.script.expectationOf

/**
 * 「游标停在同一步上迟迟开不了工」的看门狗（R27）。
 *
 * ### 它补的是哪一个洞——不是「N 秒没发出任何 Tap 就停机」
 *
 * `Engine` 已经有一半超时能力，把三种"等"分清楚才知道还缺什么：
 *
 * | 情形 | 谁在等 | 现状 |
 * |---|---|---|
 * | 点完了，等画面按期待变化 | `Engine.settle()`，`elapsedSinceTapMs >= timeoutMs` | **已有**，不要重复实现 |
 * | `TurnBoundary` 等下一回合开始 | 本判据，但期待表给它 **120 秒**（R38） | 上限极宽，正常过场碰不到，只兜真正的挂死 |
 * | 还没点（[Phase.READY]），场景一直不是这一步要求的场景 | `Engine` 的 C1 守卫，一律 `Decision.Wait` | **无时钟、无超时——这才是缺口** |
 *
 * 早期交接文档把这条契约转述成「N 秒没发出任何 `Tap` 就停机」，照字面实现是**错的**：
 * 一次合法的回合过场（宝具演出 + 波次转场）本来就可以几十秒一个 `Tap` 都不发，
 * 一刀切的"多久没 Tap"会在那里误停机。缺口比那句话窄得多，本类只补那一条。
 *
 * 第二行原本是「**故意无上限**，不该补」（`expectationOf(TurnBoundary).timeoutMs`
 * 曾是 `Long.MAX_VALUE`，穿过下面的 `coerceAtLeast` 之后恒不成立）。R38 改掉了那个
 * 值：`SceneDetector.detect()` 的兜底桶 `ANIMATING` 会吞掉任何不认识的画面，
 * 它落在回合边界上就是无声挂死，而"无上限"的写作意图只是保护合法动画、不是许可挂死。
 * **改的是期待表，不是本文件**——见下面那段"豁免从期待表流下来"。
 *
 * ### 计时基准是「游标上次推进的时刻」，不是「上次点击的时刻」
 *
 * 这是本类存在的全部理由。`Engine` 类注释里点名过那个陷阱：`elapsedSinceTapMs`
 * 在第一次点击之前是主循环塞的一个极大值（用来表示"静置早就过完了"），拿它当
 * "卡了多久"会让「启动时恰好不在技能阶段」这种完全正常的情况在第一帧就被判成卡死。
 * 所以这里自己记一个基准：**游标的 `index` 一变就重新计时**，与点击无关。
 *
 * [TurnBoundary][QueueStep.TurnBoundary] 的宽限（R38 之后是 120 秒）同样只来自
 * `expectationOf`，**本文件里没有、也不该有针对它的特判**——宽严都从期待表流下来，
 * 不是这里补的。要调回合边界的容忍度，改 `Expectation.kt`。
 */
class StuckGuard {

    /** -1 是"还没标记过任何一步"的哨兵：队列下标恒 >= 0，不会与真实值撞上。 */
    private var markedIndex = -1
    private var markedAtMs = 0L

    fun elapsedAt(index: Int, nowMs: Long): Long {
        if (index != markedIndex) {
            markedIndex = index
            markedAtMs = nowMs
        }
        return nowMs - markedAtMs
    }

    /** 供 `BattleLoop.start()` 复用同一个实例时清干净上一轮的残留基准。 */
    fun reset() {
        markedIndex = -1
        markedAtMs = 0L
    }
}

const val PRE_TAP_TIMEOUT_FLOOR_MS = 8000L

/**
 * 这一帧算不算「卡在错误场景上开不了工」。
 *
 * 只在 [Phase.READY] 下成立：`SETTLING`/`AWAITING` 的超时是 `Engine.settle()`
 * 的活（它有 `elapsedSinceTapMs` 这个正确的基准），在这里再判一次只会两套时钟
 * 打架、并且把"点完没反应"误报成"场景不对"。
 *
 * @param elapsedAtStepMs [StuckGuard.elapsedAt] 给的、在当前这一步上的停留时长。
 */
fun isStuckBeforeTap(phase: Phase, step: QueueStep, elapsedAtStepMs: Long): Boolean =
    phase == Phase.READY &&
        elapsedAtStepMs >= expectationOf(step).timeoutMs.coerceAtLeast(PRE_TAP_TIMEOUT_FLOOR_MS)
