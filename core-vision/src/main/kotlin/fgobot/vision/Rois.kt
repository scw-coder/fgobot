package fgobot.vision

object Rois {

    // ---- 参考分辨率 ----

    const val REFERENCE_WIDTH = 2376
    const val REFERENCE_HEIGHT = 1080

    val SERVANT_LEVEL = PixelRect(882, 650, 236, 60)
    val LEVEL_BUTTON_FACE = PixelRect(1950, 942, 50, 40)
    val LEVEL_ENHANCE_SEARCH = PixelRect(2007, 924, 141, 75)
    val LEVEL_SLOT = PixelRect(833, 277, 90, 90)
    val LEVEL_HALO = listOf(140, 1760).flatMap { x ->
        listOf(0, 630).map { y -> PixelRect(x, y, 470, 280) }
    }
    val TAP_LEVEL_RECOMMEND = 1860 to 223
    val TAP_LEVEL_EXECUTE = 1486 to 950
    val TAP_LEVEL_ENHANCE = 2080 to 960
    val TAP_LEVEL_CONFIRM = 1483 to 884
    val TAP_LEVEL_SKIP = 1188 to 1005
    val TAP_LEVEL_OVERFLOW = 1188 to 846
    val TAP_LEVEL_ASCENSION = 1802 to 802
    val TAP_BACK_TO_LEVEL = 1801 to 398
    val ASCENSION_READY = PixelRect(894, 145, 237, 42)
    val ASCENSION_QUESTION = PixelRect(1163, 741, 226, 50)
    val ASCENSION_DECIDE_FACE = PixelRect(1340, 861, 70, 50)
    val LEVEL_QP = PixelRect(1550, 908, 300, 42)
    val ASCENSION_SPEECH = PixelRect(1860, 820, 170, 140)
    val ASCENSION_SPEECH_EDGE = PixelRect(2130, 835, 120, 98)
    val ASCENSION_QUANTITIES = List(5) { PixelRect(927 + it * 266, 771, 126, 76) }

    // 每个框对应 fgobot/templates/level_<枚举名小写>.tpl。
    internal enum class LevelAnchor(val rect: PixelRect) {
        PAGE(PixelRect(1892, 15, 173, 76)),
        RECOMMEND(PixelRect(1810, 210, 103, 27)),
        EMPTY(PixelRect(811, 149, 255, 39)),
        FILLED(PixelRect(894, 149, 237, 42)),
        ENHANCE(PixelRect(2011, 928, 133, 67)),
        PREVIEW(PixelRect(1486, 658, 62, 46)),
        DIALOG(PixelRect(1038, 82, 202, 55)),
        EXPERIENCE(PixelRect(1314, 152, 231, 44)),
        EXECUTE(PixelRect(1427, 918, 125, 58)),
        NO_MATCH(PixelRect(797, 416, 198, 54)),
        CHANGE_FILTER(PixelRect(1090, 470, 197, 49)),
        CONFIRM(PixelRect(1090, 180, 197, 54)),
        QUESTION(PixelRect(1163, 779, 226, 50)),
        DECIDE(PixelRect(1428, 852, 121, 66)),
        RESULT(PixelRect(833, 630, 189, 46)),
        RESULT_STATS(PixelRect(1488, 816, 64, 95)),
        OVERFLOW(PixelRect(1202, 164, 338, 50)),
        UNUSED(PixelRect(1160, 213, 282, 54)),
        LIMIT(PixelRect(1407, 318, 242, 145)),
        ASCENSION(PixelRect(1894, 11, 237, 78)),
        ASCENSION_ITEMS(PixelRect(844, 537, 238, 43)),
        ZERO(PixelRect(1380, 706, 61, 35)),
        OPEN_ASCENSION(PixelRect(1766, 780, 155, 48)),
        ASCENSION_HINT(PixelRect(1685, 645, 235, 47)),
        ASCENSION_TITLE(PixelRect(1090, 230, 196, 52)),
        DUPLICATE(PixelRect(1027, 180, 325, 56)),
        DUPLICATE_TEXT(PixelRect(930, 272, 392, 53)),
        BACK_TO_LEVEL(PixelRect(1683, 373, 239, 48)),
        BACK_HINT(PixelRect(812, 144, 366, 46)),
        REWARD(PixelRect(1070, 726, 240, 45)),
        TAP_SCREEN(PixelRect(1001, 979, 370, 57)),
        UNLOCK(PixelRect(973, 773, 95, 60)),
        UNLOCK_LEVEL(PixelRect(1234, 896, 67, 49)),
        ASCENSION_BG(PixelRect(2108, 505, 166, 180)),
        NEW_SKILL(PixelRect(1070, 486, 249, 47)),
    }

    // ---- 场景锚点本体 ----
    /** 「攻击」按钮内圈（蓝色圆面 + 文字，不含外圈银色箭头环，避免箭头环外的战场背景混入模板）。 */
    val ANCHOR_ATTACK = Roi(0.844f, 0.767f, 0.052f, 0.115f)

    /** 「◀返回」胶囊按钮整体。 */
    val ANCHOR_BACK get() = with(BattleConfig.current.position) {
        Roi(0.874f + backDx, 0.866f + backDy, 0.073f, 0.075f)
    }

    val ANCHOR_TARGET_TITLE = Roi(0.400f, 0.230f, 0.200f, 0.060f)

    /** 「战斗结果」标题文字。 */
    val ANCHOR_BATTLE_RESULT = Roi(0.404f, 0.028f, 0.183f, 0.083f)

    val ANCHOR_BOND_TITLE = Roi(0.140f, 0.230f, 0.165f, 0.060f)

    val ANCHOR_ORDER_TITLE = Roi(0.330f, 0.212f, 0.082f, 0.030f)

    val ANCHOR_DETAIL_TITLE = Roi(0.4840f, 0.2269f, 0.0779f, 0.0463f)

    /**
     * 编队确认界面的「开始任务」按钮。战斗外界面，用于在 SKILL_PHASE 判定之后
     * 正向识别「这不是战斗画面」，取代早期版本里不可靠的饱和度判据
     * （见 SceneDetector 的 review 记录）。
     */
    val ANCHOR_START_TASK = Roi(0.8494f, 0.8593f, 0.0989f, 0.1000f)

    /** 「是否连续挑战」弹窗里的「连续出击」按钮。同上，正向识别战斗外弹窗。 */
    val ANCHOR_CONTINUE_PROMPT = Roi(0.5505f, 0.7685f, 0.1591f, 0.0833f)

    val SEARCH_ATTACK = Roi(0.841f, 0.763f, 0.058f, 0.123f)
    val SEARCH_BACK get() = with(BattleConfig.current.position) {
        Roi(0.871f + backDx, 0.862f + backDy, 0.079f, 0.083f)
    }
    val SEARCH_TARGET_TITLE = Roi(0.397f, 0.226f, 0.206f, 0.068f)
    val SEARCH_BATTLE_RESULT = Roi(0.401f, 0.024f, 0.189f, 0.091f)

    val SEARCH_BOND_TITLE = Roi(0.137f, 0.226f, 0.171f, 0.068f)

    /** [ANCHOR_ORDER_TITLE] 的搜索窗。余量取本节标准尺度（横向 ±0.003，纵向 ±0.004）。 */
    val SEARCH_ORDER_TITLE = Roi(0.327f, 0.208f, 0.088f, 0.038f)

    val SEARCH_DETAIL_TITLE = Roi(0.4810f, 0.2229f, 0.0839f, 0.0543f)

    val SEARCH_START_TASK = Roi(0.8464f, 0.8553f, 0.1049f, 0.1080f)
    val SEARCH_CONTINUE_PROMPT = Roi(0.5475f, 0.7645f, 0.1651f, 0.0913f)

    // ---- 阻断性弹窗检测 ----
    /**
     * 中央区域。未知弹窗几乎必然覆盖此处，而正常战斗画面此处是明亮、高饱和度的火焰战场。
     * 见 SceneDetector.hasBlockingOverlay 的「中央 vs 周围」相对对比度判据。
     */
    val POPUP_PROBE = Roi(0.33f, 0.18f, 0.34f, 0.34f)

    // ---- 波次转场 ----
    /** 「战斗 N/M」大字所在的中央横带。转场时全屏黑底，此处是唯一亮区。 */
    val WAVE_TEXT = Roi(0.40f, 0.28f, 0.20f, 0.22f)
    val WAVE_FULL = Roi(0.0f, 0.0f, 1.0f, 1.0f)

    fun commandCardCx(slot: Int): Float = when (slot) {
        1 -> 0.1766f   //  419.5 px
        2 -> 0.3382f   //  803.5 px
        3 -> 0.4992f   // 1186   px
        4 -> 0.6623f   // 1573.5 px
        5 -> 0.8262f   // 1963   px
        else -> throw IllegalArgumentException("命令卡 slot 必须在 1..5，实际 $slot")
    } + BattleConfig.current.position.cardDx

    /** 命令卡整体（含角色立绘、暴击星文字、血条）的纵向范围。 */
    const val CARD_TOP_Y = 0.53f
    const val CARD_H = 0.34f

    const val CARD_W = 0.13f

    /** 第 slot 张命令卡的整卡 ROI，slot 从 1 起。越界由 [commandCardCx] 拒绝。 */
    fun commandCard(slot: Int): Roi {
        val cx = commandCardCx(slot)
        return Roi(cx - CARD_W / 2, CARD_TOP_Y + BattleConfig.current.position.cardDy, CARD_W, CARD_H)
    }

    /**
     * 卡型取样窗口：卡面中部、力击/技击/迅击爆闪图案所在的一条横带。
     *
     * 开得比上下浮动幅度大，这样区域平均色相对浮动免疫，不必先做垂直对齐。
     * 避开卡片顶部（有「暴击星 XX%」文字与技能图标）与底部（有队伍血条），
     * 半宽 0.045 也比相邻卡最小间距（382.5px ≈ 0.161）的一半窄，避免框到邻卡。
     */
    fun cardTypeProbe(slot: Int): Roi {
        val cx = commandCardCx(slot)
        return Roi(cx - 0.045f, 0.66f + BattleConfig.current.position.cardDy, 0.09f, 0.12f)
    }

    fun cardPortrait(slot: Int): Roi {
        val cx = commandCardCx(slot)
        return Roi(cx - 0.045f, 0.60f + BattleConfig.current.position.cardDy, 0.09f, 0.10f)
    }

    fun ownerTemplate(slot: Int): Roi = Roi(commandCardCx(slot) - 0.0200f, 0.5850f + BattleConfig.current.position.cardDy, 0.0600f, 0.0700f)

    fun nobleCardCx(slot: Int): Float = when (slot) {
        1 -> 0.3556f   //  845 px
        2 -> 0.5013f   // 1191 px
        3 -> 0.6473f   // 1538 px
        else -> throw IllegalArgumentException("宝具卡 slot 必须在 1..3，实际 $slot")
    } + BattleConfig.current.position.nobleDx

    /** 宝具卡整体（含从者半身像与宝具名文字）的视觉范围，slot 即其归属从者号。越界由 [nobleCardCx] 拒绝。 */
    fun nobleCard(slot: Int): Roi {
        val cx = nobleCardCx(slot)
        return Roi(cx - 0.06f, 0.12f + BattleConfig.current.position.nobleDy, 0.12f, 0.32f)
    }

    fun nobleCardProbe(slot: Int): Roi {
        val cx = nobleCardCx(slot)
        return Roi(cx - 0.05f, 0.32f + BattleConfig.current.position.nobleDy, 0.10f, 0.05f)
    }

    fun nobleCardTypeProbe(slot: Int): Roi {
        val cx = nobleCardCx(slot)
        return Roi(cx - 0.05f, 0.34f + BattleConfig.current.position.nobleDy, 0.10f, 0.10f)
    }

    const val SKILL_FIRST_CX = 0.0779f
    const val SKILL_STEP_X = 0.0556f
    const val SKILL_SERVANT_STEP_X = 0.2005f // 相邻从者之间的偏移
    const val SKILL_CY = 0.7750f
    const val SKILL_W = 0.028f
    const val SKILL_H = 0.055f

    fun servantSkill(servant: Int, slot: Int): Roi {
        require(servant in 1..3) { "servant 必须在 1..3，实际 $servant" }
        require(slot in 1..3) { "技能 slot 必须在 1..3，实际 $slot" }
        val cx = SKILL_FIRST_CX + SKILL_SERVANT_STEP_X * (servant - 1) + SKILL_STEP_X * (slot - 1)
        return Roi(cx - SKILL_W / 2, SKILL_CY - SKILL_H / 2, SKILL_W, SKILL_H)
    }

    fun servantSkillRow(servant: Int): Roi {
        require(servant in 1..3) { "servant 必须在 1..3，实际 $servant" }
        val first = servantSkill(servant, 1)
        val last = servantSkill(servant, 3)
        return Roi(first.x, first.y, (last.x + last.w) - first.x, first.h)
    }

    const val MASTER_FIRST_CX = 0.7231f
    const val MASTER_STEP_X = 0.0561f
    const val MASTER_CY = 0.4329f

    fun masterSkill(slot: Int): Roi {
        require(slot in 1..3) { "御主技能 slot 必须在 1..3，实际 $slot" }
        val cx = MASTER_FIRST_CX + MASTER_STEP_X * (slot - 1)
        return Roi(cx - SKILL_W / 2, MASTER_CY - SKILL_H / 2, SKILL_W, SKILL_H)
    }

    val MASTER_MENU_TPL: Roi = run {
        val first = masterSkill(1)
        val last = masterSkill(3)
        Roi(first.x, 0.378f, (last.x + last.w) - first.x, 0.014f)
    }

    /** [MASTER_MENU_TPL] 的搜索窗口，余量与上方「锚点搜索窗口」一节同款（横向 ±0.003，纵向 ±0.004）。 */
    val SEARCH_MASTER_MENU: Roi = Roi(
        MASTER_MENU_TPL.x - 0.003f,
        MASTER_MENU_TPL.y - 0.004f,
        MASTER_MENU_TPL.w + 0.006f,
        MASTER_MENU_TPL.h + 0.008f,
    )

    const val NP_FIRST_X = 0.1301f
    const val NP_STEP_X = 0.2003f
    const val NP_Y = 0.9028f
    const val NP_W = 0.0862f
    const val NP_H = 0.0250f

    fun npGauge(servant: Int): Roi {
        require(servant in 1..3) { "servant 必须在 1..3，实际 $servant" }
        return Roi(NP_FIRST_X + NP_STEP_X * (servant - 1), NP_Y, NP_W, NP_H)
    }

    const val TARGET_FIRST_CX = 0.2999f
    const val TARGET_STEP_X = 0.1974f
    const val TARGET_CY = 0.5270f
    const val TARGET_W = 0.1200f
    const val TARGET_H = 0.3300f

    /** 第 [target] 个从者的目标选择框，target 从 1 起（画面从左到右）。 */
    fun targetBox(target: Int): Roi {
        require(target in 1..3) { "目标槽位必须在 1..3，实际 $target" }
        val cx = TARGET_FIRST_CX + TARGET_STEP_X * (target - 1)
        return Roi(cx - TARGET_W / 2, TARGET_CY - TARGET_H / 2, TARGET_W, TARGET_H)
    }

    val MASTER_BUTTON = Roi(0.8830f, 0.3976f, 0.0450f, 0.0700f)

    /** 先发 1 的卡面中心 x。 */
    const val ORDER_CARD_FIRST_CX = 0.1827f

    /** 相邻两张卡的中心间距。 */
    const val ORDER_CARD_STEP_X = 0.12626f

    private fun orderCardCx(card: Int): Float {
        require(card in 1..6) { "换人面板的卡号必须在 1..6，实际 $card" }
        return ORDER_CARD_FIRST_CX + ORDER_CARD_STEP_X * (card - 1)
    }

    fun orderCard(card: Int): Roi = Roi(orderCardCx(card) - 0.040f, 0.420f, 0.080f, 0.150f)

    /**
     * 「选取」标记本体的尺寸：差分连通块 x 693..774 / y 225..370 即 82×146 像素
     * （2376x1080 口径）。归一化后经 `toPixels` 截断回 81×146，模板即按这个尺寸烘焙。
     */
    private const val ORDER_PICK_MARKER_W = 0.0345f
    private const val ORDER_PICK_MARKER_H = 0.1352f
    private const val ORDER_PICK_MARKER_Y = 0.2083f

    fun orderPickMarker(card: Int): Roi =
        Roi(orderCardCx(card) - ORDER_PICK_MARKER_W / 2, ORDER_PICK_MARKER_Y, ORDER_PICK_MARKER_W, ORDER_PICK_MARKER_H)

    /** [orderPickMarker] 的搜索窗，余量同「锚点搜索窗口」一节（横向 ±0.003，纵向 ±0.004）。 */
    fun searchOrderPickMarker(card: Int): Roi {
        val m = orderPickMarker(card)
        return Roi(m.x - 0.003f, m.y - 0.004f, m.w + 0.006f, m.h + 0.008f)
    }

    val ORDER_CONFIRM_BUTTON = Roi(0.410f, 0.830f, 0.180f, 0.075f)

    private const val PORTRAIT_FIRST_CX = 0.1242f
    /** 与 [SKILL_SERVANT_STEP_X] 同值：头像和技能图标在同一块从者面板里。 */
    private const val PORTRAIT_STEP_X = 0.2005f
    private const val PORTRAIT_CY = 0.5556f
    private const val PORTRAIT_W = 0.020f
    private const val PORTRAIT_H = 0.030f

    fun servantPortrait(servant: Int): Roi {
        require(servant in 1..3) { "servant 必须在 1..3，实际 $servant" }
        val cx = PORTRAIT_FIRST_CX + PORTRAIT_STEP_X * (servant - 1)
        return Roi(cx - PORTRAIT_W / 2, PORTRAIT_CY - PORTRAIT_H / 2, PORTRAIT_W, PORTRAIT_H)
    }

    val DETAIL_CLOSE = Roi(0.100f, 0.340f, 0.020f, 0.040f)

    val DETAIL_ART_REF = Roi(0.2757f, 0.2676f, 0.0699f, 0.1139f)

    /** 「决定」按钮内部平台区，边界定法见上。置灰时这里从 0.8289 沉到 0.4416。 */
    val CONFIRM_OK = Roi(0.5404f, 0.5630f, 0.1818f, 0.0574f)

    /**
     * 「取消」按钮内部平台区。同帧参照物：两张 fixture 里 V 精确相等
     * （enabled 0.8286 / disabled 0.8284），比总 spec §7.0-bis 描述的
     * 「几乎完全一致」更理想。
     */
    val CONFIRM_CANCEL = Roi(0.2727f, 0.5630f, 0.1818f, 0.0574f)

    val TURN_DIGIT = Roi(0.7412f, 0.1167f, 0.0105f, 0.0315f)

    val SEARCH_TURN_DIGIT = Roi(
        TURN_DIGIT.x - 0.003f,
        TURN_DIGIT.y - 0.004f,
        TURN_DIGIT.w + 0.006f,
        TURN_DIGIT.h + 0.008f,
    )

    // ---- 帧间稳定性（D1 修法 (b)）----

    val STABILITY = Roi(0.20f, 0.10f, 0.60f, 0.60f)

    val SPEED_UP_TAP = Roi(0.4952f, 0.2730f, 0.0100f, 0.0100f)

    val ANCHOR_SPEEDUP_INDICATOR = Roi(0.0421f, 0.2176f, 0.0547f, 0.0417f)

    val SEARCH_SPEEDUP_INDICATOR = Roi(0.0168f, 0.1759f, 0.1178f, 0.1296f)

    val SUPPORT_LABEL_TEMPLATE = PixelRect(636, 428, 74, 40)

    /**
     * 标签列的搜索区：x 630..716（模板左上角 x 630..642；十帧上的峰 x 恒为 635/636），
     * y 218..1080（模板顶边 218..1040）——上沿 = 视口顶 [SUPPORT_VIEWPORT_TOP] 再往上一个标签高（40），
     * 让露出一截的标签也被打分（再由阈值挡掉）；下沿到画面底。
     */
    val SUPPORT_LABEL_SEARCH = PixelRect(630, 218, 86, REFERENCE_HEIGHT - 218)

    val SUPPORT_GRAND_LABEL_TEMPLATE = PixelRect(858, 422, 56, 42)

    val SUPPORT_GRAND_LABEL_SEARCH = PixelRect(852, 218, 68, REFERENCE_HEIGHT - 218)

    const val SUPPORT_VIEWPORT_TOP = 258
    const val SUPPORT_VIEWPORT_BOTTOM = 1064

    fun supportNameCrop(labelY: Int, grand: Boolean = false): PixelRect =
        if (grand) PixelRect(950, labelY - 18, 520, 52) else PixelRect(790, labelY - 18, 550, 52)

    /** 选助战的点击点：x 1000、y labelY+20——名字板中部（名字板 x 约 613..1482），不点头像（头像点了是看详情）。 */
    const val SUPPORT_TAP_X = 1000
    const val SUPPORT_TAP_DY = 20

    const val SUPPORT_DRAG_X = 1290
    const val SUPPORT_DRAG_LOW_Y = 950
    const val SUPPORT_DRAG_HIGH_Y = 350

    /** 助战列表右侧滚动条的中心列，避开轨道两端的边框。 */
    const val SUPPORT_SCROLLBAR_X = 2209
    val SUPPORT_SCROLLBAR_Y = 268..1058
    const val SUPPORT_SCROLLBAR_TIP_Y = 1062

    val SUPPORT_LIST_REGION = PixelRect(280, SUPPORT_VIEWPORT_TOP, 1470, SUPPORT_VIEWPORT_BOTTOM - SUPPORT_VIEWPORT_TOP)

    /**
     * 客将（蓝底）判别的取样块：x 584..607、y labelY−15 … labelY+29（24×45）——头像框右边、名字板左边那条条目底色，
     * 名字板同一行，所以只要名字框在视口里它就在视口里（Task 0 量的 x 1000–1240、y labelY−75…−45 那块在最上面一条会越出视口，
     * 置灰帧 277 那条量到的是职阶栏）。分数见 `SupportList.NPC_MIN_SATURATION`。
     */
    fun supportNpcProbe(labelY: Int): PixelRect = PixelRect(584, labelY - 15, 24, 45)

    val CLASS_ICON_CENTER_X = 355..375
    val CLASS_ICON_CENTER_DY = -134..-84

    val RARITY_STAR_CENTER_DY = 10..54

    val RARITY_STAR_CENTER_DY_GRAND = 58..102

    internal val RARITY_STAR_LAYOUTS: List<StarLayout> = listOf(
        StarLayout(1, grail = true, slotX = intArrayOf(513), nextX = 491),
        StarLayout(2, grail = true, slotX = intArrayOf(491, 513), nextX = 468),
        StarLayout(3, grail = true, slotX = intArrayOf(468, 491, 513), nextX = 446),
        StarLayout(4, grail = true, slotX = intArrayOf(472, 487, 502, 517), nextX = 459),
        StarLayout(5, grail = true, slotX = intArrayOf(459, 474, 489, 502, 517), nextX = null),
        StarLayout(1, grail = false, slotX = intArrayOf(544), nextX = 522),
        StarLayout(2, grail = false, slotX = intArrayOf(522, 544), nextX = 500),
        StarLayout(3, grail = false, slotX = intArrayOf(500, 522, 544), nextX = 477),
        StarLayout(4, grail = false, slotX = intArrayOf(477, 499, 521, 543), nextX = 455),
        StarLayout(5, grail = false, slotX = intArrayOf(455, 478, 500, 523, 545), nextX = null),
    )

    val SUPPORT_LEVEL_ROW_DY = listOf(-119, -98)

    /** 中心在 labelY+[dy] 的等级行：x 400–590、y 中心 ±22（190×44，[SUPPORT_LEVEL_ROW_DY] 同一出处）。 */
    fun supportLevelRow(labelY: Int, dy: Int): PixelRect = PixelRect(400, labelY + dy - 22, 190, 44)

    fun supportNpRow(labelY: Int, grand: Boolean = false): PixelRect =
        if (grand) PixelRect(965, labelY + 52, 510, 44) else PixelRect(790, labelY + 52, 690, 44)

    /** 场景锚点搜索窗的余量：横向 ±8 px、纵向 ±6 px（与「锚点搜索窗口」一节 ±0.003 / ±0.004 同一量级）。 */
    const val MENU_SEARCH_MARGIN_X = 8
    const val MENU_SEARCH_MARGIN_Y = 6

    /** 锚点框 [t] 外扩 [MENU_SEARCH_MARGIN_X] / [MENU_SEARCH_MARGIN_Y] 的搜索窗，换成归一化坐标。 */
    fun menuSearch(t: PixelRect): Roi = Roi(
        (t.left - MENU_SEARCH_MARGIN_X).toFloat() / REFERENCE_WIDTH,
        (t.top - MENU_SEARCH_MARGIN_Y).toFloat() / REFERENCE_HEIGHT,
        (t.width + 2 * MENU_SEARCH_MARGIN_X).toFloat() / REFERENCE_WIDTH,
        (t.height + 2 * MENU_SEARCH_MARGIN_Y).toFloat() / REFERENCE_HEIGHT,
    )

    val EXP_TITLE_TEMPLATE = PixelRect(1205, 278, 268, 56)

    /** 金色横幅的「牵绊」和黑色面板的「与从者的牵绊加深了」，避开立绘、等级和奖励。 */
    val BOND_LEVEL_BANNER_TEMPLATE = PixelRect(995, 176, 320, 104)
    val BOND_LEVEL_MESSAGE_TEMPLATE = PixelRect(1278, 488, 412, 56)

    val BOND_CE_TYPE_TEMPLATE = PixelRect(1120, 900, 136, 38)
    val BOND_CE_HINT_TEMPLATE = PixelRect(1044, 1002, 288, 46)

    /** 获得页点任意位置都会打开详情，沿用卡片右侧点位。 */
    val TAP_BOND_CE_NEXT = 1750 to 540

    val BOND_CE_DETAIL_TYPE_TEMPLATE = PixelRect(2074, 94, 128, 38)
    val BOND_CE_CLOSE_TEMPLATE = PixelRect(146, 42, 82, 42)
    val TAP_BOND_CE_CLOSE = 190 to 63

    val ENTRY_TOKEN_REQUIRED_TEMPLATE = PixelRect(988, 353, 400, 59)
    val ENTRY_TOKEN_RETURN_TEMPLATE = PixelRect(932, 522, 482, 62)

    val DROPS_TITLE_TEMPLATE = PixelRect(402, 52, 330, 56)

    val EVENT_REWARD_HINT_TEMPLATE = PixelRect(1036, 66, 396, 48)

    val FRIEND_REQUEST_TEMPLATE = PixelRect(905, 250, 566, 58)

    val AP_RECOVER_TITLE_TEMPLATE = PixelRect(1082, 56, 214, 48)

    val APPLE_CONFIRM_TITLE_TEMPLATE = PixelRect(984, 80, 406, 48)

    val APPLE_GOLD_ASK_TEMPLATE = PixelRect(1040, 410, 272, 62)

    val SUPPORT_TITLE_TEMPLATE = PixelRect(1885, 10, 352, 86)

    val REFRESH_TITLE_TEMPLATE = PixelRect(1072, 170, 232, 62)

    val APPLE_NAME_TEMPLATE_GOLD = PixelRect(912, 416, 84, 50)
    val APPLE_NAME_TEMPLATE_SILVER = PixelRect(912, 638, 84, 50)
    val APPLE_NAME_TEMPLATE_BRONZE = PixelRect(912, 518, 84, 50)
    val APPLE_NAME_TEMPLATE_COPPER = PixelRect(912, 739, 84, 50)

    val APPLE_NAME_SEARCH = PixelRect(896, 152, 208, 710)

    /** 战利品页右下「下一步」。战利品格子点了会弹详情，这一页**不能**点空白处（[RESULT_BLANK]）。 */
    val TAP_DROPS_NEXT = 1890 to 960

    /** 活动点数报酬页右下「下一步」。 */
    val TAP_EVENT_REWARD_NEXT = 1892 to 961

    /** 好友申请页左下「结束」（规格里叫「不申请」）。右边「申请好友」在约 (1660, 922)，不点。 */
    val TAP_FRIEND_DECLINE = 722 to 922

    /** 连续出击弹窗右下「连续出击」。左边「关闭」在约 (893, 877)。 */
    val TAP_CONTINUE_SORTIE = 1488 to 877

    /** 白银 / 青铜 / 赤铜确认弹窗「决定」（带滑条那一版；默认数量就是「刚好够」，README 第二组）。 */
    val TAP_APPLE_CONFIRM_OK = 1490 to 877

    /** 黄金确认弹窗「决定」——没有滑条，按钮比另一版高 30 px。 */
    val TAP_APPLE_CONFIRM_OK_GOLD = 1490 to 847

    /** 助战列表右上「列表更新」按钮。 */
    val TAP_REFRESH = 1523 to 194

    /** 「列表更新」确认弹窗「是」。左边「否」在约 (891, 846)。 */
    val TAP_REFRESH_YES = 1485 to 846

    /** 牵绊页、经验页下方「请点击游戏界面」那一行的中间：点它翻到下一页。 */
    val TAP_RESULT_BLANK = 1188 to 970

    const val AP_DRAG_X = 1188
    const val AP_DRAG_FROM_Y = 720
    const val AP_DRAG_TO_Y = 320
}
