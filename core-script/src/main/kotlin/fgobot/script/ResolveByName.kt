package fgobot.script

/** [resolveByName] 的三种结果。调用方对三者的处理**完全不同**，见各自 KDoc。 */
sealed interface ResolveResult {

    /** 阵容对得上。[axis] 里的 `servant`/`target` 已重写为**场上槽位**，可直接编译执行。 */
    data class Resolved(val axis: Axis) : ResolveResult

    data class Mismatch(val expected: List<String>, val actual: List<String>) : ResolveResult

    /**
     * 至少一个槽没认出来——**退回「按槽位跑」，不停机**。
     * 认不出时无从判断阵容对不对得上，所以本状态优先于 [Mismatch]。
     */
    data class Unresolvable(val unknownSlots: List<Int>) : ResolveResult
}

fun resolveByName(axis: Axis, onField: List<String?>): ResolveResult {
    require(onField.size == 3) { "onField 长度必须为 3，实际 ${onField.size}" }

    val unknown = onField.indices.filter { onField[it] == null }.map { it + 1 }
    val declared = axis.servants.sortedBy { it.pos }

    // 名字 -> 该名字占用的场上槽位（升序）。同名时按顺序弹出，即「按槽位升序依次分配」。
    val queues = HashMap<String, ArrayDeque<Int>>()
    onField.forEachIndexed { i, name -> if (name != null) queues.getOrPut(name) { ArrayDeque() }.addLast(i + 1) }

    // 声明序号 -> 场上槽位：先给写了名字的找人
    val toField = HashMap<Int, Int>()
    for (ref in declared) {
        if (ref.isFree) continue
        val slot = queues[ref.label]?.removeFirstOrNull()
        if (slot == null) {
            if (unknown.isNotEmpty()) return ResolveResult.Unresolvable(unknown)
            return ResolveResult.Mismatch(declared.map { it.label }, onField.map { it!! })
        }
        toField[ref.pos] = slot
    }
    // 再把剩下的槽按升序分给留空的位置
    val leftover = ArrayDeque((1..3).filter { it !in toField.values })
    for (ref in declared) if (ref.isFree) toField[ref.pos] = leftover.removeFirst()

    // `?: declaredIndex` 是防御性写法，在当前假设下走不到：`toField` 由上面的
    // for 循环对 `declared`（== `axis.servants`，已在 `AxisParser` 里被强制为
    // 恰好 3 个、pos 覆盖 1..3 不重复）逐一写入，所以 1..3 的每个键都必然存在，
    // 查找不会落空。留着是防「以后 declared 不再保证覆盖 1..3」这类改动悄悄
    // 引入越界时不至于直接 NPE（`!!`），而是原样返回传入值。
    fun mapSlot(declaredIndex: Int) = toField[declaredIndex] ?: declaredIndex

    val turns = axis.turns.map { turn ->
        TurnSpec(
            turn.actions.map { a ->
                when (a) {
                    is AxisAction.Skill ->
                        a.copy(servant = mapSlot(a.servant), target = a.target?.let(::mapSlot))
                    is AxisAction.MasterSkill ->
                        a.copy(target = a.target?.let(::mapSlot))
                    is AxisAction.PickNoble ->
                        a.copy(servant = mapSlot(a.servant))
                    // C spec 决定 6：field 是场上槽位，走同一个置换；bench 是候补序号，B 不认识候补，原样保留
                    is AxisAction.OrderChange -> a.copy(field = mapSlot(a.field))
                    // E spec E3：servant 与 orElse 每条的 servant 都是场上位置，漏了换过位置的队伍会认错人；
                    // Pick.slot 是卡位，原样保留
                    is AxisAction.Pick -> a.copy(
                        servant = a.servant?.let(::mapSlot),
                        orElse = a.orElse.map { r -> r.copy(servant = r.servant?.let(::mapSlot)) },
                    )
                    // Attack 与 PeekCards 无参数。PeekCards 试选用的是本回合那三条 pick——它们上面已经重写过
                    AxisAction.Attack, AxisAction.PeekCards -> a
                }
            }
        )
    }
    return ResolveResult.Resolved(
        axis.copy(
            servants = declared.map { it.copy(pos = toField[it.pos]!!) },
            turns = turns,
        )
    )
}
