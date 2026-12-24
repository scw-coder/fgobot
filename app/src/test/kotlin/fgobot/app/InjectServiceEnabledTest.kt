package fgobot.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [containsEnabledService] 是 [isInjectServiceEnabled] 里唯一不挂 Context 的部分，
 * 单独测——`ENABLED_ACCESSIBILITY_SERVICES` 是冒号分隔的列表，大小写、分隔、
 * 前缀匹配这几处最容易写错，且这类字符串 bug 一旦上线只会表现成"引导页说没开、
 * 用户明明开了"这种很难联想到解析逻辑的症状。
 */
class InjectServiceEnabledTest {

    private val target = "fgobot.app/fgobot.app.InjectService"

    @Test
    fun `列表里只有目标服务时命中`() {
        assertTrue(containsEnabledService(target, target))
    }

    @Test
    fun `目标服务混在多个冒号分隔项里时命中`() {
        val enabled = "com.other/com.other.Service:$target:com.another/com.another.Service"
        assertTrue(containsEnabledService(enabled, target))
    }

    @Test
    fun `大小写不同也命中`() {
        assertTrue(containsEnabledService(target.uppercase(), target))
    }

    @Test
    fun `列表里没有目标服务时不命中`() {
        assertFalse(containsEnabledService("com.other/com.other.Service", target))
    }

    @Test
    fun `null 列表视为未启用`() {
        assertFalse(containsEnabledService(null, target))
    }

    @Test
    fun `空字符串列表视为未启用`() {
        assertFalse(containsEnabledService("", target))
    }

    /**
     * 列表里的项是目标服务名的前缀/超集，不能被当成命中——用精确相等而非
     * `contains`/`startsWith`，否则服务改名时若新旧名字互为前缀会产生假阳性。
     */
    @Test
    fun `名字前缀相同但不完全相等时不命中`() {
        assertFalse(containsEnabledService("$target.Extra", target))
        assertFalse(containsEnabledService(target.dropLast(1), target))
    }
}
