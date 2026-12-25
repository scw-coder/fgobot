package fgobot.app

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.widget.doAfterTextChanged
import fgobot.vision.EssenceSlot
import fgobot.vision.Frame
import fgobot.vision.Rois
import fgobot.vision.SupportEssenceReader
import java.util.Base64
import kotlin.concurrent.thread

/** 编辑器的礼装要求。截图只在选择期间解码，保存的轴不依赖文件路径或读取权限。 */
internal class EssencePicker(private val activity: Activity) {
    private val presets by lazy {
        activity.openGameResource("support-essences.tsv").bufferedReader().useLines(::parseEssenceCatalog)
    }

    private val byTemplate by lazy { presets.associateBy { it.template } }

    private fun preview(template: String, label: String) = ImageView(activity).apply {
        val bytes = Base64.getDecoder().decode(template)
        val pixels = IntArray(bytes.size / 3) { i ->
            android.graphics.Color.rgb(bytes[i * 3].toInt() and 255, bytes[i * 3 + 1].toInt() and 255, bytes[i * 3 + 2].toInt() and 255)
        }
        setImageBitmap(Bitmap.createBitmap(pixels, SupportEssenceReader.WIDTH, SupportEssenceReader.HEIGHT, Bitmap.Config.ARGB_8888))
        contentDescription = label
    }

    fun controls(
        current: EssenceRequirements,
        importImage: () -> Unit,
        change: (EssenceRequirements) -> Unit,
    ): View = with(activity) {
        stack().apply {
            append(stack(true).apply {
                flex(caption("礼装要求", 14, bold = true))
                addView(Button(context).apply {
                    styleAction(size = 13)
                    text = "从助战截图选取"
                    setOnClickListener { importImage() }
                })
            })
            append(caption("同栏任选其一，各栏须同时满足。后两栏仅戴冠战可用。", 12, Ink.secondary), 4)
            for (slot in EssenceSlot.entries) {
                val codes = current[slot].orEmpty()
                fun editSlot() = choosePreset(slot, codes) { selected ->
                    change(if (selected.isEmpty()) current - slot else current + (slot to selected))
                }
                append(stack(true).apply {
                    addView(caption(slot.cn, 13), px(85), px(44))
                    if (codes.size == 1) addView(preview(codes.single(), slot.cn).apply {
                        setOnClickListener { editSlot() }
                    }, px(62), px(26))
                    flex(Button(context).apply {
                        styleAction(size = 13)
                        text = when (codes.size) {
                            0 -> "不限 · 选择礼装"
                            1 -> byTemplate[codes.first()]?.name ?: "截图礼装"
                            else -> "已选 ${codes.size} 张 · 任一"
                        }
                        contentDescription = "${slot.cn}，$text"
                        setOnClickListener { editSlot() }
                    }, gap = 4)
                    if (codes.isNotEmpty()) addView(Button(context).apply {
                        styleAction(Ink.blush, Ink.red, 12)
                        text = "清除"
                        contentDescription = "清除${slot.cn}"
                        setOnClickListener { change(current - slot) }
                    }, LinearLayout.LayoutParams(px(48), px(44)).apply { marginStart = px(5) })
                }, 6)
                if (codes.size > 1) {
                    append(stack(true).apply {
                        setPadding(px(89), 0, 0, 0)
                        for (code in codes.take(3)) {
                            addView(preview(code, byTemplate[code]?.name ?: "截图礼装"),
                                LinearLayout.LayoutParams(px(50), px(22)).apply { marginEnd = px(5) })
                        }
                        if (codes.size > 3) addView(caption("＋${codes.size - 3}", 12, Ink.secondary))
                        setOnClickListener { editSlot() }
                    }, 3)
                }
            }
        }
    }

    private fun choosePreset(slot: EssenceSlot, current: Set<String>, select: (Set<String>) -> Unit) = with(activity) {
        val selected = current.toMutableSet()
        // 当前已选的排在前面，包含不在内置名录里的截图，搜索时也不丢勾选状态。
        val options = current + byTemplate.keys
        val search = EditText(this).apply { hint = "搜名称、简称或图鉴编号"; setSingleLine() }
        val list = stack()
        val scroll = ScrollView(this).apply { addView(list) }
        val summary = caption("", 13, Ink.secondary)
        fun refreshSummary() {
            summary.text = if (selected.isEmpty()) "未选择时不限礼装" else "已选 ${selected.size} 张，匹配任意一张即可"
        }
        val dialog = AlertDialog.Builder(this).setTitle("选择${slot.cn}")
            .setView(stack().apply {
                setPadding(px(16), 0, px(16), 0)
                append(search)
                append(summary, 4)
                addView(scroll, LinearLayout.LayoutParams(-1, -2, 1f).apply { topMargin = px(6) })
            })
            .setNegativeButton("取消", null)
            .setPositiveButton("确定") { _, _ -> if (selected != current) select(selected.toSet()) }
            .create()
        fun update(query: String) {
            list.removeAllViews()
            scroll.scrollTo(0, 0)
            for (code in options) {
                val item = byTemplate[code]
                val name = item?.name ?: "截图礼装"
                if (!(item?.matches(query) ?: name.contains(query))) continue
                list.append(choiceRow(code, name, code in selected) { checked ->
                    if (checked) selected.add(code) else selected.remove(code)
                    refreshSummary()
                }, 4)
            }
            if (list.childCount == 0) list.append(caption("没有找到，可返回从助战截图选取。", 13, Ink.secondary), 12)
        }
        search.doAfterTextChanged { update(it.toString().trim()) }
        refreshSummary()
        update("")
        dialog.show()
    }

    private fun choiceRow(code: String, label: String, selected: Boolean, change: (Boolean) -> Unit) = with(activity) {
        val check = CheckBox(this).apply {
            text = label
            textSize = 14f
            setTextColor(Ink.navy)
            isChecked = selected
            setOnCheckedChangeListener { _, checked -> change(checked) }
        }
        stack(true).apply {
            background = ripple(surface(Ink.page, 8))
            setPadding(px(6), px(4), px(6), px(4))
            addView(preview(code, label), px(98), px(34))
            flex(check, gap = 6)
            setOnClickListener { check.toggle() }
        }
    }

    fun importImage(uri: Uri, applySelection: (EssenceRequirements) -> Unit) = with(activity) {
        val loading = AlertDialog.Builder(this).setMessage("正在识别助战礼装…").setCancelable(false).show()
        thread(name = "support-essences") {
            val result = runCatching {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                val w = Rois.REFERENCE_WIDTH
                val h = Rois.REFERENCE_HEIGHT
                require(opts.outWidth == w && opts.outHeight == h) { "请选择 ${w}×${h} 的助战列表原始截图，请勿裁剪或缩放" }
                opts.inJustDecodeBounds = false
                opts.inPreferredConfig = Bitmap.Config.ARGB_8888
                val bitmap = requireNotNull(contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }) {
                    "无法读取图片"
                }
                val pixels = IntArray(w * h)
                try {
                    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                } finally {
                    bitmap.recycle()
                }
                screenshotEssences(Frame(w, h, pixels))
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                loading.dismiss()
                result.fold(
                    onSuccess = { chooseScreenshot(it, applySelection) },
                    onFailure = { AlertDialog.Builder(this).setTitle("截图读取失败").setMessage(it.message)
                        .setPositiveButton("知道了", null).show() },
                )
            }
        }
    }

    private fun chooseScreenshot(choices: List<EssenceChoice>, applySelection: (EssenceRequirements) -> Unit) = with(activity) {
        val selected = mutableSetOf<EssenceChoice>()
        val list = stack().apply {
            setPadding(px(16), 0, px(16), 0)
            append(caption("同栏可多选，勾选的礼装会追加到原有选择中。", 13, Ink.secondary))
        }
        for ((row, group) in choices.groupBy { it.row }) {
            list.append(caption("第 ${row} 位助战", 14, bold = true), 12)
            for (choice in group) {
                list.append(choiceRow(choice.template, choice.slot.cn, false) { checked ->
                    if (checked) selected.add(choice) else selected.remove(choice)
                }, 4)
            }
        }
        AlertDialog.Builder(this).setTitle("点选截图中的礼装")
            .setView(ScrollView(this).apply { addView(list) })
            .setNegativeButton("取消", null)
            .setPositiveButton("添加") { _, _ ->
                if (selected.isNotEmpty()) {
                    applySelection(selected.groupBy({ it.slot }, { it.template }).mapValues { it.value.toSet() })
                }
            }
            .show()
    }
}
