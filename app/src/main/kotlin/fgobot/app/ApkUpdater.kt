package fgobot.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.widget.ProgressBar
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.concurrent.thread

class UpdateFileProvider : FileProvider()

private fun PackageInfo.identity() = ApkIdentity(
    packageName, versionName, longVersionCode,
    signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet().orEmpty(),
)

private fun mb(bytes: Long) = String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)

/** The installer only receives a read grant for the verified file. */
internal class ApkUpdater(private val activity: Activity) {
    private var job: Thread? = null
    private var dialog: AlertDialog? = null
    private var awaitingPermission: File? = null
    private var ready: File? = null
    private var resumed = false

    // Some devices recreate the activity while the user is in system settings.
    fun saveState(out: Bundle) {
        awaitingPermission?.let { out.putString(PENDING_NAME, it.name) }
    }

    fun restoreState(state: Bundle?) {
        val name = state?.getString(PENDING_NAME) ?: return
        if (name.matches(Regex("fgobot-[a-f0-9]{64}[.]apk"))) {
            awaitingPermission = File(activity.cacheDir, "verified-updates/$name")
        }
    }

    fun onResume() {
        resumed = true
        ready?.let {
            ready = null
            install(it)
        }
    }

    fun onPause() { resumed = false }

    fun close() {
        cancel()
        dialog?.dismiss()
    }

    private fun cancel() {
        job?.interrupt()
        job = null
    }

    private fun stopped(): Boolean {
        if (OverlayService.instance == null) return true
        Toast.makeText(activity, "请先停止观察，再更新应用", Toast.LENGTH_LONG).show()
        return false
    }

    private fun message(title: String, content: String, retry: Boolean = false) {
        dialog = AlertDialog.Builder(activity).setTitle(title).setMessage(content)
            .setNegativeButton("关闭", null)
            .setNeutralButton("打开发布页") { _, _ ->
                try {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, RELEASE_PAGE.toUri()))
                } catch (_: Exception) {
                    Toast.makeText(activity, R.string.update_no_browser, Toast.LENGTH_LONG).show()
                }
            }.apply {
                if (retry) setPositiveButton("重试") { _, _ -> check() }
            }.show()
    }

    fun check() {
        if (job != null || !stopped()) return
        run("检查应用更新", null, { latestApk(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE) }) { release ->
            if (release == null) {
                message("暂无新版本", "当前版本 v${BuildConfig.VERSION_NAME}")
            } else {
                val summary = "当前 v${BuildConfig.VERSION_NAME}  →  v${release.version}     ${mb(release.size)}"
                dialog = AlertDialog.Builder(activity)
                    .setTitle("发现新版本 v${release.version}")
                    .setMessage(listOf(summary, release.notes, "下载并校验后，将由系统确认安装。")
                        .filter { it.isNotBlank() }.joinToString("\n\n"))
                    .setNegativeButton("取消", null)
                    .setPositiveButton("下载更新") { _, _ -> download(release) }.show()
            }
        }
    }

    private fun download(release: ApkRelease) {
        if (!stopped()) return
        run("下载 v${release.version}", release.size, { progress ->
            val dir = File(activity.cacheDir, "verified-updates")
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException()
            val target = File(dir, "fgobot-${release.digest}.apk")
            val temp = File.createTempFile("download-", ".apk", activity.cacheDir)
            try {
                temp.outputStream().use { release.download(it, progress) }
                val pm = activity.packageManager
                val flags = PackageManager.GET_SIGNING_CERTIFICATES
                val archive = requireNotNull(pm.getPackageArchiveInfo(temp.path, flags))
                val installed = pm.getPackageInfo(activity.packageName, flags)
                require(canReplaceApk(installed.identity(), archive.identity(), release))
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                if (!temp.renameTo(target)) throw IOException()
                dir.listFiles()?.filter { it != target && it.extension == "apk" }?.forEach { it.delete() }
                target
            } finally {
                temp.delete()
            }
        }) { file ->
            if (resumed) install(file) else ready = file
        }
    }

    private fun install(file: File) {
        if (!stopped()) return
        if (!file.isFile) {
            message("安装包已失效", "请重新下载更新。", true)
            return
        }
        if (!activity.packageManager.canRequestPackageInstalls()) {
            dialog = AlertDialog.Builder(activity).setTitle("允许安装应用更新")
                .setMessage("安装包已校验。请在系统设置中允许此应用安装未知应用，返回后继续安装。")
                .setNegativeButton("取消", null)
                .setPositiveButton("去设置") { _, _ ->
                    try {
                        awaitingPermission = file
                        activity.startActivityForResult(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            "package:${activity.packageName}".toUri()), PERMISSION_REQUEST)
                    } catch (_: Exception) {
                        awaitingPermission = null
                        message("无法打开设置", "请从发布页手动下载安装。")
                    }
                }.show()
            return
        }
        try {
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.updates", file)
            activity.startActivity(Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) {
            message("无法打开系统安装器", "请从发布页手动下载安装。")
        }
    }

    fun onPermissionResult() {
        val file = awaitingPermission ?: return
        awaitingPermission = null
        if (activity.packageManager.canRequestPackageInstalls()) {
            if (resumed) install(file) else ready = file
        } else {
            message("未获得安装权限", "已取消安装，当前版本未改变。")
        }
    }

    private fun <T> run(
        title: String,
        size: Long?,
        work: ((Long) -> Unit) -> T,
        done: (T) -> Unit,
    ) {
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = size == null
            max = 100
        }
        val label = activity.caption(if (size == null) "正在检查…" else "0%    0 MB / ${mb(size)}")
        val view = activity.stack().apply {
            val pad = context.px(24)
            setPadding(pad, pad, pad, 0)
            append(bar)
            append(label, 8)
        }
        val busy = AlertDialog.Builder(activity).setTitle(title).setView(view)
            .setNegativeButton("取消") { _, _ -> cancel() }
            .setOnCancelListener { cancel() }.show()
        busy.setCanceledOnTouchOutside(false)
        dialog = busy
        job = thread(start = false, name = "apk-update") {
            val worker = Thread.currentThread()
            var lastBytes = 0L
            val result = runCatching {
                work { bytes ->
                    if (size != null) activity.runOnUiThread {
                        if (job !== worker) return@runOnUiThread
                        val percent = (100 * bytes / size).toInt()
                        bar.progress = percent
                        label.text = when {
                            bytes == size -> "100%    正在校验安装包…"
                            bytes == lastBytes -> "$percent%    网络中断，正在重试…"
                            else -> "$percent%    ${mb(bytes)} / ${mb(size)}"
                        }
                        lastBytes = bytes
                    }
                }
            }
            activity.runOnUiThread {
                if (job !== worker || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                job = null
                busy.dismiss()
                result.onSuccess(done).onFailure {
                    val reason = when {
                        it is UpdateHttpException && it.status == 404 && size == null ->
                            "未找到更新清单，请打开发布页查看最新版本。"
                        it is UpdateHttpException -> "无法获取更新文件（HTTP ${it.status}），请稍后重试或打开发布页。"
                        size == null && it is IOException -> "无法连接到发布页，请检查网络后重试。"
                        it is IOException -> "请检查网络连接和可用存储空间。"
                        size == null -> "无法读取最新版本信息。"
                        else -> "安装包的内容、版本或签名不匹配，已停止安装。"
                    }
                    message("更新未完成", reason, true)
                }
            }
        }.also { it.start() }
    }

    companion object {
        const val PERMISSION_REQUEST = 1003
        private const val PENDING_NAME = "apk.awaitingPermission"
    }
}
