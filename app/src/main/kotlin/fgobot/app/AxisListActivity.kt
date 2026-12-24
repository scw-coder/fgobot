package fgobot.app

import android.app.Activity
import android.graphics.Color
import androidx.core.graphics.drawable.toDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.CheckedTextView
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.Gravity
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import fgobot.script.AxisBundle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 轴列表：新建 / 复制 / 重命名 / 删除 / 设为当前 / 进入编辑。
 *
 * 界面用内置 [ListView] 而不是 RecyclerView——后者要加依赖，而这里最多几十条，
 * 换不来任何东西（本计划的全局约束：不加新依赖）。
 *
 * 每次操作之后整表重建（[render]）。轴的条数是个位数，重建的代价可以忽略，
 * 换来的是「界面状态永远等于磁盘状态」，没有增量更新那些同步 bug。
 *
 */
class AxisListActivity : Activity() {

    private lateinit var store: AxisStore
    private lateinit var listView: ListView
    private lateinit var count: TextView
    private var entries: List<AxisStore.AxisEntry> = emptyList()

    /**
     * 当前选中的轴 id，**列表选中状态的唯一真相源**。
     *
     * 不直接用 `listView.checkedItemPosition`：`ListView.setAdapter` 内部会
     * `clearChoices()`，而本页每次操作后都整表重建，勾选必然掉。改为记 id、
     * 重建后按 id 找回位置重新勾上——顺带解决了「点一下↑就得重选一次」那种没法连点的问题。
     *
     * 为 null 表示还没选过：此时 [render] 用「当前轴」做默认，也就是进页面时
     * 默认选中被设为当前的那条。
     */
    private var selectedId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 目录名 "axes" 只在 axisStoreIn 里出现一次，不在这里自己拼（裁定 B1）。
        store = axisStoreIn(filesDir)

        // CHOICE_MODE_SINGLE 是 Java 父类 AbsListView 的静态常量，写全父类名而不是
        // 经 ListView 访问（裁定 B3）。
        listView = ListView(this).apply {
            choiceMode = AbsListView.CHOICE_MODE_SINGLE
            divider = Color.TRANSPARENT.toDrawable()
            dividerHeight = px(8)
            selector = Color.TRANSPARENT.toDrawable()
            setOnItemClickListener { _, _, position, _ -> selectedId = entries.getOrNull(position)?.id }
        }

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button(R.string.axis_new) { onNew() })
            addView(button(R.string.axis_edit) { withSelected(allowBroken = false) { openEditor(it.id) } })
            addView(button(R.string.axis_set_current) {
                withSelected(allowBroken = false) { store.setCurrent(it.id); render() }
            })
            addView(button(R.string.axis_backup) { onBackupMenu() })
        }
        val buttons2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button(R.string.axis_duplicate) {
                withSelected(allowBroken = false) { e ->
                    // 选中副本而不是原件：复制完通常是要去改副本。
                    selectedId = store.duplicate(e.id, e.name + " 副本")
                    render()
                }
            })
            addView(button(R.string.axis_rename) { withSelected(allowBroken = false) { onRename(it) } })
            // 损坏的条目只允许删除——这是它被列出来的全部意义
            addView(button(R.string.axis_delete) { withSelected(allowBroken = true) { onDelete(it) } })
            addView(narrowButton("↑") { withSelected(allowBroken = false) { store.moveUp(it.id); render() } })
            addView(narrowButton("↓") { withSelected(allowBroken = false) { store.moveDown(it.id); render() } })
        }

        count = caption("", 13, Ink.secondary)
        val content = stack().apply {
            setPadding(px(16), px(12), px(16), px(10))
            append(pageHeading(getString(R.string.axis_list_title), count))
            append(buttons, 16)
            append(buttons2, 6)
            addView(listView, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { topMargin = px(14) })
            append(caption(getString(R.string.axis_label_note), 12, Ink.secondary), 10)
            // 从者名录的数据来源及授权必须在应用内可见。
            append(caption(getString(R.string.data_attribution), 11, Ink.secondary), 6)
        }
        setContentView(FrameLayout(this).apply {
            fitsSystemWindows = true
            addView(content, FrameLayout.LayoutParams(MATCH, MATCH))
        })
    }

    /** 从编辑界面回来时磁盘可能变了，必须重读——onCreate 里读一次是不够的。 */
    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onPause() {
        super.onPause()
        OverlayService.notifyAxisLibraryChanged()
    }

    private fun render() {
        entries = store.list()
        val current = store.currentId()
        // 没选过就默认选中当前轴。放在这里而不是 onCreate：onResume 每次回来都会
        // 走一遍 render，而"还没选过"这个状态只由 selectedId 是否为 null 表示。
        if (selectedId == null) selectedId = current
        count.text = getString(R.string.axis_count, entries.size)
        val rows = entries.map { entry -> entry.name + if (entry.broken) "（损坏，只能删除）" else "" }
        listView.adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_single_choice, rows) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val entry = entries[position]
                return (super.getView(position, convertView, parent) as CheckedTextView).apply {
                    val active = entry.id == current
                    setTextColor(if (entry.broken) Ink.red else Ink.navy)
                    textSize = 15f
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = px(58)
                    setTypeface(null, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                    text = if (active) "当前  ·  ${rows[position]}" else rows[position]
                    setCompoundDrawablesRelativeWithIntrinsicBounds(
                        if (active) symbol(Glyph.COMPASS, 0xffc68b13.toInt(), 20)
                        else symbol(Glyph.LAYERS, Ink.secondary, 18), null, null, null,
                    )
                    compoundDrawablePadding = px(10)
                    background = StateListDrawable().apply {
                        addState(intArrayOf(android.R.attr.state_checked), surface(Ink.sky, 14, Ink.blue))
                        addState(intArrayOf(), surface(Color.WHITE, 14, Ink.border))
                    }
                    setPadding(px(14), px(10), px(10), px(10))
                }
            }
        }
        // 必须排在 setAdapter 之后：setAdapter 内部会 clearChoices()。
        val pos = entries.indexOfFirst { it.id == selectedId }
        if (pos >= 0) {
            listView.setItemChecked(pos, true)
            listView.setSelectionFromTop(pos, px(66))
        } else selectedId = null
    }

    private fun selected(): AxisStore.AxisEntry? = entries.firstOrNull { it.id == selectedId }

    private fun withSelected(allowBroken: Boolean, action: (AxisStore.AxisEntry) -> Unit) {
        val e = selected()
        if (e == null) {
            toast("先选一条轴")
            return
        }
        if (e.broken && !allowBroken) {
            toast("这条轴的文件损坏了，只能删除")
            return
        }
        action(e)
    }

    private fun onNew() {
        askText("新轴的名字", "") { name ->
            if (name.isBlank()) { toast("名字不能为空"); return@askText }
            val id = store.create(newAxis(name))
            store.setCurrent(id)
            selectedId = id
            render()
            openEditor(id)
        }
    }

    private fun onRename(e: AxisStore.AxisEntry) {
        askText("改名", e.name) { name ->
            if (name.isBlank()) { toast("名字不能为空"); return@askText }
            store.save(e.id, rename(store.load(e.id), name))
            render()
        }
    }

    private fun onDelete(e: AxisStore.AxisEntry) {
        AlertDialog.Builder(this)
            .setMessage("删除「${e.name}」？删了就没有了。要留底的话先用「备份 → 导出全部」。")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                store.delete(e.id)
                selectedId = null           // 选中的那条没了，回落到「当前轴」
                render()
            }
            .show()
    }

    // ---- 备份 / 导出 / 导入 ----

    /**
     * 四个动作塞进一个对话框，而不是往按钮排里再加四个。
     *
     * 那两排已经挤到要用窄按钮了（`minWidth` 默认 88dp，本机约 231px，多几个就把一排顶爆——
     * 编辑器里的 `↑↓×` 正是这么被量成 0 宽、在界面上彻底消失的）。备份是低频操作，
     * 多一次点击换回一排能看的按钮。
     */
    private fun onBackupMenu() {
        val items = arrayOf(
            "导出全部（覆写 ${BackupFiles.BACKUP_NAME}）",
            "导出选中的这一条",
            "从文件导入",
            "清理备份文件",
        )
        AlertDialog.Builder(this)
            .setTitle("备份（${BackupFiles.DIR}）")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> onExportAll()
                    1 -> withSelected(allowBroken = false) { onExportOne(it) }
                    2 -> onImport()
                    else -> onCleanup()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun onExportAll() {
        val good = entries.count { !it.broken }
        val broken = entries.size - good
        try {
            val name = BackupStore.writeBackup(this, store.exportAll(exportedAt = timestamp()))
            info(
                "已导出 $good 条轴到\n${BackupFiles.DIR}/$name" +
                    if (broken > 0) "\n\n$broken 条损坏的轴无法导出。" else ""
            )
        } catch (e: Exception) {
            info("导出失败：${e.message}")
        }
    }

    private fun onExportOne(entry: AxisStore.AxisEntry) {
        try {
            val text = AxisBundle.serialize(listOf(store.load(entry.id)), exportedAt = timestamp())
            val name = BackupStore.writeSingle(this, BackupFiles.singleName(entry.name, stamp()), text)
            info("已导出「${entry.name}」到\n${BackupFiles.DIR}/$name")
        } catch (e: Exception) {
            info("导出失败：${e.message}")
        }
    }

    private fun onImport() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
        runCatching {
            intent.putExtra(
                DocumentsContract.EXTRA_INITIAL_URI,
                DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents",
                    "primary:${BackupFiles.DIR}",
                ),
            )
        }
        startActivityForResult(intent, REQ_IMPORT)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_IMPORT || resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        try {
            val n = store.importAll(BackupStore.read(this, uri))
            selectedId = null
            render()
            info("已导入 $n 条轴，接在原有的后面。原有的轴一条都没动。")
        } catch (e: Exception) {
            // 用对话框而不是 toast：这里的报错要指到「第几条轴、第几个回合」，toast 装不下也留不住。
            info("导入失败：${e.message}")
        }
    }

    private fun onCleanup() {
        val files = try {
            BackupStore.list(this)
        } catch (e: Exception) {
            info("读不到备份目录：${e.message}")
            return
        }
        if (files.isEmpty()) {
            info("${BackupFiles.DIR} 里没有本 App 生成的文件。")
            return
        }
        // 固定备份默认不勾：来清理的人想清的是攒下来的单条导出，不是那份底。
        val checked = BooleanArray(files.size) { files[it].name != BackupFiles.BACKUP_NAME }
        val labels = files.map { "${it.name}（${BackupFiles.humanSize(it.size)}）" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("清理备份文件")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                val victims = files.filterIndexed { i, _ -> checked[i] }.map { it.uri }
                if (victims.isEmpty()) return@setPositiveButton
                val n = try {
                    BackupStore.delete(this, victims)
                } catch (e: Exception) {
                    info("删除失败：${e.message}")
                    return@setPositiveButton
                }
                info("删掉了 $n 个文件。" + if (n < victims.size) "有 ${victims.size - n} 个删不掉。" else "")
            }
            .show()
    }

    /** 文件名里的时间戳，形如 `0830-2210`。 */
    private fun stamp(): String = SimpleDateFormat("MMdd-HHmm", Locale.US).format(Date())

    /** 信封里的导出时间，给人读的。 */
    private fun timestamp(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    /** 会被读、需要留在屏幕上的消息用对话框；一闪而过的用 [toast]。 */
    private fun info(msg: String) {
        AlertDialog.Builder(this).setMessage(msg).setPositiveButton("知道了", null).show()
    }

    private fun openEditor(id: String) {
        startActivity(Intent(this, AxisEditActivity::class.java).putExtra(AxisEditActivity.EXTRA_ID, id))
    }

    private fun askText(title: String, initial: String, onOk: (String) -> Unit) {
        val input = EditText(this).apply { setText(initial) }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setNegativeButton("取消", null)
            .setPositiveButton("确定") { _, _ -> onOk(input.text.toString().trim()) }
            .show()
    }

    private fun button(textRes: Int, onClick: () -> Unit) = Button(this).apply {
        text = getString(textRes)
        when (textRes) {
            R.string.axis_new -> styleAction(Ink.blue, Color.WHITE)
            R.string.axis_delete -> styleAction(Ink.blush, Ink.red)
            R.string.axis_edit, R.string.axis_set_current -> styleAction()
            else -> styleAction(Color.WHITE, Ink.secondary)
        }
        layoutParams = LinearLayout.LayoutParams(0, -2, if (textRes == R.string.axis_set_current) 1.4f else 1f).apply {
            marginEnd = px(4)
        }
        setOnClickListener { onClick() }
    }

    private fun narrowButton(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        styleAction(Color.WHITE, Ink.blue, 18)
        contentDescription = if (label == "↑") "上移" else "下移"
        layoutParams = LinearLayout.LayoutParams(px(44), -2).apply { marginEnd = px(4) }
        setOnClickListener { onClick() }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private companion object {
        const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT

        /** 导入用的 startActivityForResult 请求码。本页只有这一个，取什么值都行。 */
        const val REQ_IMPORT = 1
    }
}
