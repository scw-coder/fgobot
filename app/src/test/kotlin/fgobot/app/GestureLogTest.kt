package fgobot.app

import org.junit.Assert.assertEquals
import org.junit.Test

class GestureLogTest {

    private var now = 0L
    private fun log(capacity: Int = 3) = GestureLog(capacity) { now }

    @Test
    fun `按发生顺序列出，带相对停机时刻的毫秒数`() {
        val g = log()
        now = 1_000; g.add("点击 (1137, 836) 派发")
        now = 1_064; g.add("点击 (1137, 836) 已完成")
        now = 9_064
        assertEquals(
            listOf(
                "最近的注入记录（距写报告 ms）：",
                "  -8064  点击 (1137, 836) 派发",
                "  -8000  点击 (1137, 836) 已完成",
            ),
            g.format().lines(),
        )
    }

    @Test
    fun `只留最近几条`() {
        val g = log(capacity = 2)
        g.add("a"); g.add("b"); g.add("c")
        assertEquals(listOf("b", "c"), g.format().lines().drop(1).map { it.substringAfterLast("  ") })
    }

    @Test
    fun `一条都没有时照实说`() {
        assertEquals("最近的注入记录：无（这个进程里还没注入过）", log().format())
    }
}
