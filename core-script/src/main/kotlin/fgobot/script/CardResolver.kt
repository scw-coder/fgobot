package fgobot.script

import fgobot.vision.BattleConfig
import fgobot.vision.Card
import fgobot.vision.CardSnapshot
import fgobot.vision.CardType
import java.util.Locale

class CardNotFoundException(message: String) : Exception(message)

object CardResolver {

    /**
     * 置信度下限。总 spec §7：「识别置信度低于 0.7 时不动作」。
     *
     * 这条对通配符**同样生效**。放宽它等于允许引擎点一张自己都没看清的卡，
     * 那正是总 spec §4.3 要防的盲点。
     */
    val MIN_CONFIDENCE get() = BattleConfig.current.vision.cardConfidence

    /**
     * @param picked 本回合已点过的卡位。引擎自己记，不问画面（spec §5.4）
     * @return 命中的卡位，1..5
     */
    fun resolve(pick: AxisAction.Pick, snapshot: CardSnapshot, picked: Set<Int>): Int {
        pick.slot?.let { slot ->
            if (slot in picked) {
                throw CardNotFoundException(
                    "轴指定点卡位 $slot，但本回合已经点过它了——点已选中的卡在游戏里是取消选择"
                )
            }
            return slot
        }

        val rules = pick.rules
        require(rules.isNotEmpty()) { "pick 的 type 与 slot 必须二选一，AxisParser 应已拦下" }
        if (rules.any { it.servant != null }) checkOwnership(snapshot)

        val usable = snapshot.commandCards.filter { it.slot !in picked && it.confidence >= MIN_CONFIDENCE }
        for (rule in rules) {
            usable.firstOrNull { matches(rule, it) }?.let { return it.slot }
        }
        throw CardNotFoundException(describeFailure(pick, snapshot, picked))
    }

    /**
     * 依次模拟 picks（PickNoble 跳过、不占卡位），全部选得出返回 null，否则返回落空说明。
     *
     * 给先看牌用（E spec E4）：放技能前宝具通常没满，`pickNoble` 不模拟；宝具卡在独立的一行，
     * 不占命令卡的 1..5 卡位（与 `Engine` 里「只对 Pick 累加」同理），但占张序。
     * 其余 op 不是选卡，跳过、不计数。
     *
     * 落空说明：`第 N 张（<规则文本>）：<resolve 的异常消息>`，N 从 1 数，只数 `pick` 与 `pickNoble`。
     */
    fun simulate(picks: List<AxisAction>, snapshot: CardSnapshot): String? {
        var picked = emptySet<Int>()
        var ordinal = 0
        for (a in picks) {
            when (a) {
                is AxisAction.PickNoble -> ordinal++
                is AxisAction.Pick -> {
                    ordinal++
                    val slot = try {
                        resolve(a, snapshot, picked)
                    } catch (e: CardNotFoundException) {
                        return "第 $ordinal 张（${describe(a)}）：${e.message}"
                    }
                    picked = picked + slot
                }
                AxisAction.Attack, is AxisAction.Skill, is AxisAction.MasterSkill, is AxisAction.OrderChange,
                AxisAction.PeekCards -> Unit
            }
        }
        return null
    }

    /**
     * 给人看的选卡规则：`slot=4`，或 `type=BUSTER servant=3 否则[ANY servant=3]`（`orElse` 每条一个
     * `否则[…]`，按试的先后排）。停机报告（`HaltReport`）与 [simulate] 的落空说明共用这一份，
     * 先看牌落空和正式选卡落空写出来的规则才是同一个样子。
     */
    fun describe(pick: AxisAction.Pick): String {
        pick.slot?.let { return "slot=$it" }
        return buildString {
            append("type=${pick.type}")
            pick.servant?.let { append(" servant=$it") }
            pick.orElse.forEach { r ->
                append(" 否则[${r.type}")
                r.servant?.let { append(" servant=$it") }
                append("]")
            }
        }
    }

    private fun matches(rule: PickRule, card: Card): Boolean {
        if (rule.servant != null && card.owner != rule.servant) return false
        return when (rule.type) {
            PickType.ANY -> true
            PickType.BUSTER -> card.type == CardType.BUSTER
            PickType.ARTS -> card.type == CardType.ARTS
            PickType.QUICK -> card.type == CardType.QUICK
        }
    }

    /**
     * 按从者选卡之前，五张命令卡的归属都要是确定的（E spec E1）。
     *
     * 查全部五张，不只是未点的、也不只是本条规则会命中的：认不准的那张可能正是主 C 的卡，
     * 只看「命中的卡」等于拿一张不知道是谁的卡去赌「反正没选它」。
     */
    private fun checkOwnership(snapshot: CardSnapshot) {
        val cards = snapshot.commandCards
        val ambiguous = cards.filter { it.owner == Card.OWNER_AMBIGUOUS }
        if (ambiguous.isNotEmpty()) {
            val scores = cards.joinToString(", ") { "卡位${it.slot}=${it.type} ${scoresText(it)}" }
            throw CardNotFoundException(
                "认不准：卡位${ambiguous.joinToString("、") { "${it.slot}" }} 的归属落在模糊区间，" +
                    "按从者选卡不能猜。各卡相似度：$scores"
            )
        }
        val unknown = cards.filter { it.owner == Card.OWNER_UNKNOWN }
        if (unknown.isNotEmpty()) {
            throw CardNotFoundException(
                "没有做归属识别：按从者选卡要知道每张卡是谁的，但卡位${unknown.joinToString("、") { "${it.slot}" }} " +
                    "的归属未识别（没取到参考图，或读卡后没跑归属识别），不能猜"
            )
        }
    }

    /** `3号:0.70 1号:0.12`，按位置升序；没做归属识别时为「无」。Locale.ROOT 的理由见 [describeFailure]。 */
    private fun scoresText(c: Card): String =
        if (c.ownerScores.isEmpty()) {
            "无"
        } else {
            c.ownerScores.toSortedMap().entries.joinToString(" ") { (pos, score) ->
                String.format(Locale.ROOT, "%d号:%.2f", pos, score)
            }
        }

    private fun ownerTag(c: Card): String {
        val verdict = when (c.owner) {
            in 1..3 -> "${c.owner}号"
            Card.OWNER_OTHER -> "非指名"
            Card.OWNER_AMBIGUOUS -> return "[认不准 ${scoresText(c)}]"
            else -> return ""
        }
        return if (c.ownerScores.isEmpty()) "[$verdict]" else "[$verdict ${scoresText(c)}]"
    }

    private fun describeFailure(pick: AxisAction.Pick, snapshot: CardSnapshot, picked: Set<Int>): String {
        val faces = snapshot.commandCards.joinToString(", ") { c ->
            buildString {
                append("卡位${c.slot}=")
                append(c.type)
                append(String.format(Locale.ROOT, "(置信度%.2f)", c.confidence))
                append(ownerTag(c))
                if (c.slot in picked) append("[已点]")
                if (c.confidence < MIN_CONFIDENCE) append("[置信度不足]")
            }
        }
        // 老轴（单条、不带 servant 的规则）沿用原来的说法，报文不变
        val only = pick.rules.singleOrNull()?.takeIf { it.servant == null }
        val what = when {
            only == null -> "按「${describe(pick)}」找不到可点的卡"
            only.type == PickType.ANY -> "没有可点的卡"
            else -> "找不到 ${only.type} 卡"
        }
        return "$what。当时牌面：$faces；已点卡位：${picked.sorted()}"
    }
}
