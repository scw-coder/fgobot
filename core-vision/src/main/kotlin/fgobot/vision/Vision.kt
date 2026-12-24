package fgobot.vision

/**
 * 选卡阶段的一次快照。
 *
 * **只在进入 `CARD_SELECT` 后读一次**，不是每帧读——命令卡在发牌后就固定了
 * （技能强制改写命令卡发生在进入选卡之前），重复读没有信息增量，只有代价。
 */
data class CardSnapshot(
    /**
     * 5 张命令卡。[DefaultVision.readCards] 仍填 [Card.OWNER_UNKNOWN]（只看这一帧认不出归属，总 spec §6.2.1）；
     * 有参考图时由 [CardOwnerMatcher.assignOwners] 另行填写。
     */
    val commandCards: List<Card>,
    /** 0~3 张宝具卡。`owner` 是槽位号，可靠。 */
    val nobleCards: List<Card>,
)

interface Vision {

    /** 每帧都调。只判场景，不读任何内容。 */
    fun detectScene(frame: Frame): Scene

    /** 只在进入 `CARD_SELECT` 后调一次。调用方负责保证场景确实是选卡。 */
    fun readCards(frame: Frame): CardSnapshot
}

/**
 * 默认识别实现。
 *
 * **无跨帧可变状态**——每次调用只依赖传入的这一帧。[onStage] 是构造注入的
 * 计时 sink，本身不持有状态，为 null 时（默认）除一次空判外没有额外开销。
 */
class DefaultVision(
    private val sceneDetector: SceneDetector = SceneDetector(),
    private val onStage: ((stage: String, elapsedNanos: Long) -> Unit)? = null,
) : Vision {

    private inline fun <T> stage(name: String, block: () -> T): T {
        val sink = onStage ?: return block()
        val began = System.nanoTime()
        val result = block()
        sink(name, System.nanoTime() - began)
        return result
    }

    override fun detectScene(frame: Frame): Scene = stage("detect") { sceneDetector.detect(frame) }

    override fun readCards(frame: Frame): CardSnapshot = CardSnapshot(
        commandCards = stage("cards") { readCommandCards(frame) },
        nobleCards = stage("noble") { NobleCardReader.readAll(frame) },
    )

    private fun readCommandCards(frame: Frame): List<Card> = (1..5).map { slot ->
        val (type, confidence) = CardTypeReader.readSlot(frame, slot)
        Card(
            slot = slot,
            type = type,
            owner = Card.OWNER_UNKNOWN,
            isNoble = false,
            confidence = confidence,
        )
    }
}

/**
 * 只读观察器专用的完整读取，**不进执行路径**。
 *
 * 它是 Plan 1 留下的调试工具（悬浮窗上实时显示识别结果），为了保住原有的
 * 展示信息量，仍然会调 [SkillReader] 与 [NpGaugeReader]。这不违反总 spec §2
 * 的「不得成为前置依赖」——观察器不做任何决策，删掉它执行引擎照跑不误。
 *
 * ### 分段计时覆盖不到这里额外调的这两个读取器
 *
 * `ObserveLoop(timing = true)` 打进 `fgobot.Timing` 的分段耗时，来自
 * [DefaultVision] 内部私有的 `stage(...)`，只包了 [Vision.detectScene] 与
 * [Vision.readCards] 这两个接口方法内部的调用。本函数是 [Vision] 的扩展
 * 函数而不是 [DefaultVision] 的成员——`ObserveLoop` 持有的字段类型是接口
 * `Vision`，够不着 `DefaultVision` 私有的 `stage`——所以这里对
 * [SkillReader.readAll] 与 [NpGaugeReader.readAll] 的两次调用是裸调用，
 * 不计时。
 *
 * 后果：`SKILL_PHASE` 帧的 `fgobot.Timing` 日志里不会出现 `np=`/`skills=`
 * 字段，不是丢了，是从来没打过——对着这份日志排查耗时的人如果没读到这段，
 * 会误以为这两步是免费的。拆分前的 `read()` 是 `DefaultVision` 自己的成员
 * 方法，这两段当时是计时的；这是 Task 4 这次拆分引入的已知代价，不是疏漏。
 *
 * 不去补的原因：分段计时是 Plan 2 Task 0 的一次性脚手架，555 帧基线已经
 * 写进 spec §2.2、定为本项目性能论断的唯一依据，它的活已经干完了；Task 12
 * 还会把 `timing` 改回 `false`。为一个即将关闭的工具去放宽 `stage` 的
 * 可见性、或者给这条调试专用通道穿一份计时参数，churn 换不来什么。
 */
fun Vision.readForDebug(frame: Frame): BattleState =
    when (val scene = detectScene(frame)) {
        Scene.CARD_SELECT -> {
            val snap = readCards(frame)
            BattleState(
                scene = scene,
                commandCards = snap.commandCards,
                nobleCards = snap.nobleCards,
                npGauges = NpGaugeReader.readAll(frame),
            )
        }
        Scene.SKILL_PHASE -> BattleState(
            scene = scene,
            skills = SkillReader.readAll(frame),
            npGauges = NpGaugeReader.readAll(frame),
        )
        else -> BattleState(scene = scene)
    }
