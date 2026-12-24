package fgobot.app

import fgobot.vision.EssenceSlot
import fgobot.vision.Frame
import fgobot.vision.MenuDetector
import fgobot.vision.MenuScene
import fgobot.vision.SupportEssenceReader
import fgobot.vision.SupportList

typealias EssenceRequirements = Map<EssenceSlot, Set<String>>

/** 从截图追加候选，保留之前选择的内置模板和其他栏。 */
internal fun EssenceRequirements.withAddedEssences(picked: EssenceRequirements): EssenceRequirements =
    this + picked.mapValues { (slot, codes) -> this[slot].orEmpty() + codes }

internal data class EssencePreset(val id: Int, val name: String, val aliases: String, val template: String) {
    fun matches(query: String): Boolean = query.isBlank() || id.toString() == query ||
        name.contains(query, ignoreCase = true) || aliases.contains(query, ignoreCase = true)
}

internal fun parseEssenceCatalog(lines: Sequence<String>): List<EssencePreset> =
    lines.filter { it.isNotBlank() }.map { line ->
        val (id, name, aliases, template) = line.split('\t')
        EssencePreset(id.toInt(), name, aliases, template)
    }.toList()

internal data class EssenceChoice(val row: Int, val slot: EssenceSlot, val template: String)

/** 用同一识别器导入和运行。保留原屏序号，未装备的栏位不能选作模板。 */
internal fun screenshotEssences(frame: Frame): List<EssenceChoice> {
    require(MenuDetector().detect(frame) == MenuScene.SUPPORT_LIST) { "请选择没有弹窗的游戏助战选择页截图" }
    return SupportList.entries(frame).flatMapIndexed { i, entry ->
        SupportEssenceReader.read(frame, entry).map { (slot, code) -> EssenceChoice(i + 1, slot, code) }
    }.also { require(it.isNotEmpty()) { "没有识别到完整的礼装，请换一张能看清礼装的原图" } }
}
