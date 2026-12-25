package fgobot.app

import fgobot.input.InputInjector
import fgobot.script.Axis
import fgobot.script.AxisAction
import fgobot.script.PickType
import fgobot.script.ResolveResult
import fgobot.script.ServantRef
import fgobot.script.TapPoint
import fgobot.script.TurnSpec
import fgobot.script.resolveByName
import fgobot.vision.Card
import fgobot.vision.CardSnapshot
import fgobot.vision.CardType
import fgobot.vision.Frame
import fgobot.vision.NameMatcher
import fgobot.vision.NameTemplate
import fgobot.vision.Roi
import fgobot.vision.Rois
import fgobot.vision.Scene
import fgobot.vision.TeamBarNames
import fgobot.vision.Vision
import fgobot.vision.crop
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [BattleLoop] 本身（不是它抽出来的纯函数）的集成测试。
 *
 * ### 为什么现在能测了
 *
 * Task 7 复审 round 2 授权尝试 `testOptions.unitTests.isReturnDefaultValues = true`
 * （见 `app/build.gradle.kts`）：`android.util.Log` 之前在纯 JVM 单测里调用会直接抛
 * `RuntimeException`（"Method ... not mocked"），这正是本项目至今没有任何 `BattleLoop`
 * 集成测试的真正技术原因——不只是"碰真实时钟"。开了这个开关后 `Log.*` 改为返回默认值，
 * `runLoop` 第一次可以被真实驱动。
 *
 * `ScreenCapturer`/`InputInjector`/`Vision` 都是纯 Kotlin 接口，用假实现即可；
 * `LineupCheck` 不是接口（是 `class`，不可继承），所以用真实的 `LineupCheck` +
 * 合成帧（往三个槽的名字框里烤不同图案）+ 从同一帧裁出的模板，让 `NameMatcher`
 * 对每个槽给出可控的、确定性的结果——不依赖真实截图或标定分数。
 *
 * `BattleLoop.start()` 起一个真实线程、`FRAME_INTERVAL_MS=100ms` 真实 sleep，
 * 所以这里的测试有真实的（虽然很短的）墙钟等待，不是纯函数测试那种即时断言。
 */
class BattleLoopIntegrationTest {

    @get:Rule val tmp = TemporaryFolder()

    private class FakeScreenCapturer(private val frame: Frame) : ScreenCapturer {
        override fun start() = true
        override fun capture(): Frame? = frame
        override fun stop() {}
    }

    private class FakeInputInjector : InputInjector {
        val tapCount = AtomicInteger(0)
        override fun tap(nx: Float, ny: Float): Boolean {
            tapCount.incrementAndGet()
            return true
        }
    }

    private class FixedSceneVision(private val scene: Scene) : Vision {
        override fun detectScene(frame: Frame): Scene = scene
        override fun readCards(frame: Frame): CardSnapshot = CardSnapshot(emptyList(), emptyList())
    }

    /** 往三个槽的名字框里烤各不相同的图案，其余区域纯黑——2376x1080 匹配参考分辨率。 */
    private fun syntheticFrame(): Frame {
        val width = 2376
        val height = 1080
        val pixels = IntArray(width * height) { 0xFF000000.toInt() }
        for (slot in 1..3) {
            val r = TeamBarNames.roi(slot).toPixels(width, height)
            for (dy in 0 until r.height) {
                for (dx in 0 until r.width) {
                    val v = (dx * (17 + slot * 41) + dy * (31 + slot * 53)) and 0xFF
                    val argb = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                    pixels[(r.top + dy) * width + (r.left + dx)] = argb
                }
            }
        }
        return Frame(width, height, pixels)
    }

    /** 从 [frame] 自身裁出三个槽的模板，`names[i]` 是槽 i+1 的官方名——保证自匹配成立。 */
    private fun lineupCheckThatMatches(frame: Frame, names: List<String>): LineupCheck {
        val index = DisplayNameIndex(
            File("src/main/assets/servants.tsv").readText(),
            File("src/main/assets/display-names.tsv").readText(),
        )
        val templates = names.mapIndexed { i, name -> NameTemplate(name, frame.crop(TeamBarNames.roi(i + 1))) }
        return LineupCheck(NameMatcher(templates), NameTemplateStore(File(tmp.root, "nt")), index, ocr = null)
    }

    private fun axisOf(vararg labels: String) = Axis(
        "t",
        labels.mapIndexed { i, l -> ServantRef(i + 1, l) },
        listOf(TurnSpec(listOf(AxisAction.Attack))),
    )

    private class Recorded {
        var haltCalls = 0
        var haltReport: String? = null
    }

    private fun runAgainstMismatch(waitMs: Long = 500): Pair<Recorded, FakeInputInjector> {
        val frame = syntheticFrame()
        val lineupCheck = lineupCheckThatMatches(frame, listOf("太公望", "布狄卡", "赤兔马"))
        val injector = FakeInputInjector()
        val recorded = Recorded()

        val loop = BattleLoop(
            capturer = FakeScreenCapturer(frame),
            injector = injector,
            axis = axisOf("A", "B", "C"), // 与 lineupCheck 认出来的名字完全不同 -> Mismatch
            vision = FixedSceneVision(Scene.SKILL_PHASE),
            lineupCheck = lineupCheck,
            onToast = {},
            onStatus = {},
            onFinished = {},
            onHalt = { report, _ -> recorded.haltCalls++; recorded.haltReport = report },
        )

        loop.start()
        // 阵容核对只在首帧触发；正确实现下 Halted 分支会立刻 return，工作线程自己退出。
        Thread.sleep(waitMs)
        loop.stop()
        return recorded to injector
    }

    /**
     * **全任务最安全攸关的一条，端到端版本**：阵容对不上时，`BattleLoop` 必须真的
     * 停机、**一枪都不发**。之前只能在抽出来的 [LineupOutcomeHandler] 上断言
     * "副作用被调用了"；这里第一次能断言"整条 `runLoop` 接线接对了"。
     */
    @Test
    fun `Mismatch 时真的停机且一枪不发`() {
        val (recorded, injector) = runAgainstMismatch()
        assertEquals("onHalt 必须恰好被调用一次", 1, recorded.haltCalls)
        assertTrue("报文要点名对不上", recorded.haltReport?.contains("阵容与轴对不上") == true)
        assertEquals("Mismatch 时绝不能有任何点击派发出去", 0, injector.tapCount.get())
    }

    private class TappedPoint {
        var nx: Float? = null
        var ny: Float? = null
    }

    private class RecordingInputInjector : InputInjector {
        val tapped = TappedPoint()
        var tapCount = 0
        override fun tap(nx: Float, ny: Float): Boolean {
            tapCount++
            tapped.nx = nx
            tapped.ny = ny
            return true
        }
    }

    /**
     * 复审 round 2 点名的 M5：`Resolved` 分支丢弃 `axis = result.axis` 与游标换装，
     * 阵容重映射静默失效。
     *
     * 场上槽 1/2 与轴声明的顺序**互换**（场上槽 1 是"布狄卡"、槽 2 是"太公望"，
     * 轴声明 pos=1"太公望"/pos=2"布狄卡"）——`resolveByName` 应该把轴里
     * `servant=1`（声明序号，指"太公望"）重写成场上槽 2。轴只有一个动作：
     * `Skill(servant=1, slot=1)`，编译后是 `TapSkill(servant=1, slot=1)`，
     * 点击坐标经 `TapPlanner`/`Rois.servantSkill(servant, slot)` 算出——`servant`
     * 参数直接决定横坐标，重映射生效与否在**点击坐标**上有肉眼可辨的差异，
     * 不需要深入 `Cursor`/`QueueStep` 的内部结构就能从外部断言。
     *
     * 重映射生效：应该点到 `Rois.servantSkill(2, 1)`（场上槽 2 的技能 1）；
     * 静默失效（M5）：会误点到 `Rois.servantSkill(1, 1)`（场上槽 1，其实是"布狄卡"，
     * 不是轴想要的"太公望"）。
     */
    @Test
    fun `Resolved 后真的按重映射的槽位点击，而不是沿用重映射前的坐标`() {
        val frame = syntheticFrame()
        // 场上：槽1=布狄卡，槽2=太公望，槽3=赤兔马（与轴声明的 1/2 顺序互换）
        val lineupCheck = lineupCheckThatMatches(frame, listOf("布狄卡", "太公望", "赤兔马"))
        val injector = RecordingInputInjector()
        val axis = Axis(
            "t",
            listOf(ServantRef(1, "太公望"), ServantRef(2, "布狄卡"), ServantRef(3, "赤兔马")),
            listOf(TurnSpec(listOf(AxisAction.Skill(servant = 1, slot = 1, target = null)))),
        )

        val loop = BattleLoop(
            capturer = FakeScreenCapturer(frame),
            injector = injector,
            axis = axis,
            vision = FixedSceneVision(Scene.SKILL_PHASE),
            lineupCheck = lineupCheck,
            onToast = {},
            onStatus = {},
            onFinished = {},
            onHalt = { _, _ -> },
        )

        loop.start()
        // 需要熬过静置窗口（画面稳定若干帧）才会真的点，给够时间。
        var waited = 0L
        while (injector.tapCount == 0 && waited < 5_000L) {
            Thread.sleep(100)
            waited += 100
        }
        loop.stop()

        assertTrue("等了 ${waited}ms 都没点出去，场景/静置设置可能有问题", injector.tapCount > 0)
        val expected = Rois.servantSkill(2, 1)
        val expectedCenter = expected.x + expected.w / 2
        val wrongIfNotRemapped = Rois.servantSkill(1, 1)
        val wrongCenter = wrongIfNotRemapped.x + wrongIfNotRemapped.w / 2
        assertNotEquals(
            "servant=1/2 的技能坐标必须不同，否则这条测试本身分辨不出重映射生效与否",
            expectedCenter, wrongCenter,
        )
        assertEquals(
            "阵容重映射之后，轴里声明的 servant=1（太公望）应该点场上槽 2 的技能位置",
            expectedCenter, injector.tapped.nx!!, 1e-4f,
        )
    }

    /**
     * 子项目 A：会话第二局起 `lineupCheck = null`——不核对、直接按传进来的轴跑。用 Mismatch 那一套（场上的
     * 名字与轴对不上）：传了核对就停机一枪不发（上一条），不传就照轴点。
     */
    @Test
    fun `不传阵容核对时不核对直接按轴跑`() {
        val frame = syntheticFrame()
        val injector = FakeInputInjector()
        val halts = CopyOnWriteArrayList<String>()
        val loop = BattleLoop(
            capturer = FakeScreenCapturer(frame),
            injector = injector,
            axis = axisOf("A", "B", "C"),
            vision = FixedSceneVision(Scene.SKILL_PHASE),
            lineupCheck = null,
            onToast = {},
            onStatus = {},
            onFinished = {},
            onHalt = { report, _ -> halts += report },
        )
        loop.start()
        var waited = 0L
        while (injector.tapCount.get() == 0 && halts.isEmpty() && waited < 5_000L) {
            Thread.sleep(50)
            waited += 50
        }
        loop.stop()
        assertEquals("不核对就不会因阵容停机：$halts", emptyList<String>(), halts)
        assertTrue("应照轴点出「攻击」", injector.tapCount.get() > 0)
    }

    /**
     * 核对通过（Resolved）时把重写后的轴回调**一次**（会话记下它给后续局用）；之后同局的帧不再回调。
     * 场上槽 1/2 与轴声明顺序互换，重写后的轴与原轴不同。
     */
    @Test
    fun `核对通过时回调一次重写后的轴`() {
        val frame = syntheticFrame()
        val lineupCheck = lineupCheckThatMatches(frame, listOf("布狄卡", "太公望", "赤兔马"))
        val injector = RecordingInputInjector()
        val axis = Axis(
            "t",
            listOf(ServantRef(1, "太公望"), ServantRef(2, "布狄卡"), ServantRef(3, "赤兔马")),
            listOf(TurnSpec(listOf(AxisAction.Skill(servant = 1, slot = 1, target = null)))),
        )
        val resolved = CopyOnWriteArrayList<Axis>()
        val loop = BattleLoop(
            capturer = FakeScreenCapturer(frame),
            injector = injector,
            axis = axis,
            vision = FixedSceneVision(Scene.SKILL_PHASE),
            lineupCheck = lineupCheck,
            onToast = {},
            onStatus = {},
            onFinished = {},
            onHalt = { _, _ -> },
            onAxisResolved = { resolved += it },
        )
        loop.start()
        var waited = 0L
        while (injector.tapCount == 0 && waited < 5_000L) {
            Thread.sleep(100)
            waited += 100
        }
        Thread.sleep(300) // 再多跑几帧：核对只跑一次，回调也只该有一次
        loop.stop()
        assertEquals("回调恰好一次：$resolved", 1, resolved.size)
        val expected = (resolveByName(axis, listOf("布狄卡", "太公望", "赤兔马")) as ResolveResult.Resolved).axis
        assertEquals(expected, resolved.single())
        assertNotEquals(axis, resolved.single())
    }

    // ---- 子项目 E：runLoop 里那几行接线 ----------------------------------------------
    //
    // 参考图存进主循环、读卡时拿它填归属、「技能加速」开关进编译——这几样都写在 runLoop 的局部变量与
    // lambda 里，抽出去的纯函数（FrameProcessor / LineupOutcomeHandler / CardOwnerMatcher）各自测得再足，
    // 也测不到「runLoop 真的把它们接上了」。下面两条从外面驱动整条循环，只看点了哪里、停没停机。

    /** 场景按「已经点了几下」走：点了 n 下之后场景是 `scenes[n]`，点得比列表长就停在最后一个。 */
    private class ScriptedVision(
        private val taps: () -> Int,
        private val scenes: List<Scene>,
        private val cards: CardSnapshot = CardSnapshot(emptyList(), emptyList()),
    ) : Vision {
        override fun detectScene(frame: Frame): Scene = scenes[minOf(taps(), scenes.lastIndex)]
        override fun readCards(frame: Frame): CardSnapshot = cards
    }

    private class TapLog : InputInjector {
        val points = CopyOnWriteArrayList<TapPoint>()
        override fun tap(nx: Float, ny: Float): Boolean {
            points += TapPoint(nx, ny)
            return true
        }
    }

    private fun centerOf(r: Roi) = TapPoint(r.x + r.w / 2, r.y + r.h / 2)

    private fun assertTappedAt(what: String, expected: TapPoint, actual: TapPoint) {
        assertEquals("$what 的横坐标", expected.nx, actual.nx, 1e-4f)
        assertEquals("$what 的纵坐标", expected.ny, actual.ny, 1e-4f)
    }

    private fun unresolvableLineup() = LineupCheck(
        NameMatcher(emptyList()),
        NameTemplateStore(File(tmp.root, "nt-empty")),
        DisplayNameIndex(
            File("src/main/assets/servants.tsv").readText(),
            File("src/main/assets/display-names.tsv").readText(),
        ),
        ocr = null,
    )

    /** 跑到点满 [wanted] 下、停机、或者 [timeoutMs] 到点为止，返回点过的位置与停机报文。 */
    private fun runUntil(
        frame: Frame,
        axis: Axis,
        lineupCheck: LineupCheck,
        scenes: List<Scene>,
        wanted: Int,
        speedUp: Boolean = false,
        cards: CardSnapshot = CardSnapshot(emptyList(), emptyList()),
        timeoutMs: Long = 8_000L,
    ): Pair<List<TapPoint>, List<String>> {
        val injector = TapLog()
        val halts = CopyOnWriteArrayList<String>()
        val loop = BattleLoop(
            capturer = FakeScreenCapturer(frame),
            injector = injector,
            axis = axis,
            vision = ScriptedVision({ injector.points.size }, scenes, cards),
            lineupCheck = lineupCheck,
            onToast = {},
            onStatus = {},
            onFinished = {},
            onHalt = { report, _ -> halts += report },
            speedUp = speedUp,
        )
        loop.start()
        var waited = 0L
        while (injector.points.size < wanted && halts.isEmpty() && waited < timeoutMs) {
            Thread.sleep(50)
            waited += 50
        }
        loop.stop()
        return injector.points.toList() to halts.toList()
    }

    /**
     * 「技能加速」开关要接进主循环的**两处**编译：开局那一次（阵容认不出、退回按槽位跑时一直用它），
     * 和阵容核对通过后的重编译（[LineupOutcomeHandler] 的构造参数）。任漏一处，走那条路的局整局一个
     * 加速步都没有——不报错、不停机，只是悄悄变慢。`LineupOutcomeHandlerTest` 只盖得住后一处的内部。
     *
     * 点技能之前是 SKILL_PHASE，点完是 ANIMATING：无目标技能的期待（离开 SKILL_PHASE）满足后，
     * 加速步在 ANIMATING 上点第二下，落点是 `Rois.SPEED_UP_TAP`。
     */
    @Test
    fun `开加速时阵容核对通过与否都会点加速`() {
        val frame = syntheticFrame()
        val names = listOf("太公望", "布狄卡", "赤兔马")
        val axis = Axis(
            "t",
            names.mapIndexed { i, n -> ServantRef(i + 1, n) },
            listOf(TurnSpec(listOf(AxisAction.Skill(servant = 1, slot = 1)))),
        )
        val paths = listOf("阵容核对通过" to lineupCheckThatMatches(frame, names), "阵容认不出" to unresolvableLineup())
        for ((path, check) in paths) {
            val (taps, halts) = runUntil(
                frame, axis, check, listOf(Scene.SKILL_PHASE, Scene.ANIMATING), wanted = 2, speedUp = true,
            )
            assertEquals("$path：不该停机，实际 $halts", emptyList<String>(), halts)
            assertEquals("$path：点完技能要接着点加速，实际点了 $taps", 2, taps.size)
            assertTappedAt("$path：第二下", centerOf(Rois.SPEED_UP_TAP), taps[1])
        }
    }

    /**
     * 往 [frame] 的 [roi]（外扩 8px，盖住 `CardOwnerMatcher` 算梯度时外扩的 5px）里画同一幅灰度花纹，
     * 花纹按相对 [roi] 左上角的坐标算——画在两处的同一幅花纹，梯度场逐点相同。
     */
    private fun paintPattern(frame: Frame, roi: Roi) {
        val r = roi.toPixels(frame.width, frame.height)
        val pad = 8
        for (dy in -pad until r.height + pad) {
            for (dx in -pad until r.width + pad) {
                val v = (((dx + 16) * 37) xor ((dy + 16) * 91)) and 0xFF
                frame.pixels[(r.top + dy) * frame.width + (r.left + dx)] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
    }

    /**
     * 带归属规则的轴：开局点 1 号头像 → 在状态窗上截参考图 → 点窗外关窗 → 攻击 → 读卡**拿参考图填归属** →
     * 按归属选卡。哪一段没接上都会停机：截参考图的 lambda 还是默认的 `{ false }`，停在「截到 1 号从者的
     * 参考图」；截到了却没存进主循环、或读卡时没把它交给 `assignOwners`，停在选卡（五张卡全是没做归属识别）。
     *
     * 合成帧：状态窗卡图区与第 3 张命令卡的眼部条带画同一幅花纹（模板落在参考区左上角，相似度接近 1），
     * 其余全黑（梯度为 0，相似度记 −1，判「不是他的」）。所以 1 号的卡只有第 3 张——`pick servant=1`
     * 点到第 3 张，而不是最左边那张。
     */
    @Test
    fun `带归属规则的轴截到参考图并按归属选卡`() {
        val frame = Frame(2376, 1080, IntArray(2376 * 1080) { 0xFF000000.toInt() })
        paintPattern(frame, Rois.DETAIL_ART_REF)
        paintPattern(frame, Rois.ownerTemplate(3))
        val axis = Axis(
            "t",
            listOf(ServantRef(1, "A"), ServantRef(2, "B"), ServantRef(3, "C")),
            listOf(TurnSpec(listOf(AxisAction.Attack, AxisAction.Pick(type = PickType.ANY, servant = 1)))),
        )
        val hand = CardSnapshot(
            commandCards = (1..5).map { Card(it, CardType.BUSTER, Card.OWNER_UNKNOWN, isNoble = false, confidence = 0.9f) },
            nobleCards = emptyList(),
        )

        val (taps, halts) = runUntil(
            frame, axis, unresolvableLineup(),
            // 头像 → 状态窗；点窗外 → 技能界面；攻击 → 选卡
            scenes = listOf(Scene.SKILL_PHASE, Scene.SERVANT_DETAIL, Scene.SKILL_PHASE, Scene.CARD_SELECT),
            wanted = 4,
            cards = hand,
        )

        assertEquals("不该停机，实际 $halts", emptyList<String>(), halts)
        assertEquals("头像、关窗、攻击、选卡四下，实际 $taps", 4, taps.size)
        assertTappedAt("第一下（1 号头像）", centerOf(Rois.servantPortrait(1)), taps[0])
        assertTappedAt("第二下（状态窗左侧空白）", centerOf(Rois.DETAIL_CLOSE), taps[1])
        assertTappedAt("第三下（攻击）", centerOf(Rois.ANCHOR_ATTACK), taps[2])
        assertTappedAt("第四下（1 号的卡 = 第 3 张）", centerOf(Rois.commandCard(3)), taps[3])
    }

    private class RecordingChannels : InputInjector {
        val toastTexts = mutableListOf<String>()
        val statusTexts = mutableListOf<String>()
        override fun tap(nx: Float, ny: Float): Boolean = true
    }

    @Test
    fun `Unresolvable 的一次性提示真的接在 onToast 上，不是 onStatus`() {
        val frame = syntheticFrame()
        val index = DisplayNameIndex(
            File("src/main/assets/servants.tsv").readText(),
            File("src/main/assets/display-names.tsv").readText(),
        )
        // 没有模板、没有 OCR：三个槽必然全部认不出来 -> Unresolvable
        val lineupCheck = LineupCheck(NameMatcher(emptyList()), NameTemplateStore(File(tmp.root, "nt")), index, ocr = null)
        val channels = RecordingChannels()

        val loop = BattleLoop(
            capturer = FakeScreenCapturer(frame),
            injector = channels,
            axis = axisOf("A", "B", "C"),
            vision = FixedSceneVision(Scene.SKILL_PHASE),
            lineupCheck = lineupCheck,
            onToast = { channels.toastTexts += it },
            onStatus = { channels.statusTexts += it },
            onFinished = {},
            onHalt = { _, _ -> },
        )

        loop.start()
        Thread.sleep(500)
        loop.stop()

        assertTrue(
            "onToast 必须收到过认不出的提示，实际收到 ${channels.toastTexts}",
            channels.toastTexts.contains("名字认不出，按槽位跑"),
        )
        assertTrue(
            "onStatus 绝不能收到这条一次性提示——它是 onToast 的通道，混进 onStatus 就等于" +
                "回到了会被回合校验覆盖掉的老问题，实际 onStatus 收到 ${channels.statusTexts}",
            channels.statusTexts.none { it == "名字认不出，按槽位跑" },
        )
    }
    @Test
    fun `真实战斗循环在出卡演出降频并在下一回合恢复快采样`() {
        val pixels = Frame(2376, 1080, IntArray(2376 * 1080) { 0xff223344.toInt() })
        val tapCount = AtomicInteger()
        val resume = java.util.concurrent.atomic.AtomicBoolean(false)
        val slowFrames = java.util.concurrent.CountDownLatch(2)
        val finished = java.util.concurrent.CountDownLatch(1)
        val failures = CopyOnWriteArrayList<String>()
        val seen = CopyOnWriteArrayList<Pair<Long, Scene>>()
        val input = object : InputInjector {
            override fun tap(nx: Float, ny: Float): Boolean { tapCount.incrementAndGet(); return true }
        }
        val vision = object : Vision {
            override fun detectScene(frame: Frame): Scene {
                val scene = when {
                    tapCount.get() == 0 -> Scene.SKILL_PHASE
                    tapCount.get() < 4 -> Scene.CARD_SELECT
                    tapCount.get() >= 5 -> Scene.BATTLE_END
                    resume.get() -> Scene.SKILL_PHASE
                    else -> Scene.ANIMATING
                }
                val now = System.nanoTime()
                val last = seen.lastOrNull()
                if (scene == Scene.ANIMATING && last?.second == Scene.ANIMATING && (now - last.first) / 1_000_000 >= 200) slowFrames.countDown()
                seen += now to scene
                return scene
            }
            override fun readCards(frame: Frame) = CardSnapshot(
                (1..5).map { Card(it, CardType.BUSTER, Card.OWNER_UNKNOWN, false, 1f) }, emptyList(),
            )
        }
        val axis = Axis("cadence", (1..3).map { ServantRef(it, "s"+it) }, listOf(
            TurnSpec(listOf(AxisAction.Attack, AxisAction.Pick(slot = 1), AxisAction.Pick(slot = 2), AxisAction.Pick(slot = 3))),
            TurnSpec(listOf(AxisAction.Skill(1, 1))),
        ))
        val loop = BattleLoop(FakeScreenCapturer(pixels), input, axis, vision = vision, lineupCheck = null,
            onToast = {}, onStatus = {}, onFinished = { finished.countDown() },
            onHalt = { report, _ -> failures += report; finished.countDown() })
        try {
            loop.start()
            assertTrue("长演出应出现 250 ms 采样", slowFrames.await(8, java.util.concurrent.TimeUnit.SECONDS))
            val resumedAt = System.nanoTime()
            resume.set(true)
            assertTrue(finished.await(3, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(failures.toString(), failures.isEmpty())
            assertEquals("攻击+三张卡+下一回合技能", 5, tapCount.get())
            val active = seen.filter { it.first >= resumedAt && it.second == Scene.SKILL_PHASE }
            assertTrue(active.size >= 2)
            val interval = (active[1].first - active[0].first) / 1_000_000
            assertTrue("技能界面应恢复 100 ms 采样，实际 "+interval, interval in 80L..240L)
        } finally { loop.stop() }
    }
}
