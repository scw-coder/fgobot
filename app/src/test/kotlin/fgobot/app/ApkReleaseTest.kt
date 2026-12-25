package fgobot.app

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.net.URL
import java.security.MessageDigest

class ApkReleaseTest {
    private val bytes = ByteArray(300000) { it.toByte() }
    private val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
    private val json = """
        {
          "tag_name":"v0.2.10", "draft":false, "prerelease":false,
          "body":"## v0.2.10\n\n- 更新说明",
          "assets":[{"name":"other.zip"}, {
            "name":"fgobot.apk", "size":${bytes.size}, "state":"uploaded",
            "digest":"sha256:$digest",
            "browser_download_url":"https://github.com/scw-coder/fgobot/releases/download/v0.2.10/fgobot.apk"
          }]
        }
    """.trimIndent()

    @Test fun `按数字比较版本 仅推荐更高的正式版`() {
        val release = parseApkRelease(json, "0.2.9")!!
        assertEquals("0.2.10", release.version)
        assertEquals("- 更新说明", release.notes)
        assertEquals(bytes.size.toLong(), release.size)
        assertNull(parseApkRelease(json, "0.2.10"))
        assertNull(parseApkRelease(json, "0.3.0"))
        assertNull(parseApkRelease(json, "1.0.0"))
    }

    @Test fun `拒绝错误附件 未上传完成的版本和不可信跳转`() {
        for (invalid in listOf(
            json.replace("false", "true"), json.replace("uploaded", "starter"),
            json.replace(digest, "unauthenticated"), json.replace("fgobot.apk", "other.apk"),
            json.replace("scw-coder", "another"), json.replace("300000", "300000000"),
        )) assertThrows(Exception::class.java) { parseApkRelease(invalid, "0.1.0") }
        checkApkUrl(URL("https://release-assets.githubusercontent.com/path?signature=example"))
        for (url in listOf("http://github.com", "https://github.com.example.org", "https://github.com:444",
            "https://github.com@other.example.org")) {
            assertThrows(IllegalArgumentException::class.java) { checkApkUrl(URL(url)) }
        }
    }

    @Test fun `分块写入进度递增 拒绝文件截断 超长 和相同大小的篡改`() {
        val release = parseApkRelease(json, "0.1.0")!!
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<Long>()
        release.copyVerified(output, progress::add) { _, read -> read(bytes.inputStream()) }
        assertArrayEquals(bytes, output.toByteArray())
        assertTrue(progress.size > 1 && progress.zipWithNext().all { (a, b) -> a < b })
        assertEquals(release.size, progress.last())
        for (bad in listOf(bytes.copyOf(2000), bytes + 0.toByte(), bytes.clone().apply { set(0, 1) })) {
            assertThrows(Exception::class.java) {
                release.copyVerified(ByteArrayOutputStream(), {}) { offset, read ->
                    read(bad.inputStream(offset.toInt(), bad.size - offset.toInt()))
                }
            }
        }
    }

    @Test fun `用户取消后停止写入`() {
        val release = parseApkRelease(json, "0.1.0")!!
        val output = ByteArrayOutputStream()
        try {
            assertThrows(InterruptedIOException::class.java) {
                release.copyVerified(output, { Thread.currentThread().interrupt() }) { _, read -> read(bytes.inputStream()) }
            }
            assertTrue(output.size() in 1 until bytes.size)
        } finally {
            Thread.interrupted()
        }
    }

    @Test fun `中途断开从正确位置续传 并校验完整摘要`() {
        val release = parseApkRelease(json, "0.1.0")!!
        val output = ByteArrayOutputStream()
        val offsets = mutableListOf<Long>()
        release.copyVerified(output, {}) { offset, read ->
            offsets.add(offset)
            if (offset == 0L) {
                read(bytes.inputStream(0, 70000))
                throw java.net.SocketTimeoutException()
            }
            checkRange(206, "bytes 70000-299999/300000", offset, release.size)
            read(bytes.inputStream(70000, 230000))
        }
        assertEquals(listOf(0L, 70000L), offsets)
        assertArrayEquals(bytes, output.toByteArray())
        assertThrows(IllegalArgumentException::class.java) { checkRange(200, null, 70000, release.size) }
        assertThrows(IllegalArgumentException::class.java) {
            checkRange(206, "bytes 0-299999/300000", 70000, release.size)
        }
        var attempts = 0
        assertThrows(java.net.SocketTimeoutException::class.java) {
            release.copyVerified(ByteArrayOutputStream(), {}) { _, _ ->
                attempts++
                throw java.net.SocketTimeoutException()
            }
        }
        assertEquals(3, attempts)
    }

    @Test fun `安装前要求同包同签名 版本名与清单一致且版本代码更高`() {
        val installed = ApkIdentity("fgobot.app", "0.2.1", 3, setOf("key"))
        val next = installed.copy(versionName = "0.2.2", code = 4)
        assertTrue(canReplaceApk(installed, next, "0.2.2"))
        for (bad in listOf(next.copy(code = 3), next.copy(code = 2), next.copy(signers = emptySet()),
            next.copy(signers = setOf("debug")), next.copy(packageName = "other"), next.copy(versionName = "0.2.3"))) {
            assertFalse(canReplaceApk(installed, bad, "0.2.2"))
        }
    }
}
