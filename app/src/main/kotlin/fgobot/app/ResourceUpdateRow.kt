package fgobot.app

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.widget.Button
import android.widget.Toast
import java.io.IOException
import kotlin.concurrent.thread

internal fun Activity.resourceUpdateRow() = stack(true).apply {
    val updates = resourceUpdates
    val label = caption("正在读取资源…", 13, Ink.secondary)
    label.minHeight = px(48)
    flex(label)
    val button = Button(context).apply {
        styleAction(Color.TRANSPARENT, Ink.blue, 14, 48, 10)
        text = "检查资源更新"
        isEnabled = false
    }
    addView(button)

    fun notifyUser(message: String) = Toast.makeText(this@resourceUpdateRow, message, Toast.LENGTH_LONG).show()
    fun busy(message: String) {
        button.isEnabled = false
        label.text = message
    }
    fun ready() {
        val revision = updates.revision
        label.text = if (revision == 0) "使用内置资源" else "资源 R$revision  ·  恢复内置"
        label.setTextColor(if (revision == 0) Ink.secondary else Ink.blue)
        label.isClickable = revision > 0
        button.isEnabled = true
    }
    fun stopped(): Boolean {
        if (OverlayService.instance == null) return true
        notifyUser("请先停止观察，再更新资源")
        return false
    }
    fun applyPack(pack: ResourceStore.Pending?) {
        if (!stopped()) return
        try {
            updates.activate(pack)
            notifyUser(if (pack == null) "已恢复内置资源" else "资源已更新，重新打开编辑器或开始观察即可使用")
        } catch (_: Exception) {
            notifyUser("未能切换资源，已保留当前版本")
        }
        ready()
    }
    fun <T> runTask(message: String, task: () -> T, onSuccess: (T) -> Unit) {
        busy(message)
        thread(name = "resource-update") {
            val result = runCatching(task)
            runOnUiThread {
                try {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    ready()
                    result.onSuccess(onSuccess).onFailure {
                        notifyUser(if (it is IOException) "读取资源失败，请检查网络和存储空间后重试"
                            else "资源校验失败，已保留当前版本")
                    }
                } finally {
                    (result.getOrNull() as? ResourceStore.Pending)?.close()
                }
            }
        }
    }
    fun showUpdate(index: ResourceIndex?) {
        val dialog = AlertDialog.Builder(this@resourceUpdateRow)
            .setNegativeButton(android.R.string.cancel, null)
        if (index == null) {
            dialog.setTitle("暂无新资源").setMessage("当前应用版本没有可用的新资源包。")
        } else {
            dialog.setTitle("发现资源更新 R${index.revision}")
                .setMessage("下载约 ${(index.size + 1023) / 1024} KB，更新礼装、从者名录、显示名、识别模板和战斗参数。已有预设轴会保留。")
                .setPositiveButton("下载并应用") { _, _ ->
                    if (stopped()) runTask("正在下载并校验…", { updates.download(index) }, ::applyPack)
                }
        }
        dialog.show()
    }
    button.setOnClickListener {
        if (stopped()) runTask("正在检查…", updates::checkForUpdate, ::showUpdate)
    }
    label.setOnClickListener {
        if (!button.isEnabled || updates.revision == 0 || !stopped()) return@setOnClickListener
        AlertDialog.Builder(this@resourceUpdateRow)
            .setTitle("恢复内置资源？")
            .setMessage("将移除下载的资源包，预设轴和个人截图模板会保留。")
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("恢复") { _, _ -> applyPack(null) }
            .show()
    }
    thread(name = "resource-version") {
        updates.revision
        runOnUiThread { if (!isDestroyed && !isFinishing) ready() }
    }
}
