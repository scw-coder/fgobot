package fgobot.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class InputInjectorTest {

    /** 记录收到的点击，供断言。 */
    private class Recorder(private val result: Boolean = true) : InputInjector {
        val taps = mutableListOf<Pair<Float, Float>>()
        override fun tap(nx: Float, ny: Float): Boolean {
            taps += nx to ny
            return result
        }
    }

    @Test
    fun `tapChecked 在派发成功时正常返回`() {
        val r = Recorder(result = true)
        r.tapChecked(0.5f, 0.5f)
        assertEquals(listOf(0.5f to 0.5f), r.taps)
    }

    @Test
    fun `tapChecked 在派发失败时抛异常并带上坐标`() {
        val r = Recorder(result = false)
        try {
            r.tapChecked(0.25f, 0.75f)
            fail("派发失败时必须抛异常，否则调用方会把没发出去的点击当成已发出")
        } catch (e: IllegalStateException) {
            assertTrue("异常信息要带坐标才能定位：${e.message}", e.message!!.contains("0.25"))
            assertTrue("异常信息要带坐标才能定位：${e.message}", e.message!!.contains("0.75"))
        }
    }

    /** 只实现了滑动的假注入器：点击用不到，滑动结果可控。 */
    private class SwipeRecorder(private val result: Boolean) : InputInjector {
        val swipes = mutableListOf<List<Number>>()
        override fun tap(nx: Float, ny: Float): Boolean = error("本测试不该点击")
        override fun swipe(nx1: Float, ny1: Float, nx2: Float, ny2: Float, moveMs: Long, holdMs: Long): Boolean {
            swipes += listOf(nx1, ny1, nx2, ny2, moveMs, holdMs)
            return result
        }
    }

    /**
     * 既有假实现（战斗集成测试等）只写了 `tap`，默认实现让它们不用改；
     * 但默认实现必须是「明说不支持」而不是「静默返回 true/false」——
     * 前者会让调用方以为列表已经拖过、去读一帧没变的画面。
     */
    @Test
    fun `默认实现不支持滑动`() {
        val r = Recorder()
        try {
            r.swipe(0.5f, 0.8f, 0.5f, 0.2f, 600L, 400L)
            fail("没实现滑动的注入器必须明确报错")
        } catch (e: IllegalStateException) {
            assertTrue("报错要说清是不支持滑动：${e.message}", e.message!!.contains("不支持滑动"))
        }
        assertTrue("默认实现不能借道点击", r.taps.isEmpty())
    }

    @Test
    fun `swipeChecked 失败抛异常`() {
        val r = SwipeRecorder(result = false)
        try {
            r.swipeChecked(0.25f, 0.75f, 0.5f, 0.125f, 600L, 400L)
            fail("滑动没完成时必须抛异常，否则调用方会去读一帧列表没动的画面")
        } catch (e: IllegalStateException) {
            listOf("0.25", "0.75", "0.5", "0.125").forEach {
                assertTrue("异常信息要带两端坐标才能定位：${e.message}", e.message!!.contains(it))
            }
        }
        assertEquals("参数要原样透传", listOf(listOf<Number>(0.25f, 0.75f, 0.5f, 0.125f, 600L, 400L)), r.swipes)
    }

    @Test
    fun `swipeChecked 成功时正常返回`() {
        val r = SwipeRecorder(result = true)
        r.swipeChecked(0.5f, 0.8f, 0.5f, 0.2f, 600L, 400L)
        assertEquals(1, r.swipes.size)
    }
}
