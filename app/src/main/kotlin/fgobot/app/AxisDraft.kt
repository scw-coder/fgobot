package fgobot.app

import fgobot.script.Axis
import fgobot.script.AxisAction
import fgobot.script.AxisParser
import fgobot.script.PickRule
import fgobot.script.PickType
import fgobot.script.ServantRef
import fgobot.script.TurnSpec

/** 一个合法的最小新轴：1 个回合、3 个 `pos=1..3`、label 为空的从者。 */
fun newAxis(name: String): Axis =
    Axis(name = name, servants = (1..3).map { ServantRef(it, "") }, turns = listOf(newTurn()))

/**
 * 一个合法的最小新回合：`attack` + 3 个 `pick(ANY)`。
 *
 * 直接生成完整结构而不是空回合，是「让非法状态无法表示」的具体做法——
 * 空回合过不了 `AxisParser`（没有 attack、选卡不是 3 个）。
 */
fun newTurn(): TurnSpec = TurnSpec(
    listOf(AxisAction.Attack) + List(CARD_SLOTS) { AxisAction.Pick(type = PickType.ANY) }
)

/** 每回合的选卡槽数，由 `AxisParser`「attack 之后恰好 3 个」强制。 */
const val CARD_SLOTS = 3

fun addTurn(axis: Axis, at: Int): Axis {
    require(at in 0..axis.turns.size) { "回合插入位置越界：$at，当前 ${axis.turns.size} 个回合" }
    val turns = axis.turns.toMutableList().apply { add(at, newTurn()) }
    return requireValid(axis.copy(turns = turns))
}

fun removeTurn(axis: Axis, index: Int): Axis {
    require(index in axis.turns.indices) { "回合下标越界：$index，当前 ${axis.turns.size} 个回合" }
    require(axis.turns.size > 1) { "至少要保留一个回合——AxisParser 不收空轴" }
    return requireValid(axis.copy(turns = axis.turns.filterIndexed { i, _ -> i != index }))
}

/**
 * 该回合 `attack` 之前的技能类动作（技能 / 御主技能 / 换人），**不含先看牌**。下标从这个子列表算起。
 *
 * 先看牌不算技能区的一行：它在界面上是回合标题下的勾选框（[setPeekCards]），位置由 [rebuild]
 * 固定在最前。算进来的话，技能行的下标会随勾选框错一位，界面上的 ↑ 还能把技能挪到先看牌
 * 前面——那样先看牌就不再是「放技能之前」看了（子项目 E Task 5 评审）。
 */
fun skillActionsOf(axis: Axis, turn: Int): List<AxisAction> =
    axis.turns[requireTurn(axis, turn)].actions.take(attackIndexOf(axis, turn))
        .filter { it !is AxisAction.PeekCards }

/** 该回合 `attack` 之后的 [CARD_SLOTS] 个选卡动作。下标从这个子列表算起。 */
fun cardSlotsOf(axis: Axis, turn: Int): List<AxisAction> =
    axis.turns[requireTurn(axis, turn)].actions.drop(attackIndexOf(axis, turn) + 1)

fun addSkillAction(axis: Axis, turn: Int, action: AxisAction): Axis {
    requireSkillLike(action)
    return requireValid(replaceSkillActions(axis, turn, skillActionsOf(axis, turn) + action))
}

fun removeSkillAction(axis: Axis, turn: Int, index: Int): Axis {
    val cur = skillActionsOf(axis, turn)
    require(index in cur.indices) { "技能区下标越界：$index，当前 ${cur.size} 条" }
    return requireValid(replaceSkillActions(axis, turn, cur.filterIndexed { i, _ -> i != index }))
}

fun moveSkillAction(axis: Axis, turn: Int, from: Int, to: Int): Axis {
    val cur = skillActionsOf(axis, turn).toMutableList()
    require(from in cur.indices) { "技能区下标越界：from=$from，当前 ${cur.size} 条" }
    require(to in cur.indices) { "技能区下标越界：to=$to，当前 ${cur.size} 条" }
    cur.add(to, cur.removeAt(from))
    return requireValid(replaceSkillActions(axis, turn, cur))
}

fun setCardSlot(axis: Axis, turn: Int, slot: Int, action: AxisAction): Axis {
    require(slot in 0 until CARD_SLOTS) { "选卡槽下标越界：$slot，只有 $CARD_SLOTS 个槽" }
    require(action is AxisAction.Pick || action is AxisAction.PickNoble) {
        "选卡槽只能放 pick 或 pickNoble，实际是 $action"
    }
    val slots = cardSlotsOf(axis, turn).toMutableList().also { it[slot] = action }
    return requireValid(rebuild(axis, turn, skillActionsOf(axis, turn), slots))
}

// ---- 子项目 E：先看牌与按从者选卡（E spec E3、E4）----

/** 该回合开没开先看牌。 */
fun hasPeekCards(axis: Axis, turn: Int): Boolean =
    axis.turns[requireTurn(axis, turn)].actions.any { it is AxisAction.PeekCards }

/**
 * 开 / 关该回合的先看牌（界面上回合标题下那个勾选框）。开：放在本回合第一个——先看牌就是为了
 * 在放任何技能之前，主 C 没卡就停下（E spec E4）；关：删掉。已经是这个值就原样返回。
 */
fun setPeekCards(axis: Axis, turn: Int, enabled: Boolean): Axis {
    if (hasPeekCards(axis, turn) == enabled) return requireValid(axis)
    return requireValid(rebuild(axis, turn, skillActionsOf(axis, turn), cardSlotsOf(axis, turn), peek = enabled))
}

/**
 * 按卡型选卡只在这个场上位置（1..3）的从者的卡里找；`null` 是任意从者（E spec E3）。
 *
 * 按卡位选卡没有「谁的卡」可言（`AxisParser` 不收 `slot` 带 `servant`），传进来就抛——界面上
 * 按卡位的那一行根本没有从者选择器，走到这里是编辑器的 bug。`servant` 的范围不在这里查，
 * 理由同 [requireValid]：交给随后的 [setCardSlot]。
 */
fun withServant(pick: AxisAction.Pick, servant: Int?): AxisAction.Pick {
    requireByType(pick, "从者")
    return pick.copy(servant = servant)
}

/**
 * 换掉「否则」规则表：主规则找不到时按顺序再试的那几条（E spec E3）。按卡位选卡不能带，
 * 理由同 [withServant]。增删改其中一条由界面算好整张表再传进来。
 */
fun withOrElse(pick: AxisAction.Pick, rules: List<PickRule>): AxisAction.Pick {
    requireByType(pick, "否则")
    return pick.copy(orElse = rules)
}

fun withType(pick: AxisAction.Pick, type: PickType): AxisAction.Pick {
    requireByType(pick, "卡型")
    return pick.copy(type = type)
}

/** 选卡槽的三种写法，即界面上「宝具 / 按卡型 / 按卡位」那个选择器；声明顺序就是界面上的顺序。 */
enum class CardKind { NOBLE, BY_TYPE, BY_SLOT }

/** 选卡槽现在是哪种写法。不是选卡动作就抛——选卡槽里只会有 `pick` / `pickNoble`。 */
fun cardKindOf(action: AxisAction): CardKind = when (action) {
    is AxisAction.PickNoble -> CardKind.NOBLE
    is AxisAction.Pick -> if (action.slot != null) CardKind.BY_SLOT else CardKind.BY_TYPE
    else -> throw IllegalArgumentException("不是选卡动作：$action")
}

fun withCardKind(action: AxisAction, kind: CardKind): AxisAction =
    if (cardKindOf(action) == kind) action
    else when (kind) {
        CardKind.NOBLE -> AxisAction.PickNoble(servant = 1)
        CardKind.BY_TYPE -> AxisAction.Pick(type = PickType.ANY)
        CardKind.BY_SLOT -> AxisAction.Pick(slot = 1)
    }

/**
 * 只改名字，职介 / 星级 / 助战原样不动。**编辑器不该调它**（换人会留下旧职介），选从者走 [setServant]；
 * 留着是给只关心名字的测试用。
 */
fun setServantLabel(axis: Axis, pos: Int, label: String): Axis = updateServant(axis, pos) { it.copy(label = label) }

// ---- 子项目 A 决定 11：从者的职介 / 星级与助战 ----

/**
 * 把 [pos] 位的从者换成名录里的 [e]：名字、职介一起填；星级只在「名字 + 职介」星级不止一种时填
 * （[rarityNeeded]，与选择对话框里 [choiceLabel] 带不带「·N★」同一口径），否则清成 `null`。
 *
 * **不用 [setServantLabel]**：它只改名字，换人之后旧的职介 / 星级会留下来，开跑前的校验会拿
 * 新名字配旧职介去找人。助战标记照留——它跟着「位」走，不跟着人走。
 */
fun setServant(axis: Axis, pos: Int, e: ServantEntry, all: List<ServantEntry>): Axis =
    updateServant(axis, pos) { it.withEntry(e, all) }

private fun ServantRef.withEntry(e: ServantEntry, all: List<ServantEntry>): ServantRef =
    copy(label = e.cn, cls = e.cls, rarity = if (rarityNeeded(e, all)) e.rarity else null)

/**
 * 把 [pos] 位改回「任意（不参与）」：名字留空（`ServantRef.isFree`），职介、星级、助战、下限一并清掉——
 * 留空的位置不去助战列表里找人，留着这些只会让开跑前的检查报「不能标助战」。
 */
fun clearServant(axis: Axis, pos: Int): Axis =
    if (axis.benchSupport?.pos == pos) clearBenchSupport(axis)
    else updateServant(axis, pos) { ServantRef(it.pos, "") }

fun autofillServants(axis: Axis, all: List<ServantEntry>): Axis {
    fun fill(s: ServantRef): ServantRef {
        if (s.cls != null) return s
        val only = servantOptions(s.label, all).singleOrNull() ?: return s
        return s.copy(cls = only.cls, rarity = s.rarity ?: if (rarityNeeded(only, all)) only.rarity else null)
    }
    return requireValid(axis.copy(servants = axis.servants.map(::fill), benchSupport = axis.benchSupport?.let(::fill)))
}

/**
 * 名字 [label] 下可选的「职介[+星级]」，每种一个代表（id 最小的那位），按 id 升序。
 * 「种」以 [choiceLabel] 为准：岸波白野两位显示一样、算一种（决定 11 不区分）。名字不在名录里 → 空。
 */
fun servantOptions(label: String, all: List<ServantEntry>): List<ServantEntry> {
    val name = label.trim()
    return all.filter { it.cn == name }.sortedBy { it.id }.distinctBy { choiceLabel(it, all) }
}

/**
 * 勾 / 取消 [pos] 位的「助战」。勾上时清掉其他位的——`AxisParser` 只收至多一位助战。
 *
 * 不再是助战的那位，最低等级 / 宝具（决定 12）与「要求冠位」一并清掉：`AxisParser` 不许它们标在非助战上。
 * 下限与「助战」标记一样跟着这一位（槽位）走：再勾一次同一位、或用 [setServant] 换了这一位的从者，都不动已设的下限
 * （编辑器里那两个按钮一直显示着，要改自己改）。
 */
fun setSupport(axis: Axis, pos: Int, on: Boolean): Axis {
    require(axis.servants.any { it.pos == pos }) { "没有 pos=$pos 的从者" }
    val servants = axis.servants.map {
        when {
            it.pos == pos && on -> it.copy(support = true)
            it.pos == pos || on -> it.withoutSupport()
            else -> it
        }
    }
    return requireValid(axis.copy(servants = servants, benchSupport = if (on) null else axis.benchSupport))
}

private fun ServantRef.withoutSupport(): ServantRef =
    if (!support) this else copy(support = false, minLevel = null, minNp = null, grand = false, essences = emptyMap())

/** 后排只记录借来的那位。改人或换到另一个后排位置时，沿用已设的后排筛选条件。 */
fun setBenchSupport(axis: Axis, pos: Int, e: ServantEntry, all: List<ServantEntry>): Axis {
    val ref = axis.benchSupport?.copy(pos = pos) ?: ServantRef(pos, e.cn, support = true)
    return placeOnBench(axis, ref.withEntry(e, all))
}

/** 把助战和全部筛选条件移至编队 4..6 号位，保留原前排的姓名、职介和星级。 */
fun moveSupportToBench(axis: Axis, pos: Int): Axis {
    val ref = requireNotNull(axis.supportRef) { "未选择助战" }
    return placeOnBench(axis, ref.copy(pos = pos))
}

private fun placeOnBench(axis: Axis, ref: ServantRef): Axis =
    requireValid(axis.copy(servants = axis.servants.map { it.withoutSupport() }, benchSupport = ref))

fun clearBenchSupport(axis: Axis): Axis = requireValid(axis.copy(benchSupport = null))

/** 编辑器「等级」按钮的选项（决定 12）：`null` = 不限。 */
val SUPPORT_MIN_LEVEL_CHOICES: List<Int?> = listOf(null, 60, 70, 80, 90, 100, 110, 120)

/** 编辑器「宝具」按钮的选项（决定 12）：`null` = 不限。 */
val SUPPORT_MIN_NP_CHOICES: List<Int?> = listOf(null, 2, 3, 4, 5)

/**
 * 设 [pos] 位助战的最低从者等级 / 宝具等级（决定 12），`null` = 不限。[pos] 不是助战时 `AxisParser` 拒绝
 * （抛 [IllegalArgumentException]，同本文件其余写操作）。
 */
fun setSupportMinimum(axis: Axis, pos: Int, minLevel: Int?, minNp: Int?): Axis =
    updateServant(axis, pos) { it.copy(minLevel = minLevel, minNp = minNp) }

/**
 * 设 [pos] 位助战要不要求是冠位从者（[fgobot.script.ServantRef.grand]）。同下限：跟着这一位走，[pos] 不是助战时
 * `AxisParser` 拒绝（抛 [IllegalArgumentException]）。
 */
fun setSupportGrand(axis: Axis, pos: Int, grand: Boolean): Axis =
    updateServant(axis, pos) { it.copy(grand = grand) }

fun setSupportEssences(axis: Axis, pos: Int, essences: EssenceRequirements): Axis =
    updateServant(axis, pos) { it.copy(essences = essences.mapValues { (_, codes) -> codes.toSet() }) }

fun rename(axis: Axis, name: String): Axis = requireValid(axis.copy(name = name))

// ---- 内部 ----

/**
 * 把「草稿永远合法」从文档承诺变成代码强制：任何一次编辑之后，
 * 都让 `AxisParser` 自己判一遍。**不在这里抄一份范围规则**——
 * 那会造出第二处真相源，而校验只该有一份（设计 spec 三.2）。
 *
 * 代价是每次编辑多一次序列化+解析。轴只有几个回合，是微秒级的，
 * 而且这条路径只在编辑器里，不在执行路径上。
 *
 * 本文件所有会改动 [Axis] 内容的公开函数都过这一道——不只是
 * `addSkillAction`/`setCardSlot` 这两个直接接收调用方给的 [AxisAction]
 * 的函数。理由：与其在每个新函数里重新论证「这个操作是不是碰巧不会
 * 产出非法状态」，不如定一条不用论证的规则——每个写操作的返回值都必须
 * 已经被 `AxisParser` 判过。这样以后新增/修改任何一个操作，都不需要
 * 重新做一遍这种论证，也不会因为论证漏了一种情况而悄悄破坏不变式。
 */
private fun requireValid(axis: Axis): Axis {
    try {
        AxisParser.parse(AxisParser.serialize(axis))
    } catch (e: Exception) {
        throw IllegalArgumentException("这个改动会让轴变得不合法：${e.message}", e)
    }
    return axis
}

private fun updateServant(axis: Axis, pos: Int, change: (ServantRef) -> ServantRef): Axis {
    val bench = axis.benchSupport
    if (bench?.pos == pos) return requireValid(axis.copy(benchSupport = change(bench)))
    require(axis.servants.any { it.pos == pos }) { "没有 pos=$pos 的从者" }
    return requireValid(axis.copy(servants = axis.servants.map { if (it.pos == pos) change(it) else it }))
}

private fun requireTurn(axis: Axis, turn: Int): Int {
    require(turn in axis.turns.indices) { "回合下标越界：$turn，当前 ${axis.turns.size} 个回合" }
    return turn
}

/**
 * `attack` 在整条 `actions` 里的位置。
 *
 * 找不到就炸而不是返回 -1：走到这里说明不变式已经破了，而 -1 会让后面的
 * `take(-1)` / `drop(0)` 悄悄给出一个看起来合理的错误结果——那种错误极难查。
 */
private fun attackIndexOf(axis: Axis, turn: Int): Int {
    val i = axis.turns[requireTurn(axis, turn)].actions.indexOfFirst { it is AxisAction.Attack }
    check(i >= 0) { "回合 ${turn + 1} 里没有 attack——草稿不变式已被破坏，这是编辑器的 bug" }
    return i
}

private fun requireSkillLike(action: AxisAction) {
    require(action is AxisAction.Skill || action is AxisAction.MasterSkill || action is AxisAction.OrderChange) {
        "技能区只能放 skill / masterSkill / orderChange；attack 不可增删，选卡请用 setCardSlot，" +
            "先看牌请用 setPeekCards。实际是 $action"
    }
}

private fun requireByType(pick: AxisAction.Pick, what: String) {
    require(pick.slot == null) { "按卡位选卡不能改$what——先用 withCardKind 换成按卡型。实际是 $pick" }
}

private fun replaceSkillActions(axis: Axis, turn: Int, skills: List<AxisAction>): Axis =
    rebuild(axis, turn, skills, cardSlotsOf(axis, turn))

/**
 * 按固定结构重建一个回合：[先看牌] + 技能区 + attack + 选卡区。**唯一构造回合的地方。**
 *
 * [peek] 默认沿用本回合原来开没开先看牌：技能区的增删挪拿到的 [skills] 不含它（[skillActionsOf]），
 * 这里不补回去它就丢了。先看牌一律放最前——手写 JSON 若把它写在技能中间（`AxisParser` 允许），
 * 编辑本回合之后它回到最前：界面只有一个勾选框，表达不了位置，而先看牌本就是为了放技能之前停下。
 */
private fun rebuild(
    axis: Axis,
    turn: Int,
    skills: List<AxisAction>,
    slots: List<AxisAction>,
    peek: Boolean = hasPeekCards(axis, turn),
): Axis {
    check(slots.size == CARD_SLOTS) { "选卡槽数必须是 $CARD_SLOTS，实际 ${slots.size}——编辑器的 bug" }
    val head: List<AxisAction> = if (peek) listOf(AxisAction.PeekCards) else emptyList()
    val turns = axis.turns.toMutableList()
    turns[turn] = TurnSpec(head + skills + AxisAction.Attack + slots)
    return axis.copy(turns = turns)
}
