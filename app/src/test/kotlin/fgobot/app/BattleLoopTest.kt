package fgobot.app

import fgobot.script.Cursor
import fgobot.script.Engine
import fgobot.script.Phase
import fgobot.script.Probe
import fgobot.script.QueueStep
import fgobot.vision.Card
import fgobot.vision.CardSnapshot
import fgobot.vision.CardType
import fgobot.vision.Frame
import fgobot.vision.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BattleLoopTest {

    private val steps = listOf<QueueStep>(
        QueueStep.TapMasterExpand(),
        QueueStep.TapMasterSkill(slot = 1, hasTarget = false),
    )

    private fun cursorAt(phase: Phase, index: Int = 0) =
        Cursor(steps = steps, index = index, phase = phase)

    @Test
    fun `AWAITING 且菜单已展开时推进一步并回到 READY`() {
        val next = advanceOnProbe(cursorAt(Phase.AWAITING)) { true }
        assertEquals(1, next.index)
        // 必须回 READY：留在 AWAITING 的话下一步会被 settle() 当成"已经点过了"
        assertEquals(Phase.READY, next.phase)
    }

    @Test
    fun `AWAITING 但菜单没展开时原地不动`() {
        val cursor = cursorAt(Phase.AWAITING)
        assertSame(cursor, advanceOnProbe(cursor) { false })
    }

    /**
     * **R4 的核心一条**：守卫必须是「不是 AWAITING 就退出」，不是「是 READY 才退出」。
     *
     * `SETTLING` 是"刚点完、还在静置窗口内"。截屏本身 17~26ms、主循环周期约 100ms，
     * 这一帧完全可能是在点击派发**之前**就已经进了采集管线（见 `SETTLE_MIN_MS`
     * 的说明）——拿它判"菜单展开了没"就是把点击前的画面当成点击后的结果。
     * 早期草案写的 `if (phase == READY) return cursor` 会放 SETTLING 进来，
     * 恰好绕过整个静置保护。
     */
    @Test
    fun `SETTLING 阶段即使看起来已展开也不推进`() {
        val cursor = cursorAt(Phase.SETTLING)
        assertSame("静置期内不得核对期待", cursor, advanceOnProbe(cursor) { true })
    }

    /**
     * `READY` 是"还没点展开按钮"。此时"看到菜单是展开的"只可能是残留或误判，
     * 跟着推进等于把这一步整个跳过不点。
     */
    @Test
    fun `READY 阶段即使看起来已展开也不推进`() {
        val cursor = cursorAt(Phase.READY)
        assertSame(cursor, advanceOnProbe(cursor) { true })
    }

    @Test
    fun `不是展开菜单那一步就不插手`() {
        val cursor = cursorAt(Phase.AWAITING, index = 1) // TapMasterSkill
        assertSame(cursor, advanceOnProbe(cursor) { true })
    }

    @Test
    fun `队列已跑完时不插手`() {
        val cursor = cursorAt(Phase.AWAITING, index = steps.size)
        assertSame(cursor, advanceOnProbe(cursor) { true })
    }

    /**
     * 像素判据是一次 NCC 模板匹配，绝大多数帧根本不该付这个钱——所以它收成
     * lambda，前两道守卫不过就不该被调用。这一条同时是"守卫顺序没被调换"的
     * 证据：把 `probe()` 提到守卫之前，下面的计数就会变成非 0。
     */
    @Test
    fun `守卫不通过时不去做像素判定`() {
        var calls = 0
        val counting: (Probe) -> Boolean = { calls++; true }

        advanceOnProbe(cursorAt(Phase.READY), counting)
        advanceOnProbe(cursorAt(Phase.SETTLING), counting)
        advanceOnProbe(cursorAt(Phase.AWAITING, index = 1), counting)
        advanceOnProbe(cursorAt(Phase.AWAITING, index = steps.size), counting)
        assertEquals("守卫拦下的帧不该付 NCC 的代价", 0, calls)

        advanceOnProbe(cursorAt(Phase.AWAITING), counting)
        assertEquals(1, calls)
    }

    // ---- stuckReason：卡死停机的报文 ----------------------------------------

    @Test
    fun `卡死报文说清停了多久和在等哪个场景`() {
        val step = QueueStep.TapTarget(target = 2, origin = fgobot.script.StepOrigin(1, 0))
        val reason = stuckReason(index = 4, step = step, scene = Scene.SKILL_PHASE, stuckMs = 8_137L)

        assertEquals(4, reason.stepIndex)
        assertSame(step, reason.step)
        assertEquals(step.origin, reason.origin)
        assertTrue("要说在等哪个场景：${reason.expected}", reason.expected.contains("TARGET_SELECT"))
        assertTrue("要说停了多久：${reason.actual}", reason.actual.contains("8137ms"))
        assertTrue("要说当前卡在什么场景：${reason.actual}", reason.actual.contains("SKILL_PHASE"))
    }

    /**
     * 要等的场景直接问 [Engine.requiredScene]，不在 app 层抄第二遍——抄了就会和
     * C1 守卫各自漂移，而它们说的必须是同一件事。这里换一种步型再验一次：
     * 如果报文里的场景是硬编码的（比如恒为 SKILL_PHASE），上一条会过、这一条会红。
     */
    @Test
    fun `要等的场景跟着步型走而不是写死`() {
        val card = QueueStep.TapCard(fgobot.script.AxisAction.Pick(slot = 1), ordinal = 1)
        val reason = stuckReason(0, card, Scene.SKILL_PHASE, 9_000L)
        assertTrue(reason.expected, reason.expected.contains("CARD_SELECT"))
        assertEquals(Engine.requiredScene(card), Scene.CARD_SELECT)
    }

    // ---- formatTurnCheck：回合数非阻塞校验的文案（spec §9） ------------------

    @Test
    fun `回合校验的三种结果各自可读`() {
        assertEquals("回合 引擎=2 屏幕=2 一致", formatTurnCheck(engineTurn = 2, onScreen = 2))
        assertEquals("回合 引擎=2 屏幕=3 不一致", formatTurnCheck(engineTurn = 2, onScreen = 3))
        assertEquals("回合 引擎=2 屏幕=? 未识别", formatTurnCheck(engineTurn = 2, onScreen = null))
    }

    /**
     * 引擎的回合号是**打进文案里的变量**，不是常量。上一条把三种分支钉死了，
     * 但它三次都用 `engineTurn = 2`——把 `$engineTurn` 写死成 2 仍然全绿。
     */
    @Test
    fun `回合校验的文案跟着引擎回合号走`() {
        assertEquals("回合 引擎=1 屏幕=1 一致", formatTurnCheck(engineTurn = 1, onScreen = 1))
        assertEquals("回合 引擎=3 屏幕=2 不一致", formatTurnCheck(engineTurn = 3, onScreen = 2))
    }
}

/**
 * `frameDiffOf` —— 主循环那一句帧间差异的取值规则。
 *
 * 抽成纯函数单独测（R31 的先例）：它原本写在 `run()` 的循环里，
 * 要 Android、要线程、要真的 `MediaProjection`，两条边界情形
 * （第一帧、旋转导致尺寸变化）在那里**根本测不到**——而它们恰恰是会崩的两条。
 */
class FrameDiffOfTest {

    private fun frame(w: Int, h: Int, fill: Int = 0) = Frame(w, h, IntArray(w * h) { fill })

    @Test
    fun `第一帧没有前一帧可比时当成在动`() {
        assertEquals(Double.POSITIVE_INFINITY, frameDiffOf(null, frame(64, 64)), 0.0)
    }

    @Test
    fun `尺寸变化时当成在动而不是抛异常`() {
        // 旋转会让采集画布换向。这里若直接调 meanAbsDiff 会抛 IllegalArgumentException，
        // 在主循环里就是一次崩溃——而正确的处置是「这一帧没法比，当成在动，多等一帧」。
        val d = frameDiffOf(frame(64, 64), frame(64, 32))
        assertEquals(Double.POSITIVE_INFINITY, d, 0.0)
    }

    @Test
    fun `尺寸相同时给出真实的帧间差异`() {
        // 两帧全黑 vs 全白：差异应当是满量程 255。
        val black = frame(64, 64, 0xFF000000.toInt())
        val white = frame(64, 64, 0xFFFFFFFF.toInt())
        assertEquals(255.0, frameDiffOf(black, white), 0.01)
        assertEquals(0.0, frameDiffOf(black, black), 1e-9)
    }
}

class FormatCardsTest {

    private fun card(slot: Int, t: CardType, conf: Float, noble: Boolean = false, owner: Int = Card.OWNER_UNKNOWN) =
        Card(slot, t, owner, noble, conf)

    @Test
    fun `五张命令卡与宝具卡都要列出卡型和置信度`() {
        val s = CardSnapshot(
            commandCards = listOf(
                card(1, CardType.BUSTER, 0.94f), card(2, CardType.ARTS, 0.91f),
                card(3, CardType.QUICK, 0.88f), card(4, CardType.BUSTER, 0.93f),
                card(5, CardType.ARTS, 0.90f),
            ),
            nobleCards = listOf(card(1, CardType.BUSTER, 0.92f, noble = true, owner = 3)),
        )
        assertEquals(
            "读卡 命令卡 1=红0.94 2=蓝0.91 3=绿0.88 4=红0.93 5=蓝0.90 | 宝具卡 槽3=红0.92",
            formatCards(s),
        )
    }

    /**
     * 子项目 E：归属要进读卡日志（E spec 第七节）。按从者选错卡时，这一行要分得清是**认错了人**
     * （`@3` 落在别人的卡上）、**认不准**（`@?`，本该停机）还是**规则写错了**（归属全对、选法不对）；
     * 分数一并打出来，离阈值多近一眼看得到。没做归属识别的卡（老轴）什么都不加，旧日志原样。
     *
     * 整串相等而不是 `contains`：`@3` 与 `@3(…)` 只差后缀，子串断言分不开「漏了分数」。
     */
    @Test
    fun `读卡日志显示归属`() {
        fun owned(slot: Int, t: CardType, conf: Float, owner: Int, score: Float) =
            Card(slot, t, owner, isNoble = false, confidence = conf, ownerScores = mapOf(3 to score))

        val s = CardSnapshot(
            commandCards = listOf(
                owned(1, CardType.BUSTER, 0.94f, owner = 3, score = 0.97f),
                owned(2, CardType.ARTS, 0.91f, owner = 3, score = 0.95f),
                owned(3, CardType.QUICK, 0.88f, owner = Card.OWNER_OTHER, score = 0.12f),
                owned(4, CardType.BUSTER, 0.93f, owner = 3, score = 0.91f),
                owned(5, CardType.ARTS, 0.90f, owner = Card.OWNER_AMBIGUOUS, score = 0.66f),
            ),
            nobleCards = emptyList(),
        )
        assertEquals(
            "读卡 命令卡 1=红0.94@3(3:0.97) 2=蓝0.91@3(3:0.95) 3=绿0.88@-(3:0.12) " +
                "4=红0.93@3(3:0.91) 5=蓝0.90@?(3:0.66) | 宝具卡 无",
            formatCards(s),
        )

        // 两张参考图：分数按场上位置从小到大排，与参考图截到的先后无关
        val two = CardSnapshot(
            commandCards = listOf(
                Card(1, CardType.QUICK, 2, isNoble = false, confidence = 0.80f, ownerScores = mapOf(3 to 0.21f, 2 to 0.93f)),
            ),
            nobleCards = emptyList(),
        )
        assertEquals("读卡 命令卡 1=绿0.80@2(2:0.93,3:0.21) | 宝具卡 无", formatCards(two))
    }

    /**
     * 小数点是逗号的系统语言（如德语）下，数字照样写成 `0.93`：归属分数本身用逗号隔开，
     * 默认 locale 会写成 `(2:0,93,3:0,21)`，拆不开。与 `CardResolver` 的停机报文同一口径（`Locale.ROOT`）。
     */
    @Test
    fun `读卡日志的数字不随系统语言变`() {
        val s = CardSnapshot(
            commandCards = listOf(
                Card(1, CardType.QUICK, 2, isNoble = false, confidence = 0.80f, ownerScores = mapOf(3 to 0.21f, 2 to 0.93f)),
            ),
            nobleCards = listOf(card(1, CardType.BUSTER, 0.92f, noble = true, owner = 3)),
        )
        val saved = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals("读卡 命令卡 1=绿0.80@2(2:0.93,3:0.21) | 宝具卡 槽3=红0.92", formatCards(s))
        } finally {
            java.util.Locale.setDefault(saved)
        }
    }

    @Test
    fun `没有宝具卡时明确写出来而不是留空`() {
        val s = CardSnapshot(
            commandCards = (1..5).map { card(it, CardType.QUICK, 0.8f) },
            nobleCards = emptyList(),
        )
        assertTrue("要说清是没有宝具卡：${formatCards(s)}", formatCards(s).endsWith("| 宝具卡 无"))
    }
}

class ShouldReportTurnCheckTest {

    @Test
    fun `场景不是 SKILL_PHASE 时不该打`() {
        assertFalse(shouldReportTurnCheck(Scene.ANIMATING, 1, 0))
    }

    @Test
    fun `回合号没变时不该重复打`() {
        assertFalse(shouldReportTurnCheck(Scene.SKILL_PHASE, 2, 2))
    }

    @Test
    fun `场景对、回合号变了时该打`() {
        assertTrue(shouldReportTurnCheck(Scene.SKILL_PHASE, 1, 0))
        assertTrue(shouldReportTurnCheck(Scene.SKILL_PHASE, 2, 1))
    }
}
