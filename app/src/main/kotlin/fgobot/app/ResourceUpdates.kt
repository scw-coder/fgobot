package fgobot.app

import android.content.Context
import fgobot.vision.TemplateIO
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.FutureTask
import kotlin.concurrent.thread

internal val Context.resourceUpdates get() = (applicationContext as FgobotApplication).updates
internal fun Context.openGameResource(name: String): InputStream = resourceUpdates.open(name)

internal class ResourceUpdates(private val app: FgobotApplication) {
    private val code = BuildConfig.VERSION_CODE
    private val base = "https://raw.githubusercontent.com/scw-coder/fgobot/resource-updates/v1/$code/"
    private val dir = File(app.noBackupFilesDir, "resource-updates")
    private val store by lazy {
        val templates = setOf("fgobot/templates", "fgobot/templates/class").flatMap { folder ->
            app.assets.list(folder).orEmpty().filter { it.endsWith(".tpl") }.map { "$folder/$it" }
        }.toSet()
        check(templates.isNotEmpty())
        ResourceStore(dir, code, app.assets.open("resource-update.pub").bufferedReader().use { it.readText() },
            templates, app.assets::open)
    }

    // Start verification off the UI thread. The first reader waits for a complete snapshot.
    @Volatile private var active = FutureTask<ResourceSnapshot?> {
        if (File(dir, "active.pack").isFile) runCatching { store.restore() }.getOrNull() else null
    }.also { thread(name = "resource-restore") { it.run() } }

    val revision get() = active.get()?.revision ?: 0
    fun open(name: String) = active.get()?.open(name) ?: app.assets.open(name)

    private fun fetch(file: String, limit: Int): ByteArray? {
        val connection = URL(base + file).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10000
            connection.readTimeout = 20000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            return when (val status = connection.responseCode) {
                404 -> null
                200 -> connection.inputStream.use { it.readLimited(limit) }
                else -> throw IOException("HTTP $status")
            }
        } finally {
            connection.disconnect()
        }
    }

    fun checkForUpdate(): ResourceIndex? {
        val data = fetch("latest.txt", 1024) ?: return null
        return store.verifyIndex(data.decodeToString(throwOnInvalidSequence = true))
            .takeIf { it.revision > revision }
    }

    fun download(index: ResourceIndex): ResourceStore.Pending {
        val bytes = fetch("resources.zip?sha256=${index.digest}", index.size) ?: throw IOException("Missing resources.zip")
        return store.stage(index, bytes)
    }

    /** Called on the main thread, serial with OverlayService.onCreate. */
    fun activate(pending: ResourceStore.Pending?) {
        check(OverlayService.instance == null)
        if (pending == null) store.reset() else pending.commit(revision)
        active = FutureTask { pending?.snapshot }.apply { run() }
        TemplateIO.setResourceOpener(::open)
    }
}
