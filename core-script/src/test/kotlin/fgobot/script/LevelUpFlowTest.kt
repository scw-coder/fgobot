package fgobot.script

import fgobot.script.LevelUpDecision.Finish
import fgobot.script.LevelUpDecision.Halt
import fgobot.script.LevelUpDecision.Tap
import fgobot.script.LevelUpDecision.Wait
import fgobot.vision.LevelUpButton
import fgobot.vision.LevelUpScene
import fgobot.vision.LevelUpScene.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LevelUpFlowTest {
    private var now = 100_000L
    private var flow = LevelUpFlow(now)

    private fun frame(scene: LevelUpScene, advance: Long = 100L): LevelUpDecision {
        now += advance
        return flow.step(scene, now)
    }

    private fun submit(scene: LevelUpScene, button: LevelUpButton) {
        assertEquals(Wait, frame(scene))
        assertEquals(button, (frame(scene) as Tap).button)
        assertEquals(Wait, frame(scene))
    }

    private fun recommend() {
        submit(EMPTY, LevelUpButton.RECOMMEND)
        submit(RECOMMEND, LevelUpButton.EXECUTE)
    }

    private fun enhance() {
        recommend()
        submit(FILLED, LevelUpButton.ENHANCE)
        submit(CONFIRM, LevelUpButton.CONFIRM)
    }

    private fun ascend() {
        submit(ASCENDABLE, LevelUpButton.OPEN_ASCENSION)
        submit(ASCENSION, LevelUpButton.ENHANCE)
        submit(ASCENSION_CONFIRM, LevelUpButton.CONFIRM)
    }

    @Test fun `两轮强化分别跳过光环和成功页，漏掉光环仍可正常收尾`() {
        enhance()
        assertEquals(Wait, frame(UNKNOWN))
        assertEquals(LevelUpButton.SKIP, (frame(ANIMATION) as Tap).button)
        assertEquals(LevelUpButton.SKIP, (frame(RESULT) as Tap).button)
        assertEquals(Wait, frame(RESULT))
        assertEquals(LevelUpButton.SKIP, (frame(RESULT, 700L) as Tap).button)
        assertEquals(Wait, frame(UNKNOWN))
        enhance()
        assertEquals(LevelUpButton.SKIP, (frame(RESULT) as Tap).button)
        val done = frame(CAPPED) as Finish
        assertTrue(done.message.contains("等级上限"))
        assertTrue(done.message.contains("2 次"))
        assertEquals(done, frame(EMPTY))
    }

    @Test fun `启动已经满级不点推荐`() {
        val done = frame(CAPPED) as Finish
        assertTrue(done.message.contains("0 次"))
        assertEquals(done, frame(EMPTY))
        assertEquals(done, frame(EMPTY))
    }

    @Test fun `大成功溢出在首次结果前出现也计入本轮并保留弹窗`() {
        enhance()
        val done = frame(OVERFLOW) as Finish
        assertTrue(done.message.contains("1 次"))
        assertEquals(done, frame(RESULT))
    }

    @Test fun `满级结果出现时不重复计数也不继续点击`() {
        enhance()
        frame(RESULT)
        val done = frame(LIMIT_RESULT) as Finish
        assertTrue(done.message.contains("1 次"))
        assertEquals(done, frame(EMPTY))
    }

    @Test fun `进入灵基再临不点同位置的强化`() {
        recommend()
        val stopped = frame(ASCENSION) as Finish
        assertEquals(stopped, frame(FILLED))
    }

    @Test fun `默认不自动再临，有按钮也停在满级页`() {
        val done = frame(ASCENDABLE) as Finish
        assertEquals(done, frame(ASCENDABLE))
        assertEquals(done, frame(ASCENSION))
    }

    @Test fun `自动再临在满级结果跳过后核对素材，完成后继续升级，遇到圣杯转临停止`() {
        flow = LevelUpFlow(now, autoAscend = true)
        enhance()
        assertEquals(LevelUpButton.SKIP, (frame(LIMIT_RESULT) as Tap).button)
        ascend()
        assertEquals(LevelUpButton.SKIP, (frame(ANIMATION) as Tap).button)
        assertEquals(LevelUpButton.SKIP, (frame(ASCENSION_RESULT) as Tap).button)
        assertEquals(Wait, frame(ASCENSION_RESULT))
        assertEquals(Wait, frame(UNKNOWN))
        submit(BACK_TO_LEVEL, LevelUpButton.BACK_TO_LEVEL)
        enhance()
        assertEquals(LevelUpButton.SKIP, (frame(RESULT) as Tap).button)
        val done = frame(CAPPED) as Finish
        assertTrue(done.message.contains("2 次"))
        assertEquals(done, frame(ASCENDABLE))
    }

    @Test fun `溢出需连续两帧，每次强化只关闭一次，不重复统计结果`() {
        flow = LevelUpFlow(now, autoAscend = true)
        enhance()
        assertEquals(Wait, frame(OVERFLOW))
        assertEquals(Wait, frame(UNKNOWN))
        submit(OVERFLOW, LevelUpButton.CLOSE_OVERFLOW)
        assertEquals(LevelUpButton.SKIP, (frame(LIMIT_RESULT) as Tap).button)
        assertEquals(Wait, frame(OVERFLOW))
        assertEquals(Wait, frame(OVERFLOW))
        ascend()
        frame(ASCENSION_RESULT)
        submit(BACK_TO_LEVEL, LevelUpButton.BACK_TO_LEVEL)
        enhance()
        assertEquals(LevelUpButton.SKIP, (frame(RESULT) as Tap).button)
        submit(OVERFLOW, LevelUpButton.CLOSE_OVERFLOW)
        val done = frame(CAPPED) as Finish
        assertTrue(done.message.contains("2 次"))
    }

    @Test fun `自动再临可从可再临页开始，材料不足时绝不强化`() {
        flow = LevelUpFlow(now, autoAscend = true)
        submit(ASCENDABLE, LevelUpButton.OPEN_ASCENSION)
        val done = frame(ASCENSION_BLOCKED) as Finish
        assertTrue(done.message.contains("不足"))
        assertEquals(done, frame(ASCENSION))
        assertEquals(done, frame(ASCENSION_CONFIRM))
    }

    @Test fun `重复从者警告在任何模式都立即暂停，保留滑动确认`() {
        for (enabled in listOf(false, true)) {
            flow = LevelUpFlow(now, autoAscend = enabled)
            if (enabled) ascend() else enhance()
            val done = frame(DUPLICATE) as Finish
            assertTrue(done.message.contains("暂停"))
            assertTrue(done.message.contains("手动"))
            assertEquals(done, frame(DUPLICATE))
            assertEquals(done, frame(ASCENSION_CONFIRM))
            assertEquals(done, frame(ANIMATION))
        }
    }

    @Test fun `同位置的普通强化和再临互不代替，不能跳过材料检查和结果`() {
        flow = LevelUpFlow(now, autoAscend = true)
        recommend()
        for (scene in listOf(ASCENDABLE, ASCENSION, ASCENSION_CONFIRM)) {
            repeat(2) { assertEquals(Wait, frame(scene)) }
        }
        submit(FILLED, LevelUpButton.ENHANCE)
        repeat(2) { assertEquals(Wait, frame(ASCENSION_CONFIRM)) }
        submit(CONFIRM, LevelUpButton.CONFIRM)
        repeat(2) { assertEquals(Wait, frame(ASCENDABLE)) }
        frame(RESULT)
        submit(ASCENDABLE, LevelUpButton.OPEN_ASCENSION)
        for (scene in listOf(FILLED, ASCENSION_CONFIRM)) {
            repeat(2) { assertEquals(Wait, frame(scene)) }
        }
        submit(ASCENSION, LevelUpButton.ENHANCE)
        repeat(2) { assertEquals(Wait, frame(CONFIRM)) }
        submit(ASCENSION_CONFIRM, LevelUpButton.CONFIRM)
        for (scene in listOf(RESULT, LIMIT_RESULT, BACK_TO_LEVEL, EMPTY)) {
            repeat(2) { assertEquals(Wait, frame(scene)) }
        }
        assertTrue(frame(UNKNOWN, 90_000L) is Halt)
    }

    @Test fun `再临对话只加速两次，仍能点报酬，未知弹窗不点且九十秒后停机`() {
        flow = LevelUpFlow(now, autoAscend = true)
        ascend()
        assertEquals(LevelUpButton.SKIP, (frame(ASCENSION_RESULT) as Tap).button)
        repeat(2) {
            assertEquals(Wait, frame(UNKNOWN, 700L))
            assertEquals(LevelUpButton.SKIP, (frame(ASCENSION_DIALOGUE) as Tap).button)
        }
        assertEquals(Wait, frame(ASCENSION_DIALOGUE, 1_000L))
        assertEquals(LevelUpButton.SKIP, (frame(ASCENSION_RESULT) as Tap).button)
        assertEquals(Wait, frame(UNKNOWN, 87_299L))
        assertTrue(frame(UNKNOWN, 1L) is Halt)
    }

    @Test fun `材料不足弹窗立即正常退出，不点底层推荐按钮`() {
        enhance()
        frame(RESULT)
        recommend()
        val done = frame(NO_MATERIALS) as Finish
        assertTrue(done.message.contains("经验卡"))
        assertTrue(done.message.contains("1 次"))
        assertEquals(done, frame(RECOMMEND))
        assertEquals(done, frame(FILLED))
    }

    @Test fun `启动已有素材时拒绝执行`() {
        assertEquals(Wait, frame(FILLED))
        val stopped = frame(FILLED) as Halt
        assertTrue(stopped.message.contains("清空"))
        assertEquals(stopped, frame(CONFIRM))
        assertEquals(stopped, frame(EMPTY))
    }

    @Test fun `空素材页短暂闪过后允许填入，持续为空则正常结束`() {
        recommend()
        assertEquals(Wait, frame(EMPTY))
        assertEquals(Wait, frame(EMPTY))
        submit(FILLED, LevelUpButton.ENHANCE)
        submit(CONFIRM, LevelUpButton.CONFIRM)
        frame(RESULT)
        recommend()
        assertEquals(Wait, frame(EMPTY))
        assertTrue(frame(EMPTY, 1_500L) is Finish)
    }

    @Test fun `连续两帧须为预期场景，跳过步骤和误入别的页面均不点`() {
        for (scene in listOf(RESULT, RESULT, ANIMATION, CONFIRM, CONFIRM, EMPTY, UNKNOWN)) {
            assertEquals(Wait, frame(scene))
        }
        submit(EMPTY, LevelUpButton.RECOMMEND)
        for (scene in listOf(FILLED, FILLED, CONFIRM, CONFIRM, RESULT, ANIMATION)) {
            assertEquals(Wait, frame(scene))
        }
        submit(RECOMMEND, LevelUpButton.EXECUTE)
        assertEquals(Wait, frame(FILLED))
        assertEquals(Wait, frame(UNKNOWN))
        submit(FILLED, LevelUpButton.ENHANCE)
        assertEquals(Wait, frame(CONFIRM))
        assertEquals(Wait, frame(UNKNOWN))
        submit(CONFIRM, LevelUpButton.CONFIRM)
    }

    @Test fun `点击执行后推荐弹窗卡住，不重新执行`() {
        recommend()
        repeat(10) { assertEquals(Wait, frame(RECOMMEND)) }
        assertTrue(frame(RECOMMEND, 8_000L) is Halt)
    }

    @Test fun `未见强化结果时绝不开始下一轮或重复确认`() {
        enhance()
        for (scene in listOf(CONFIRM, CONFIRM, ANIMATION, UNKNOWN, EMPTY, EMPTY, RECOMMEND)) {
            val decision = frame(scene)
            if (scene != ANIMATION) assertEquals(Wait, decision)
        }
        val stopped = frame(UNKNOWN, 25_000L) as Halt
        assertTrue(stopped.message.contains("超时"))
        assertEquals(stopped, frame(RESULT))
    }

    @Test fun `演出和结果补点分别受次数及时间限制，补点不会推迟超时`() {
        enhance()
        for (scene in listOf(ANIMATION, RESULT)) {
            repeat(4) {
                assertEquals(LevelUpButton.SKIP, (frame(scene, 700L) as Tap).button)
                assertEquals(Wait, frame(scene))
            }
            assertEquals(Wait, frame(scene, 700L))
        }
        assertTrue(frame(RESULT, 9_000L) is Halt)
    }

    @Test fun `全程未知有限等待，不补点`() {
        repeat(79) { assertEquals(Wait, frame(UNKNOWN)) }
        assertTrue(frame(UNKNOWN) is Halt)
    }
}
