package fgobot.vision

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 职介枚举。名录（`servants.tsv` 的 `class` 列写枚举名）与助战列表的职介图标识别共用它，
 * 所以条目数与中文名都钉死：多一个少一个都意味着名录脚本的映射表与这里对不上。
 */
class ServantClassTest {

    @Test
    fun `一共 15 个职介`() {
        assertEquals(15, ServantClass.entries.size)
    }

    @Test
    fun `中文名互不相同`() {
        val cns = ServantClass.entries.map { it.cn }
        assertEquals(cns.size, cns.toSet().size)
    }

    @Test
    fun `枚举名与中文名逐一对应`() {
        assertEquals(
            listOf(
                "SABER" to "剑", "ARCHER" to "弓", "LANCER" to "枪", "RIDER" to "骑",
                "CASTER" to "术", "ASSASSIN" to "杀", "BERSERKER" to "狂", "SHIELDER" to "盾",
                "RULER" to "裁", "AVENGER" to "仇", "ALTER_EGO" to "他人格",
                "MOON_CANCER" to "月癌", "FOREIGNER" to "降临者", "PRETENDER" to "伪装者",
                "BEAST" to "兽",
            ),
            ServantClass.entries.map { it.name to it.cn },
        )
    }
}
