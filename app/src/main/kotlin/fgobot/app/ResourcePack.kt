package fgobot.app

import fgobot.vision.BattleConfig
import fgobot.vision.SupportEssenceReader
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.zip.ZipInputStream

internal const val MAX_PACK_BYTES = 8 * 1024 * 1024
private const val MAX_CONTENT_BYTES = 16 * 1024 * 1024

internal data class ResourceIndex(val revision: Int, val size: Int, val digest: String, val signedText: String)
internal class ResourceSnapshot(val revision: Int, private val files: Map<String, ByteArray>) {
    fun open(name: String): InputStream? = files[name]?.inputStream()
}

internal fun InputStream.readLimited(limit: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(16384)
    while (true) {
        val n = read(buffer)
        if (n < 0) return output.toByteArray()
        require(output.size() + n <= limit) { "资源超出大小限制" }
        output.write(buffer, 0, n)
    }
}

/** Only signed, complete snapshots for this APK version can replace the built-in data. */
internal class ResourceStore(
    private val dir: File,
    private val appCode: Int,
    publicKey: String,
    private val templates: Set<String>,
    private val bundled: (String) -> InputStream,
) {
    private val key = KeyFactory.getInstance("EC").generatePublic(
        X509EncodedKeySpec(Base64.getDecoder().decode(publicKey.trim()))
    )
    private val active = File(dir, "active.pack")
    private val tables = setOf("servants.tsv", "display-names.tsv", "support-essences.tsv")

    fun verifyIndex(text: String): ResourceIndex {
        require(text.length <= 1024)
        val lines = text.trimEnd('\r', '\n').lines()
        require(lines.size == 2)
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(key)
        verifier.update(lines[0].toByteArray())
        require(verifier.verify(Base64.getDecoder().decode(lines[1]))) { "资源签名不匹配" }
        val fields = lines[0].split(' ')
        require(fields.size == 5 && fields[0] == "fgobot-v1" && fields[1].toInt() == appCode)
        val rev = fields[2].toInt()
        val size = fields[3].toInt()
        require(rev > 0 && size in 1..MAX_PACK_BYTES && fields[4].matches(Regex("[0-9a-f]{64}")))
        return ResourceIndex(rev, size, fields[4], text)
    }

    private fun verifyBundle(index: ResourceIndex, bytes: ByteArray): ResourceSnapshot {
        require(bytes.size == index.size)
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
        require(hash.joinToString("") { "%02x".format(it) } == index.digest) { "资源内容校验失败" }

        // Entries stay in memory. No path from the ZIP is ever written to disk.
        val allowed = tables + templates + BattleConfig.PATH
        val files = mutableMapOf<String, ByteArray>()
        var remaining = MAX_CONTENT_BYTES
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(entry.name in allowed && entry.name !in files)
                val limit = if (entry.name == BattleConfig.PATH) minOf(remaining, BattleConfig.MAX_BYTES) else remaining
                val content = zip.readLimited(limit)
                remaining -= content.size
                files[entry.name] = content
            }
        }
        require(files.keys == allowed)
        BattleConfig.parse(files.getValue(BattleConfig.PATH))
        for (name in templates) {
            val data = files.getValue(name)
            // Same FGBT magic and geometry as the template compiled for this recognizer.
            val header = ByteArray(12)
            bundled(name).use { DataInputStream(it).readFully(header) }
            require(data.size >= 12 && data.copyOfRange(0, 12).contentEquals(header))
            val dimensions = ByteBuffer.wrap(header)
            require(data.size == 12 + 4 * dimensions.getInt(4) * dimensions.getInt(8))
        }
        fun text(name: String) = files.getValue(name).decodeToString(throwOnInvalidSequence = true)
        val servants = parseServantIndex(text("servants.tsv"))
        require(servants.isNotEmpty() && servants.distinctBy { it.id }.size == servants.size)
        require(servants.all { it.id > 0 && it.cn.isNotBlank() && it.rarity in 0..5 })
        val names = servants.mapTo(mutableSetOf()) { it.cn }
        val mappings = text("display-names.tsv").lineSequence()
            .filter { it.isNotBlank() && !it.startsWith("#") && it != "显示名\t正式名" }.toList()
        require(mappings.isNotEmpty() && mappings.all { row ->
            val cols = row.split('\t')
            cols.size == 2 && cols[0].isNotBlank() && cols[1] in names
        })
        val essences = parseEssenceCatalog(text("support-essences.tsv").lineSequence().onEach {
            require(it.isBlank() || it.count { c -> c == '\t' } == 3)
        })
        require(essences.isNotEmpty() && essences.distinctBy { it.id }.size == essences.size)
        require(essences.all { it.id > 0 && it.name.isNotBlank() && SupportEssenceReader.isValid(it.template) })
        return ResourceSnapshot(index.revision, files)
    }

    /** An invalid cache never prevents offline startup. */
    fun restore(): ResourceSnapshot? {
        if (!active.isFile) return null
        return runCatching {
            DataInputStream(active.inputStream().buffered()).use {
                val index = verifyIndex(it.readUTF())
                verifyBundle(index, it.readLimited(index.size))
            }
        }.getOrNull()
    }

    /** Stage off the main thread. Only the final rename needs to run while observation is stopped. */
    fun stage(index: ResourceIndex, bytes: ByteArray): Pending {
        val verified = verifyIndex(index.signedText)
        val snapshot = verifyBundle(verified, bytes)
        dir.mkdirs()
        val file = File.createTempFile("pending-", ".pack", dir)
        try {
            file.outputStream().use { stream ->
                val out = DataOutputStream(stream)
                out.writeUTF(verified.signedText)
                out.write(bytes)
                stream.fd.sync()
            }
            return Pending(file, snapshot)
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    inner class Pending(private val file: File, val snapshot: ResourceSnapshot) : java.io.Closeable {
        fun commit(currentRevision: Int) {
            require(snapshot.revision > currentRevision)
            Files.move(file.toPath(), active.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
        override fun close() { file.delete() }
    }

    fun reset() { Files.deleteIfExists(active.toPath()) }
}
