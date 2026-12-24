package fgobot.app

import fgobot.script.ServantRef
import fgobot.vision.EssenceSlot
import fgobot.vision.ServantClass

/**
 * 轴里标了助战的那位，在名录里对应的**目标集合**（spec 决定 11「开跑前校验」）。
 *
 * [Ok.ids] 通常只有一位；岸波白野（424 / 425，同名同职介同星级、技能组一致）是两位，认出哪位都算命中。
 * [Ok.display] 是给悬浮窗看的「名字（职介）」，需要星级区分时「名字（职介·N★）」，与 [choiceLabel] 同格式；
 * 要求冠位再接「·冠位」，设了下限再接「·Lv≥X·宝具≥Y」（没设的那项不写），如「伊丽莎白·巴托里（枪·5★·冠位·Lv≥100·宝具≥2）」。
 * [Ok.minLevel] / [Ok.minNp] 照抄轴里的 [ServantRef.minLevel] / [ServantRef.minNp]（spec 决定 12），`null` = 不限。
 * [Ok.grand] 照抄 [ServantRef.grand]：要求助战为冠位从者（[EntryReading.grand]）。
 */
sealed interface SupportTarget {
    data class Ok(
        val ids: Set<Int>,
        val display: String,
        val minLevel: Int? = null,
        val minNp: Int? = null,
        val grand: Boolean = false,
        val essences: EssenceRequirements = emptyMap(),
    ) : SupportTarget
    data class Refused(val message: String) : SupportTarget
}

/**
 * 开跑前把助战 [ref] 解析成目标集合；不过就拒绝，提示该去编辑器补哪一项。
 *
 * - 名字（[ServantRef.label]，按名录正式名精确比较）不在名录 → 「助战「X」不在名录里」；
 * - 该名字职介不止一种而没填职介，或填的职介名录里这个名字没有 → 「请在编辑器给「X」选职介」；
 * - 「名字 + 职介」星级不止一种而没填星级，或填的星级对不上 → 「请在编辑器给「X」选星级」。
 *
 * 「填了但对不上」也拒绝：否则目标集合为空，开跑后只会一路滑到底、刷新三次停机，
 * 不如开跑前就指出是哪一项写错了。只有一种职介 / 星级时不填也行——名录能补全。
 */
fun resolveSupportTarget(ref: ServantRef, all: List<ServantEntry>): SupportTarget {
    val name = ref.label.trim()
    val byName = all.filter { it.cn == name }
    if (byName.isEmpty()) return SupportTarget.Refused("助战「${ref.label}」不在名录里")

    val askClass = SupportTarget.Refused("请在编辑器给「${ref.label}」选职介")
    val byClass = when (ref.cls) {
        null -> if (byName.map { it.cls }.distinct().size > 1) return askClass else byName
        else -> byName.filter { it.cls == ref.cls }.ifEmpty { return askClass }
    }

    val askRarity = SupportTarget.Refused("请在编辑器给「${ref.label}」选星级")
    val byRarity = when (ref.rarity) {
        null -> if (byClass.map { it.rarity }.distinct().size > 1) return askRarity else byClass
        else -> byClass.filter { it.rarity == ref.rarity }.ifEmpty { return askRarity }
    }
    val minimum = (listOfNotNull(
        "冠位".takeIf { ref.grand },
        ref.minLevel?.let { "Lv≥$it" },
        ref.minNp?.let { "宝具≥$it" },
    ) + ref.essences.keys.map { it.cn }).joinToString("") { "·$it" }
    return SupportTarget.Ok(
        ids = byRarity.mapTo(mutableSetOf()) { it.id },
        display = choiceLabel(byRarity.first(), all, extra = minimum),
        minLevel = ref.minLevel,
        minNp = ref.minNp,
        grand = ref.grand,
        essences = ref.essences,
    )
}

/**
 * 助战列表里读到的一条。
 *
 * @param candidates 名字 OCR 经 [DisplayNameIndex.candidatesOf] 给出的候选 id；空 = 名字不认识。
 * @param cls 职介图标认出的职介；`null` = 没认出。
 * @param rarity 数出来的星级；`null` = 没数出。
 * @param npc 蓝底「客将从者」（系统助战）。
 * @param level 读到的当前从者等级（`SupportLevelReader.pickLevel`）；`null` = 没读（见 [readsLevel]）或读不出。
 * @param np 读到的宝具等级（`SupportLevelReader.parseNp`）；`null` = 没读（见 [readsNp]）或读不出。
 * @param grand 这一条带有冠位标识（戴冠战版式或天蓝色头像框）。
 */
data class EntryReading(
    val candidates: Set<Int>,
    val cls: ServantClass?,
    val rarity: Int?,
    val npc: Boolean,
    val level: Int? = null,
    val np: Int? = null,
    val grand: Boolean = false,
    /** null 表示未检查，空集合表示已检查但没有一栏匹配。 */
    val matchedEssences: Set<EssenceSlot>? = null,
)

/**
 * 决定 11「认列表里的一条」第 4 步：候选先按认出的职介过滤、再按认出的星级过滤；没认出的那一项不过滤。
 * [byId] 里查不到的候选在要过滤时丢掉（无从比较）。客将规则不在这里，见 [isSupportHit]。
 */
internal fun narrowCandidates(r: EntryReading, byId: Map<Int, ServantEntry>): Set<Int> =
    r.candidates
        .filter { id -> r.cls == null || byId[id]?.cls == r.cls }
        .filter { id -> r.rarity == null || byId[id]?.rarity == r.rarity }
        .toSet()

/**
 * 决定 11 第 5 步：这一条是不是要找的助战。
 *
 * 客将一律不算；过滤后为空不算；过滤后的候选**全部**落在 [target] 里才算。
 * 「全部」而非「任一」是整条规则的要害：同名多职介而职介没认出时，候选里既有目标也有别人，
 * 这时点下去可能点错人——宁可找不到（看得见、可重跑），不点错。
 * 推论：名字唯一的从者职介星级没认出也命中；岸波白野因为目标就是两位，认出哪位都命中。
 */
fun isSupportHit(r: EntryReading, target: Set<Int>, byId: Map<Int, ServantEntry>): Boolean {
    if (r.npc) return false
    val narrowed = narrowCandidates(r, byId)
    return narrowed.isNotEmpty() && target.containsAll(narrowed)
}

/**
 * 决定 11 第 5 步再加决定 12 第 7 步：按名字 / 职介 / 星级命中（上面那个重载），**且**读到的等级、宝具不低于 [target] 的下限，
 * **且**要求冠位时这一条有冠位标识。
 * 设了下限的那一项未知（[EntryReading.level] / [EntryReading.np] 为 `null`）即不命中——宁可找不到，不点错；没设的那项不管。
 * 没设下限、不要求冠位时与上面那个重载逐字相同。
 */
fun isSupportHit(r: EntryReading, target: SupportTarget.Ok, byId: Map<Int, ServantEntry>): Boolean =
    isEquippedHit(r, target, byId) &&
        atLeast(r.level, target.minLevel) && atLeast(r.np, target.minNp)

/** 按名字 / 职介 / 星级命中，且冠位这一项满足（要求冠位时须认出冠位标识）——还没看等级、宝具。 */
internal fun isNamedHit(r: EntryReading, target: SupportTarget.Ok, byId: Map<Int, ServantEntry>): Boolean =
    (!target.grand || r.grand) && isSupportHit(r, target.ids, byId)

private fun isEquippedHit(r: EntryReading, target: SupportTarget.Ok, byId: Map<Int, ServantEntry>): Boolean =
    isNamedHit(r, target, byId) && r.matchedEssences.orEmpty().containsAll(target.essences.keys)

/** 下限 [min] 为 `null`（不限）→ 真；否则 [value] 读出来了且 ≥ [min]。 */
private fun atLeast(value: Int?, min: Int?): Boolean = min == null || (value != null && value >= min)

/**
 * 决定 12 第 6 步：这一条要不要读等级——目标设了等级下限、且这一条按决定 11 已经命中、冠位这一项也满足（不命中的不多花 OCR）。
 * `SessionLoop` 按它决定读不读，[SupportScan] 按它在停机报文里决定写不写「Lv..」，两处同一口径。
 */
internal fun readsLevel(r: EntryReading, target: SupportTarget.Ok, byId: Map<Int, ServantEntry>): Boolean =
    target.minLevel != null && isEquippedHit(r, target, byId)

/** 同 [readsLevel]，宝具那一项。 */
internal fun readsNp(r: EntryReading, target: SupportTarget.Ok, byId: Map<Int, ServantEntry>): Boolean =
    target.minNp != null && isEquippedHit(r, target, byId)

/**
 * 编辑器选从者对话框里的一行：「名字（职介）」；同名同职介而星级不同的（伊丽莎白·巴托里、BB）
 * 带上星级「名字（职介·N★）」。岸波白野两位星级也相同，显示一样——不区分（决定 11）。
 */
fun choiceLabel(e: ServantEntry, all: List<ServantEntry>): String = choiceLabel(e, all, extra = "")

/** [choiceLabel] 括号里再接 [extra]（[resolveSupportTarget] 接「·冠位·Lv≥X·宝具≥Y」）。 */
private fun choiceLabel(e: ServantEntry, all: List<ServantEntry>, extra: String): String {
    val suffix = if (rarityNeeded(e, all)) "·${e.rarity}★" else ""
    return "${e.cn}（${e.cls.cn}$suffix$extra）"
}

/**
 * [e] 的「名字 + 职介」在名录里星级不止一种（伊丽莎白·巴托里、BB），即只有带上星级才分得清是哪位。
 * [choiceLabel] 带不带「·N★」、编辑器 `setServant` 填不填 `rarity` 都按它——两处必须同一个口径。
 */
internal fun rarityNeeded(e: ServantEntry, all: List<ServantEntry>): Boolean =
    all.asSequence()
        .filter { it.cn == e.cn && it.cls == e.cls }
        .map { it.rarity }
        .distinct()
        .count() > 1
