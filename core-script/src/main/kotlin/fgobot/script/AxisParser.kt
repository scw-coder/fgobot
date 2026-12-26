package fgobot.script

import fgobot.vision.SupportEssenceReader
import kotlinx.serialization.json.Json

class AxisFormatException(message: String) : Exception(message)

object AxisParser {

    // classDiscriminator 用 "op"：轴是给人手写的，`op` 比默认的 `type` 更贴近
    // 「这一步做什么」的语义，而 `type` 在 pick 里已经被卡型占用了，重名会很难读。
    private val json = Json {
        classDiscriminator = "op"
        ignoreUnknownKeys = false
    }

    fun parse(text: String): Axis {
        val axis = try {
            json.decodeFromString(Axis.serializer(), text)
        } catch (e: Exception) {
            throw AxisFormatException("JSON 解析失败：${e.message}")
        }
        validate(axis)
        return axis
    }

    /**
     * [Axis] → JSON。与 [parse] **共用同一个 [json] 实例**，往返一致由构造保证。
     *
     * 给编辑器用：编辑器保存前走 `serialize → parse` 让 [validate] 兜一道底。
     * 放在这里而不是 app 模块，是因为 `kotlinx.serialization.json` 在本模块是
     * `implementation`，app 拿不到——app 自己再引一份就要再配一次
     * `classDiscriminator`，那就是第二处会漂移的真相源。
     */
    fun serialize(axis: Axis): String = json.encodeToString(Axis.serializer(), axis)

    private fun validate(axis: Axis) {
        if (axis.servants.size != 3) {
            throw AxisFormatException("servants 必须恰好 3 个，实际 ${axis.servants.size} 个")
        }

        val posSeen = mutableSetOf<Int>()
        axis.servants.forEachIndexed { i, s ->
            if (s.pos !in 1..3) {
                throw AxisFormatException("servants[$i]: pos 必须在 1..3，实际 ${s.pos}")
            }
            if (!posSeen.add(s.pos)) {
                throw AxisFormatException("servants[$i]: pos ${s.pos} 重复")
            }
            validateServant(s, "servants[$i]")
        }
        val supportCount = axis.servants.count { it.support }
        if (supportCount > 1) {
            throw AxisFormatException("servants: support 至多一位，实际 $supportCount 位")
        }
        axis.benchSupport?.let { s ->
            if (supportCount > 0) throw AxisFormatException("前排和后排不能同时指定助战")
            if (s.pos !in 4..6) throw AxisFormatException("benchSupport: pos 必须在 4..6，实际 ${s.pos}")
            if (!s.support) throw AxisFormatException("benchSupport: 后排助战必须设置 support = true")
            if (s.isFree) throw AxisFormatException("benchSupport: 后排助战名字不能为空")
            validateServant(s, "benchSupport")
        }

        if (axis.turns.isEmpty()) throw AxisFormatException("轴里一个回合都没有")

        axis.turns.forEachIndexed { ti, turn ->
            val turnNo = ti + 1
            // ai 是 forEachIndexed 给的 0-based 下标，显示时 +1：跟 turnNo 一样，
            // 报错是给人看的，人数「第几个」从 1 开始数。
            fun bad(ai: Int, msg: String): Nothing =
                throw AxisFormatException("回合 $turnNo 动作 ${ai + 1}：$msg")

            turn.actions.forEachIndexed { ai, a -> validateRanges(a) { bad(ai, it) } }

            val attackAt = turn.actions.indexOfFirst { it is AxisAction.Attack }
            val attackCount = turn.actions.count { it is AxisAction.Attack }
            if (attackCount != 1) {
                throw AxisFormatException("回合 $turnNo：必须有且仅有一个 attack，实际 $attackCount 个")
            }

            // 先看牌（E spec E4）每回合至多一个：两次之间什么都没放，第二次看到的必然是同一手牌，
            // 只能是写错了。「必须在 attack 之前」不在这里查——下面「attack 之后只能跟 pick」
            // 那条会拦下，并点名 peekCards。
            val peekCount = turn.actions.count { it is AxisAction.PeekCards }
            if (peekCount > 1) {
                throw AxisFormatException("回合 $turnNo：peekCards 每回合至多一个，实际 $peekCount 个")
            }

            val after = turn.actions.drop(attackAt + 1)
            after.forEachIndexed { i, a ->
                if (a !is AxisAction.Pick && a !is AxisAction.PickNoble) {
                    bad(attackAt + 1 + i, "attack 之后只能跟 pick / pickNoble，实际是 ${opName(a)}")
                }
            }
            if (after.size != 3) {
                throw AxisFormatException(
                    "回合 $turnNo：attack 之后的选卡指令必须恰好 3 个（游戏选满三张自动推进），实际 ${after.size} 个"
                )
            }
        }
    }

    private fun validateServant(s: ServantRef, path: String) {
        s.rarity?.let { if (it !in 0..5) throw AxisFormatException("$path: rarity 必须在 0..5，实际 $it") }
        fun bad(msg: String): Nothing = throw AxisFormatException("$path「${s.label}」: $msg")
        s.minLevel?.let { if (it !in 1..120) bad("minLevel 必须在 1..120，实际 $it") }
        s.minNp?.let { if (it !in 1..5) bad("minNp 必须在 1..5，实际 $it") }
        if (!s.support) {
            if (s.minLevel != null) bad("minLevel 只能标在助战（support = true）的从者上")
            if (s.minNp != null) bad("minNp 只能标在助战（support = true）的从者上")
            if (s.grand) bad("grand 只能标在助战（support = true）的从者上")
            if (s.essences.isNotEmpty()) bad("礼装只能设在助战上")
        }
        for ((slot, templates) in s.essences) {
            if (templates.isEmpty() || !templates.all(SupportEssenceReader::isValid)) {
                bad("${slot.cn}模板无效，请重新选择")
            }
        }
    }

    private inline fun validateRanges(a: AxisAction, bad: (String) -> Nothing) {
        when (a) {
            is AxisAction.Skill -> {
                if (a.servant !in 1..3) bad("servant 必须在 1..3，实际 ${a.servant}")
                if (a.slot !in 1..3) bad("技能 slot 必须在 1..3，实际 ${a.slot}")
                a.target?.let { if (it !in 1..3) bad("target 必须在 1..3，实际 $it") }
            }
            is AxisAction.MasterSkill -> {
                if (a.slot !in 1..3) bad("御主技能 slot 必须在 1..3，实际 ${a.slot}")
                a.target?.let { if (it !in 1..3) bad("target 必须在 1..3，实际 $it") }
            }
            is AxisAction.PickNoble ->
                if (a.servant !in 1..3) bad("servant 必须在 1..3，实际 ${a.servant}")
            is AxisAction.Pick -> {
                if ((a.type == null) == (a.slot == null)) {
                    bad("pick 的 type 与 slot 必须二选一，不能都给也不能都不给")
                }
                a.slot?.let { if (it !in 1..5) bad("卡位 slot 必须在 1..5，实际 $it") }
                if (a.slot != null && (a.servant != null || a.orElse.isNotEmpty())) {
                    bad("按卡位选卡不能再带 servant / orElse")
                }
                a.servant?.let { if (it !in 1..3) bad("servant 必须在 1..3，实际 $it") }
                a.orElse.forEachIndexed { i, r ->
                    r.servant?.let { if (it !in 1..3) bad("orElse 第 ${i + 1} 条：servant 必须在 1..3，实际 $it") }
                }
            }
            is AxisAction.OrderChange -> {
                if (a.field !in 1..3) bad("orderChange 的 field（场上位置）必须在 1..3，实际 ${a.field}")
                if (a.bench !in 1..3) bad("orderChange 的 bench（候补位置）必须在 1..3，实际 ${a.bench}")
                if (a.slot !in 1..3) bad("orderChange 的御主技能 slot 必须在 1..3，实际 ${a.slot}")
            }
            AxisAction.Attack, AxisAction.PeekCards -> Unit
        }
    }

    private fun opName(a: AxisAction): String = when (a) {
        is AxisAction.Skill -> "skill"
        is AxisAction.MasterSkill -> "masterSkill"
        AxisAction.Attack -> "attack"
        is AxisAction.PickNoble -> "pickNoble"
        is AxisAction.Pick -> "pick"
        is AxisAction.OrderChange -> "orderChange"
        AxisAction.PeekCards -> "peekCards"
    }
}
