package fgobot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 覆盖 [UnknownStreakGate] 的状态机，不需要设备/线程——这是 [ObserveLoop] 里
 * 「连续 N 帧 UNKNOWN 才报错」这条规则唯一能脱离 Android 独立验证的部分。
 */
class UnknownStreakGateTest {

    @Test
    fun `连续累加到阈值时恰好触发一次`() {
        val gate = UnknownStreakGate(limit = 3)
        assertFalse(gate.onFrame(true)) // 1
        assertFalse(gate.onFrame(true)) // 2
        assertTrue(gate.onFrame(true))  // 3，恰好达到阈值
    }

    @Test
    fun `中间出现非 UNKNOWN 帧后计数归零`() {
        val gate = UnknownStreakGate(limit = 3)
        assertFalse(gate.onFrame(true))  // 1
        assertFalse(gate.onFrame(true))  // 2
        assertFalse(gate.onFrame(false)) // 恢复识别，归零
        // 归零之后再喂两帧 UNKNOWN（相当于原来的第 3、4 帧），不应该已经达到阈值
        assertFalse(gate.onFrame(true))  // 归零后第 1 帧
        assertFalse(gate.onFrame(true))  // 归零后第 2 帧
        assertTrue(gate.onFrame(true))   // 归零后第 3 帧，重新达到阈值
    }

    @Test
    fun `跨过阈值后持续 UNKNOWN 不重复触发`() {
        val gate = UnknownStreakGate(limit = 3)
        gate.onFrame(true)
        gate.onFrame(true)
        assertTrue(gate.onFrame(true)) // 第 3 帧触发

        // 继续喂 UNKNOWN，不应该再触发
        assertFalse(gate.onFrame(true))
        assertFalse(gate.onFrame(true))
        assertFalse(gate.onFrame(true))
    }

    @Test
    fun `触发后恢复再次跨过阈值可以再次触发`() {
        val gate = UnknownStreakGate(limit = 3)
        gate.onFrame(true)
        gate.onFrame(true)
        assertTrue(gate.onFrame(true)) // 第一次触发

        assertFalse(gate.onFrame(false)) // 恢复，归零，同时清掉 alreadyReported

        gate.onFrame(true)
        gate.onFrame(true)
        assertTrue(gate.onFrame(true)) // 第二次独立的触发
    }

    @Test
    fun `reset 后行为等同于全新实例`() {
        val gate = UnknownStreakGate(limit = 3)
        gate.onFrame(true)
        gate.onFrame(true)
        assertTrue(gate.onFrame(true))

        gate.reset()

        assertFalse(gate.onFrame(true))
        assertFalse(gate.onFrame(true))
        assertTrue(gate.onFrame(true))
    }

    @Test
    fun `limit 为 1 时第一帧 UNKNOWN 就触发`() {
        val gate = UnknownStreakGate(limit = 1)
        assertTrue(gate.onFrame(true))
        assertFalse(gate.onFrame(true)) // 不重复触发
        assertEquals(false, gate.onFrame(false))
    }
}
