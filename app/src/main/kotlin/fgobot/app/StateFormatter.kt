package fgobot.app

import fgobot.vision.BattleState
import fgobot.vision.CardType

/**
 * 把一帧识别结果格式化成悬浮窗上显示的多行文本。
 *
 * 纯函数，只依赖 `:core-vision` 的数据类，不引用任何 Android API，因此可以
 * 直接用普通 JUnit 测，不需要模拟设备/Robolectric。
 *
 * **命令卡不显示归属**：[fgobot.vision.Card.owner] 对 `commandCards` 恒为
 * [fgobot.vision.Card.OWNER_UNKNOWN]（Plan 1 没有命令卡归属识别，详见 Task 9
 * 设计说明），显示一个恒定的占位数字只会让人误以为已经锚定到从者，因此这里
 * 只拼卡型、不拼 owner。`nobleCards` 的 owner 是可靠的槽位号，正常显示。
 *
 * **从者不在场**：`skills`/`npGauges` 里对应不在场从者的元素分别是
 * `available == null`/`null`（见 [fgobot.vision.ServantPresence]），显示为 `-`，
 * 与「就绪 o / 冷却 . / 充能数字」都不同，避免被误读成某种确定状态。
 */
fun formatState(state: BattleState, elapsedMs: Long): String = buildString {
    append("${state.scene}  ${elapsedMs}ms")
    if (state.commandCards.isNotEmpty()) {
        append("\n卡: ")
        append(state.commandCards.joinToString(" ") { typeChar(it.type) })
    }
    if (state.nobleCards.isNotEmpty()) {
        append("\n宝具: ")
        append(state.nobleCards.joinToString(" ") { "${it.owner}${typeChar(it.type)}" })
    }
    if (state.skills.isNotEmpty()) {
        append("\n技能: ")
        append(state.skills.joinToString("") { skillChar(it.available) })
    }
    if (state.npGauges.isNotEmpty()) {
        append("\n宝具充能: ")
        append(state.npGauges.joinToString("/") { it?.toString() ?: "-" })
    }
}

private fun skillChar(available: Boolean?): String = when (available) {
    true -> "o"
    false -> "."
    null -> "-"
}

/**
 * 卡型的单字表示。悬浮窗与读卡日志共用同一份——两份迟早漂移，
 * 而「日志说红、悬浮窗说蓝」这种矛盾排查起来极费时间。
 */
internal fun typeChar(type: CardType): String = when (type) {
    CardType.BUSTER -> "红"
    CardType.ARTS -> "蓝"
    CardType.QUICK -> "绿"
}
