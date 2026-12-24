package fgobot.script

val ServantRef.isFree: Boolean get() = label.isBlank()

fun freeSlotProblems(axis: Axis): List<String> {
    val free = axis.servants.filter { it.isFree }.map { it.pos }.toSet()
    if (free.isEmpty()) return emptyList()
    val problems = mutableListOf<String>()
    axis.servants.filter { it.isFree && it.support }.forEach { problems += "${it.pos} 号位名字留空（不参与），不能标助战" }
    axis.turns.forEachIndexed { ti, turn ->
        turn.actions.forEachIndexed { ai, a ->
            fun check(pos: Int?, what: (Int) -> String) {
                if (pos != null && pos in free) problems += "回合 ${ti + 1} 动作 ${ai + 1}：${what(pos)}，但 $pos 号位名字留空（不参与）"
            }
            when (a) {
                is AxisAction.Skill -> {
                    check(a.servant) { "给 $it 号位放技能" }
                    check(a.target) { "技能目标是 $it 号位" }
                }
                is AxisAction.MasterSkill -> check(a.target) { "御主技能目标是 $it 号位" }
                is AxisAction.OrderChange -> check(a.field) { "换下 $it 号位" }
                is AxisAction.PickNoble -> check(a.servant) { "选 $it 号位的宝具" }
                is AxisAction.Pick -> {
                    check(a.servant) { "选 $it 号位的卡" }
                    a.orElse.forEachIndexed { i, r -> check(r.servant) { "「否则」第 ${i + 1} 条选 $it 号位的卡" } }
                }
                AxisAction.Attack, AxisAction.PeekCards -> Unit
            }
        }
    }
    return problems
}
