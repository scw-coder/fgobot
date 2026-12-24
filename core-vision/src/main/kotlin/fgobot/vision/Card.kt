package fgobot.vision

/**
 * 选卡阶段的一张可选卡。
 *
 * @param slot 界面上从左到右的序号，从 1 起。命令卡为 1..5；宝具卡为 1..3，对应其固定槽位。
 * @param owner 归属。宝具卡是槽位号 1..3，可靠。命令卡：[DefaultVision.readCards] 恒填 [OWNER_UNKNOWN]；
 *   有参考图时由 [CardOwnerMatcher.assignOwners] 另行填写——1..3（是该位置从者的卡）、
 *   [OWNER_OTHER] 或 [OWNER_AMBIGUOUS]。
 * @param isNoble true 表示宝具卡（显示在命令卡 2/3/4 号位上方），false 表示普通命令卡。
 * @param confidence 识别置信度，0..1。spec §7 规定低于 0.7 时不得据此动作。
 * @param ownerScores 命令卡对每张参考图的相似度（参考图的场上位置 → [CardOwnerMatcher.score]），
 *   [owner] 就是按它判的；没做归属识别时为空。
 */
data class Card(
    val slot: Int,
    val type: CardType,
    val owner: Int,
    val isNoble: Boolean,
    val confidence: Float,
    val ownerScores: Map<Int, Float> = emptyMap(),
) {
    companion object {
        /**
         * 没做归属识别时的占位值：[DefaultVision.readCards] 读出的命令卡一律是它。
         *
         * 只看选卡这一帧认不出归属——Plan 1 试过的立绘无监督聚类无法与卡型着色的背景分离
         * （分离裕度 −0.08，标准 +0.10，总 spec §6.2.1）。子项目 E 改成拿状态窗卡图当参考图
         * 去比（[CardOwnerMatcher]），所以归属只在有参考图时由 [CardOwnerMatcher.assignOwners] 填。
         * 宝具卡不受影响，其 owner 由槽位直接给出。
         */
        const val OWNER_UNKNOWN = 0

        /**
         * 确定不是任何一个有参考图的从者：对每张参考图都 ≤ [CardOwnerMatcher.REJECT_THRESHOLD]。
         * 只对取了参考图的从者负责——没取参考图的上场从者的卡也落在这里。
         */
        const val OWNER_OTHER = -1

        /** 认不准：既不是恰好一张参考图认它，也不是全部参考图都拒它。用到归属的规则见到它必须停机（E spec E1）。 */
        const val OWNER_AMBIGUOUS = -2
    }
}
