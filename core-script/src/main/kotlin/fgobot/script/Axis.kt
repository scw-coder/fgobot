package fgobot.script

import fgobot.vision.EssenceSlot
import fgobot.vision.ServantClass
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer

@Serializable
data class Axis(
    val name: String,
    /** 开战时实际在场的三位。 */
    val servants: List<ServantRef>,
    val turns: List<TurnSpec>,
    /** 后排助战的编队位置 4..6 分别对应换人动作的候补 1..3，不参与首发核对。 */
    val benchSupport: ServantRef? = null,
) {
    /** 连续出击要找的助战。前后排合计至多一位，不指定时为 null。 */
    val supportRef: ServantRef? get() = benchSupport ?: servants.singleOrNull { it.support }
}

@Serializable
data class ServantRef(
    val pos: Int,
    val label: String,
    val cls: ServantClass? = null,
    val rarity: Int? = null,
    val support: Boolean = false,
    val minLevel: Int? = null,
    val minNp: Int? = null,
    val grand: Boolean = false,
    /** 各栏须同时满足。同栏任一 72×22 RGB 模板匹配即可，未设置的栏不限。 */
    val essences: Map<EssenceSlot, @Serializable(with = EssenceTemplatesSerializer::class) Set<String>> = emptyMap(),
)

/** 旧轴每栏只有一个 Base64 字符串。单选仍写成字符串，多选才写数组。 */
internal object EssenceTemplatesSerializer : JsonTransformingSerializer<Set<String>>(SetSerializer(String.serializer())) {
    override fun transformDeserialize(element: JsonElement): JsonElement =
        if (element is JsonPrimitive && element.isString) JsonArray(listOf(element)) else element

    override fun transformSerialize(element: JsonElement): JsonElement =
        if (element is JsonArray && element.size == 1) element.single() else element
}

@Serializable
data class TurnSpec(val actions: List<AxisAction>)

/** 命令卡的挑选方式。`ANY` 是 spec §4.3 定义的「真·任意」。 */
@Serializable
enum class PickType { BUSTER, ARTS, QUICK, ANY }

/**
 * 一条选卡规则：卡型 [type]，[servant] 非空时只认这个场上位置（1..3）的从者的卡。
 *
 * [AxisAction.Pick.orElse] 的元素。`servant` 与 `Skill.servant` 一样是场上位置，
 * `resolveByName` 会用同一个置换重写它。
 */
@Serializable
data class PickRule(val type: PickType, val servant: Int? = null)

@Serializable
sealed interface AxisAction {

    @Serializable
    @SerialName("skill")
    data class Skill(val servant: Int, val slot: Int, val target: Int? = null) : AxisAction

    @Serializable
    @SerialName("masterSkill")
    data class MasterSkill(val slot: Int, val target: Int? = null) : AxisAction

    @Serializable
    @SerialName("attack")
    data object Attack : AxisAction

    @Serializable
    @SerialName("pickNoble")
    data class PickNoble(val servant: Int) : AxisAction

    /**
     * [type] 与 [slot] 二选一，由 `AxisParser` 校验（spec §4.4）。
     *
     * 子项目 E（E spec E3，即那次设计评审）扩展了字段、没有加 op：
     * [servant] 只在这个场上位置的从者的卡里找；[orElse] 是前面找不到时按顺序再试的规则。
     * 两者只跟 [type] 走，按卡位选卡（[slot]）不能带。都带默认值、`Json` 不编码默认值，
     * 所以老轴读写不变。
     */
    @Serializable
    @SerialName("pick")
    data class Pick(
        val type: PickType? = null,
        val slot: Int? = null,
        val servant: Int? = null,
        val orElse: List<PickRule> = emptyList(),
    ) : AxisAction {
        /**
         * 按顺序要试的规则；按卡位选卡时为空。只读 getter（无 backing field），不进序列化。
         *
         * 第一条是 `(type, servant)` 本身，后面接 [orElse]——把「主规则」和「否则」摊平成一张表，
         * `CardResolver` 只管从头试到尾。
         */
        val rules: List<PickRule>
            get() = type?.let { listOf(PickRule(it, servant)) + orElse } ?: emptyList()
    }

    @Serializable
    @SerialName("orderChange")
    data class OrderChange(val field: Int, val bench: Int, val slot: Int = 3) : AxisAction

    /**
     * 先看牌（子项目 E，E spec E4）：放技能之前点「攻击」，按本回合 `attack` 之后那三条选卡规则
     * 试选一遍（`pickNoble` 不试，放技能前宝具通常没满），都选得出就点「返回」接着放技能；
     * 有一条选不出就先点「返回」再停机，技能一个没动。
     *
     * 无参数：拿同一套规则来检查，检查条件和实际选卡永远对得上（E4 的裁定）。
     * 每回合至多一个、必须在 `attack` 之前，由 `AxisParser` 校验。展开成三步是 `compileAxis` 的事。
     *
     * **⚠ 同一回合里排在它后面的 `orderChange` 换下了被指名的位置时，这次先看牌没有意义**：先看牌用的是
     * 换人之前那位从者的参考图、换人之前那手牌，而正式选卡会用换人后重取的参考图重新读牌——试选通过
     * 不说明正式选卡选得出，试选落空也可能是冤枉停机。最坏只是白看一次（正式选卡照常按 E1 认不准就停、
     * 规则落空就停），所以 `AxisParser` 不拦这种写法（裁定 R14：拦了会改变哪些轴能读进来）。
     * 手写 JSON 时把 `peekCards` 写在那条 `orderChange` 后面就能看换人之后的牌；App 编辑器保存这一回合时
     * 会把它挪回第一个（裁定 R13），又回到上面那种情形。
     */
    @Serializable
    @SerialName("peekCards")
    data object PeekCards : AxisAction
}
