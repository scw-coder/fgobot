package fgobot.app

import kotlinx.serialization.json.*
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

internal const val RELEASE_PAGE = "https://github.com/scw-coder/fgobot/releases/latest"
private const val RELEASE_API = "https://api.github.com/repos/scw-coder/fgobot/releases/latest"
private const val DOWNLOAD_ROOT = "https://github.com/scw-coder/fgobot/releases/download/"
private const val MAX_APK_SIZE = 256L * 1024 * 1024

internal data class ApkRelease(
    val version: String,
    val notes: String,
    val size: Long,
    val digest: String,
) {
    val url get() = "${DOWNLOAD_ROOT}v$version/fgobot.apk"
}

private fun versionParts(version: String): List<Int> {
    require(version.matches(Regex("""[0-9]+\.[0-9]+\.[0-9]+""")))
    return version.split('.').map { it.toInt() }
}

internal fun parseApkRelease(text: String, current: String): ApkRelease? {
    val release = Json.parseToJsonElement(text).jsonObject
    require(!release.getValue("draft").jsonPrimitive.boolean && !release.getValue("prerelease").jsonPrimitive.boolean)
    val tag = release.getValue("tag_name").jsonPrimitive.content
    require(tag.startsWith("v"))
    val version = tag.drop(1)
    val comparison = versionParts(version).zip(versionParts(current))
        .firstOrNull { (next, installed) -> next != installed } ?: return null
    if (comparison.first < comparison.second) return null

    val asset = release.getValue("assets").jsonArray.map { it.jsonObject }
        .single { it["name"]?.jsonPrimitive?.content == "fgobot.apk" }
    require(asset["state"]?.jsonPrimitive?.content == "uploaded")
    val hash = asset.getValue("digest").jsonPrimitive.content
    require(hash.matches(Regex("sha256:[a-f0-9]{64}")))
    val size = asset.getValue("size").jsonPrimitive.long
    require(size in 1..MAX_APK_SIZE)
    val notes = release["body"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        .removePrefix("## $tag").trim().take(1800)
    val result = ApkRelease(version, notes, size, hash.substringAfter(':'))
    require(asset.getValue("browser_download_url").jsonPrimitive.content == result.url)
    return result
}

internal fun checkApkUrl(url: URL) {
    require(url.protocol == "https" && url.userInfo == null && url.port in setOf(-1, 443))
    require(url.host in setOf("api.github.com", "github.com", "release-assets.githubusercontent.com",
        "objects.githubusercontent.com", "github-releases.githubusercontent.com"))
}

private fun <T> request(url: String, offset: Long = 0, total: Long = 0, read: (InputStream) -> T): T {
    var target = URL(url)
    repeat(5) {
        checkRunning()
        checkApkUrl(target)
        val connection = target.openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 10000
            connection.readTimeout = 30000
            connection.setRequestProperty("User-Agent", "fgobot-updater")
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
            when (val code = connection.responseCode) {
                200, 206 -> {
                    checkRange(code, connection.getHeaderField("Content-Range"), offset, total)
                    return connection.inputStream.use(read)
                }
                301, 302, 303, 307, 308 -> target = URL(target, connection.getHeaderField("Location")
                    ?: throw IOException("Missing redirect"))
                else -> throw IOException("HTTP $code")
            }
        } finally {
            connection.disconnect()
        }
    }
    throw IOException("Too many redirects")
}

internal fun checkRange(status: Int, range: String?, offset: Long, total: Long) {
    if (offset == 0L) require(status == 200)
    else require(status == 206 && range == "bytes $offset-${total - 1}/$total")
}

internal fun latestApk(current: String) = request(RELEASE_API) {
    parseApkRelease(it.readLimited(512 * 1024).decodeToString(throwOnInvalidSequence = true), current)
}

private fun checkRunning() {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
}

internal fun ApkRelease.download(output: OutputStream, progress: (Long) -> Unit) =
    copyVerified(output, progress) { offset, consume -> request(url, offset, size, consume) }

internal fun ApkRelease.copyVerified(
    output: OutputStream,
    progress: (Long) -> Unit,
    fetch: (Long, (InputStream) -> Unit) -> Unit,
) {
    val sha = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var count = 0L
    var percent = -1L
    var retries = 0
    while (count < size) {
        checkRunning()
        try {
            fetch(count) { input ->
                while (true) {
                    checkRunning()
                    val n = input.read(buffer)
                    if (n == -1) break
                    require(count + n <= size)
                    output.write(buffer, 0, n)
                    sha.update(buffer, 0, n)
                    count += n
                    if (count * 100 / size != percent) {
                        percent = count * 100 / size
                        progress(count)
                    }
                }
            }
            if (count < size) throw java.io.EOFException()
        } catch (e: IOException) {
            checkRunning()
            if (e !is java.net.SocketTimeoutException && e !is java.net.SocketException &&
                e !is java.io.EOFException) throw e
            if (++retries > 2 || count == size) throw e
            progress(count)
        }
    }
    require(count == size && sha.digest().joinToString("") { "%02x".format(it) } == digest)
}

internal data class ApkIdentity(
    val packageName: String,
    val versionName: String?,
    val code: Long,
    val signers: Set<String>,
)

internal fun canReplaceApk(installed: ApkIdentity, archive: ApkIdentity, expectedVersion: String) =
    installed.packageName == archive.packageName && archive.versionName == expectedVersion &&
        archive.code > installed.code && installed.signers.isNotEmpty() && installed.signers == archive.signers
