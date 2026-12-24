package fgobot.vision

/**
 * 一帧画面识别出的完整战斗状态。
 *
 * 各字段只在对应场景下有内容，其余场景一律为空列表——返回空列表而非沿用上一帧的
 * 旧值，是为了让「现在读不到」和「读到了空」保持一致，调用方不必去猜数据是否过期。
 *
 * 注意 `commandCards` 的 `owner`：`DefaultVision.readCards` 仍填 [Card.OWNER_UNKNOWN]（只看这一帧
 * 认不出归属，详见 Task 9 设计说明）；有参考图时由 [CardOwnerMatcher.assignOwners] 另行填写——
 * [readForDebug] 不填，所以这里恒为 [Card.OWNER_UNKNOWN]。`nobleCards` 的 `owner` 是可靠的槽位号。
 *
 * `npGauges` 的元素对应槽位 1..3 的从者，不在场的从者对应 `null`（见
 * [NpGaugeReader] 类注释「从者可能少于 3 个」一节）；`skills` 同理，不在场从者
 * 的三个技能 [SkillState.available] 一律为 `null`。
 */
data class BattleState(
    val scene: Scene,
    val commandCards: List<Card> = emptyList(),
    val nobleCards: List<Card> = emptyList(),
    val skills: List<SkillState> = emptyList(),
    val npGauges: List<Int?> = emptyList(),
)
