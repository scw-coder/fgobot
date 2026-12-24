package fgobot.vision

/**
 * 一个技能的状态。
 *
 * @param servant 从者序号 1..3；**0 表示御主技能**。
 * @param slot 该从者的第几个技能，1..3。
 * @param available 是否可点。`null` 表示该从者当前不在场（见 [ServantPresence]），
 *   此时「能不能点」这个问题本身没有意义——不要把 `null` 当成 `false` 处理。
 *   非 null 时：冷却/封印中的图标被游戏画成暗色叠加剩余回合数字，明度显著低于
 *   就绪图标，据此判定（见 [SkillReader]）。御主技能（`servant == 0`）不受
 *   「在场」概念约束，恒为非 null。
 */
data class SkillState(val servant: Int, val slot: Int, val available: Boolean?)
