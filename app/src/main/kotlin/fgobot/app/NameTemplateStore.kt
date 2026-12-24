package fgobot.app

import fgobot.vision.Frame
import fgobot.vision.NameTemplate
import fgobot.vision.TemplateIO
import java.io.File

/**
 * 名字模板库的存取。
 *
 * ### 目录布局
 *
 * ```
 * <dir>/index.tsv       正式名 \t 模板文件名      一个角色可以有多行
 * <dir>/tpl-<n>.tpl     TemplateIO 格式，与 anchor_*.tpl 同一套
 * ```
 *
 * **一个角色多行**是刻意的：部分从者在不同灵基形态下显示不同的名字
 * （「C.I.E.L」与「希耶尔」是同一角色），每种形态一张模板。
 *
 * ### 为什么目录是构造参数
 *
 * `filesDir` 是 Android 的东西。注入之后本类**一行 Android API 都不碰**，
 * 可以在 JVM 单测里用临时目录跑**真实文件 I/O**——而这一层的 bug 几乎全在
 * 文件边界上（索引指向不存在的文件、模板文件损坏），内存假实现一个都测不到。
 * 同一做法见 [AxisStore]。
 *
 * ### 坏条目一律跳过，不抛异常
 *
 * 模板库是**可再生的**：认不出就退回按槽位跑，下次遇到会重新 bootstrap。
 * 为一条坏模板让整个 App 起不来，代价完全不对称。
 */
class NameTemplateStore(private val dir: File) {

    private val index: File get() = File(dir, "index.tsv")

    fun load(): List<NameTemplate> {
        if (!index.isFile) return emptyList()
        return index.readLines().mapNotNull { line ->
            if (line.isBlank()) return@mapNotNull null
            val cols = line.split("\t")
            if (cols.size < 2) return@mapNotNull null
            val file = File(dir, cols[1])
            if (!file.isFile) return@mapNotNull null
            val frame = runCatching { file.inputStream().use(TemplateIO::read) }.getOrNull()
                ?: return@mapNotNull null
            NameTemplate(cols[0], frame)
        }
    }

    fun add(officialName: String, image: Frame) {
        require(!officialName.contains('\t')) { "正式名里不能含制表符：$officialName" }
        dir.mkdirs()
        // 取最小的、文件尚不存在的正整数，与 AxisStore 的 axis-<n> 同一做法
        var n = 1
        while (File(dir, "tpl-$n.tpl").exists()) n++
        val file = File(dir, "tpl-$n.tpl")
        file.outputStream().use { TemplateIO.write(it, image) }
        index.appendText("$officialName\t${file.name}\n")
    }
}
