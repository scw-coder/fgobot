package fgobot.app

import fgobot.script.Axis
import fgobot.script.AxisBundle
import fgobot.script.AxisParser
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class AxisStore(private val dir: File) {

    /**
     * @param broken 该文件解析失败。**列出来而不是跳过**——静默跳过会让
     *   「我的轴不见了」无从查起。界面上对 broken 的条目只提供删除。
     */
    data class AxisEntry(val id: String, val name: String, val broken: Boolean)

    /**
     * 列出全部轴。
     *
     * ### 排序
     *
     * 1. **损坏项永远排最后**——这是它被列出来的全部意义（界面上只给删除）。
     * 2. 正常项按 [ORDER] 文件里登记的顺序排。
     * 3. 没登记过的（新建/复制出来的、或从别处拷进来的）排在已登记项**之后**，
     *    其内部按名字排——保证"没排过序的那批"顺序仍然可预测。
     * 4. 没有 [ORDER] 文件时整体退回按名字排，与加入排序功能之前的行为一致，
     *    因此老轴库不需要任何迁移。
     *
     * ### [ORDER] 文件是提示，不是真相
     *
     * 它可能缺失、可能含已删的 id、可能漏掉新轴——以上全部容错，最坏情况只是
     * 顺序退回按名字排。**它永远不能成为「轴不见了」的原因**：轴的存在与否只由
     * `axis-*.json` 决定，本函数先枚举文件、再拿 [ORDER] 去排，而不是反过来照着
     * [ORDER] 去找文件。
     */
    fun list(): List<AxisEntry> {
        val files = dir.listFiles { f: File -> f.isFile && f.name.startsWith(PREFIX) && f.name.endsWith(SUFFIX) }
            ?: return emptyList()
        val entries = files.map { f ->
            val id = f.name.removeSuffix(SUFFIX)
            try {
                AxisEntry(id, AxisParser.parse(f.readText()).name, broken = false)
            } catch (e: Exception) {
                AxisEntry(id, "（损坏：$id）", broken = true)
            }
        }
        val order = readOrder()
        // 未登记的一律给 Int.MAX_VALUE，落在已登记项之后；同为未登记时再按名字分先后。
        val rank = { e: AxisEntry -> order.indexOf(e.id).let { if (it < 0) Int.MAX_VALUE else it } }
        return entries.sortedWith(compareBy({ it.broken }, { rank(it) }, { it.name }))
    }

    /** 把 [id] 在**正常项**序列里往前挪一格。已在首位、或 id 不存在时什么都不做。 */
    fun moveUp(id: String) = move(id, -1)

    /** 把 [id] 在**正常项**序列里往后挪一格。已在末位、或 id 不存在时什么都不做。 */
    fun moveDown(id: String) = move(id, +1)

    /**
     * 挪动一格并把新顺序写回 [ORDER]。
     *
     * 顺序只在**正常项**上定义：损坏项固定排最后，不占位置，也不参与下标计算——
     * 否则"往上挪一格"会在损坏项旁边表现得忽快忽慢。
     *
     * 写回的是**当前真实存在的正常项**，所以已删轴在 [ORDER] 里的残留会顺手被清掉，
     * 不需要单独的清理逻辑。
     */
    private fun move(id: String, delta: Int) {
        val ids = list().filter { !it.broken }.map { it.id }.toMutableList()
        val from = ids.indexOf(id)
        if (from < 0) return
        val to = from + delta
        if (to !in ids.indices) return
        ids.add(to, ids.removeAt(from))
        writeOrder(ids)
    }

    /** 把正常项的顺序写回 [ORDER]。调用方给的就是最终顺序，本函数不做任何排序。 */
    private fun writeOrder(ids: List<String>) {
        dir.mkdirs()
        File(dir, ORDER).writeText(ids.joinToString("\n"))
    }

    private fun readOrder(): List<String> =
        File(dir, ORDER).takeIf { it.isFile }
            ?.readLines()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()

    fun load(id: String): Axis = AxisParser.parse(fileOf(id).readText())

    /**
     * 存一条轴。
     *
     * **先 `serialize → parse` 再落盘**：`parse` 会跑 `AxisParser` 的全部静态校验，
     * 不合法就抛、文件一个字节都不动。校验只有这一份，编辑器不写第二份。
     *
     * 落盘走「先写临时文件再改名」：直接覆写时进程被杀会留下半个文件，
     * 而半个 JSON 会变成一条「损坏」的轴——那是能避免的。
     *
     * 用 `Files.move(..., REPLACE_EXISTING)` 而不是 `File.renameTo`：
     * `renameTo` 在目标文件已存在时的行为随平台而异（Windows 上目标存在会直接失败），
     * 而覆盖已有轴正是 `save` 的常规用法——这里不能用一个「碰运气」的 API。
     */
    fun save(id: String, axis: Axis) {
        val text = AxisParser.serialize(axis)
        AxisParser.parse(text)          // 安全网：正常操作下永不抛，抛了说明编辑器有 bug
        dir.mkdirs()
        val tmp = File(dir, "$id$SUFFIX.tmp")
        tmp.writeText(text)
        Files.move(tmp.toPath(), fileOf(id).toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    fun exportAll(exportedAt: String): String =
        AxisBundle.serialize(list().filter { !it.broken }.map { load(it.id) }, exportedAt)

    fun importAll(text: String): Int {
        val axes = AxisBundle.parse(text)
        val existing = list().filter { !it.broken }.map { it.id }
        val created = axes.map { create(it) }
        writeOrder(existing + created)
        return axes.size
    }

    fun create(axis: Axis): String {
        val id = nextId()
        save(id, axis)
        return id
    }

    fun duplicate(id: String, newName: String): String = create(load(id).copy(name = newName))

    /** 删掉一条轴。若删的是当前轴，指针回退到剩下的第一条；没有剩下的就清空指针。 */
    fun delete(id: String) {
        fileOf(id).delete()
        if (readCurrentRaw() == id) {
            val next = list().firstOrNull { !it.broken }?.id
            if (next == null) currentFile().delete() else setCurrent(next)
        }
    }

    /**
     * 当前轴的 id；库里一条可用的轴都没有时返回 `null`。
     *
     * 指针指向不存在（或已损坏）的 id 时**回退到列表第一条**，但**不写回文件**——
     * 读操作带副作用会让「只是看一眼」也可能改动磁盘，排查时很误导。
     * 真正的修正发生在 [delete] 里。
     */
    fun currentId(): String? = choices().current?.id

    /** 快速切轴用同一次读取的顺序和当前项，避免为定位当前轴再解析一遍整个轴库。 */
    internal data class Choices(val entries: List<AxisEntry>, val current: AxisEntry?)

    internal fun choices(): Choices {
        val usable = list().filter { !it.broken }
        val stored = readCurrentRaw()
        return Choices(usable, usable.firstOrNull { it.id == stored } ?: usable.firstOrNull())
    }

    /** 弹窗打开期间可能发生重排、删除或导入。不能拿旧下标选新列表中的同位置项。 */
    internal fun selectChoice(entry: AxisEntry): Boolean {
        if (entry.broken || entry !in list()) return false
        if (readCurrentRaw() != entry.id) setCurrent(entry.id)
        return true
    }

    fun setCurrent(id: String) {
        dir.mkdirs()
        currentFile().writeText(id)
    }

    /** 库里一条轴都没有时，用 [defaultAxisJson] 种一条并设为当前。非空时什么都不做。 */
    fun seedIfEmpty(defaultAxisJson: String) {
        if (list().isNotEmpty()) return
        setCurrent(create(AxisParser.parse(defaultAxisJson)))
    }

    // ---- 内部 ----

    private fun fileOf(id: String) = File(dir, "$id$SUFFIX")

    private fun currentFile() = File(dir, CURRENT)

    private fun readCurrentRaw(): String? =
        currentFile().takeIf { it.isFile }?.readText()?.trim()?.ifEmpty { null }

    /**
     * 下一个可用 id：`axis-1`、`axis-2`…… 取**最小的、文件尚不存在的**那个正整数。
     *
     * 不用时间戳/随机数：那样测试就得注入时钟或随机源。这个算法是纯的、可复现的，
     * 而 id 只需要「在这个目录里唯一」，不需要全局唯一。
     */
    private fun nextId(): String {
        var n = 1
        while (fileOf("$PREFIX$n").exists()) n++
        return "$PREFIX$n"
    }

    private companion object {
        const val PREFIX = "axis-"
        const val SUFFIX = ".json"
        const val CURRENT = "current"
        const val ORDER = "order"
    }
}

/**
 * 按约定的目录名构造轴库。
 *
 * 目录名只在这里出现一次：Service 与两个 Activity 都要构造 `AxisStore`，
 * 三处各写一遍 `"axes"` 字面量的话，错一个的症状是「那个界面看到空轴库」，
 * 排查很费时。本工程已经为「同一件事有两处真相源」吃过亏。
 */
fun axisStoreIn(filesDir: File): AxisStore = AxisStore(File(filesDir, "axes"))
