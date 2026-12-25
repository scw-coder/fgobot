package fgobot.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 仅用随包资源和纯色背景组装测试帧，无需玩家截图。 */
class PublicTemplateTest {
    private fun frameWith(templateName: String, roi: Roi): Frame {
        val frame = Frame(2376, 1080, IntArray(2376 * 1080) { 0xff787878.toInt() })
        val tpl = TemplateIO.loadResource("fgobot/templates/anchor_$templateName.tpl")
        val rect = roi.toPixels(frame.width, frame.height)
        for (y in 0 until tpl.height) {
            tpl.pixels.copyInto(
                frame.pixels, (rect.top + y) * frame.width + rect.left,
                y * tpl.width, (y + 1) * tpl.width,
            )
        }
        return frame
    }

    @Test fun targetTitle() {
        val frame = frameWith("target_title", Rois.ANCHOR_TARGET_TITLE)
        assertEquals(Scene.TARGET_SELECT, SceneDetector().detect(frame))
    }

    @Test fun orderChangeTitle() {
        val frame = frameWith("order_title", Rois.ANCHOR_ORDER_TITLE)
        assertEquals(Scene.ORDER_CHANGE, SceneDetector().detect(frame))
    }

    @Test fun continuePrompt() {
        val frame = frameWith("continue_prompt", Rois.ANCHOR_CONTINUE_PROMPT)
        assertEquals(MenuScene.CONTINUE_PROMPT, MenuDetector().detect(frame))
    }

    @Test fun bondLevelUpTakesPriorityOverResult() {
        val frame = frameWith("battle_result", Rois.ANCHOR_BATTLE_RESULT)
        val detector = MenuDetector()
        assertEquals(MenuScene.RESULT, detector.detect(frame))
        fun overlay(name: String, rect: PixelRect) {
            val tpl = TemplateIO.loadResource("fgobot/templates/anchor_bond_level_$name.tpl")
            for (y in 0 until tpl.height) {
                tpl.pixels.copyInto(frame.pixels, (rect.top + y) * frame.width + rect.left,
                    y * tpl.width, (y + 1) * tpl.width)
            }
        }
        overlay("message", Rois.BOND_LEVEL_MESSAGE_TEMPLATE)
        assertEquals(MenuScene.RESULT, detector.detect(frame))
        overlay("banner", Rois.BOND_LEVEL_BANNER_TEMPLATE)
        assertEquals(MenuScene.BOND_LEVEL_UP, detector.detect(frame))
    }

    @Test fun packagedTemplatesAreReadable() {
        val root = File("src/main/resources")
        val templates = root.walkTopDown().filter { it.extension == "tpl" }.toList()
        assertTrue(templates.isNotEmpty())
        for (file in templates) {
            val path = file.relativeTo(root).invariantSeparatorsPath
            val template = TemplateIO.loadResource(path)
            assertEquals(path, 12L + 4L * template.width * template.height, file.length())
        }
    }
}
