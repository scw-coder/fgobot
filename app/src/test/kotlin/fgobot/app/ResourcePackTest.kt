package fgobot.app

import fgobot.script.AxisAction
import fgobot.script.CardResolver
import fgobot.script.Cursor
import fgobot.script.Decision
import fgobot.script.Engine
import fgobot.script.MIN_STABLE_FRAMES
import fgobot.script.QueueStep
import fgobot.script.expectationOf
import fgobot.vision.BattleConfig
import fgobot.vision.CardSnapshot
import fgobot.vision.CardTypeReader
import fgobot.vision.Rois
import fgobot.vision.Scene
import fgobot.vision.TemplateIO
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ResourcePackTest {
    @get:Rule val temp = TemporaryFolder()
    private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
    private val publicKey = Base64.getEncoder().encodeToString(pair.public.encoded)
    private val tpl = "fgobot/templates/digit_1.tpl"
    private val resources = File("../core-vision/src/main/resources")
    private val assets = File("src/main/assets")
    private val config = File(resources, BattleConfig.PATH).readText()
    private val files = mapOf(
        BattleConfig.PATH to config.toByteArray(),
        tpl to File(resources, tpl).readBytes(),
        "servants.tsv" to "1\t玛修\tA\tB\tC\t盾娘\t初始\tSHIELDER\t3\n".toByteArray(),
        "display-names.tsv" to "玛修同学\t玛修\n".toByteArray(),
        "support-essences.tsv" to File(assets, "support-essences.tsv").bufferedReader().use { it.readLine().toByteArray() },
    )
    private fun store() = ResourceStore(temp.root, 5, publicKey, setOf(tpl)) { File(resources, it).inputStream() }

    private fun zip(entries: Map<String, ByteArray> = files): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            for ((name, data) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(data)
                out.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun signed(data: ByteArray, revision: Int = 2, code: Int = 5): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        val line = "fgobot-v1 $code $revision ${data.size} $digest"
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(pair.private)
        signer.update(line.toByteArray())
        return line + "\r\n" + Base64.getEncoder().encodeToString(signer.sign()) + "\r\n"
    }

    @Test fun `完整快照可离线恢复 放弃下载和旧版本不覆盖已生效版本`() {
        val store = store()
        val data = zip()
        val index = store.verifyIndex(signed(data))
        assertNull(store.restore())
        store.stage(index, data).use {
            assertNull(store.restore())
            it.commit(0)
        }
        store.stage(store.verifyIndex(signed(data, 3)), data).close()
        store.stage(store.verifyIndex(signed(data, 1)), data).use {
            assertThrows(IllegalArgumentException::class.java) { it.commit(2) }
        }
        val snapshot = store().restore()!!
        assertEquals(2, snapshot.revision)
        for ((name, bytes) in files) assertArrayEquals(bytes, snapshot.open(name)!!.readBytes())
        assertNull(snapshot.open("axes/reference.json"))
        store.reset()
        assertNull(store.restore())
    }

    @Test fun `签名版本长度和内容必须匹配 损坏的缓存回退内置`() {
        val store = store()
        val data = zip()
        val text = signed(data)
        assertThrows(Exception::class.java) { store.verifyIndex(text.replace(" 5 2 ", " 5 3 ")) }
        assertThrows(Exception::class.java) { store.verifyIndex(signed(data, code = 6)) }
        val index = store.verifyIndex(text)
        store.stage(index, data).use { it.commit(0) }
        assertThrows(Exception::class.java) { store.stage(index, data.copyOf(data.size / 2)) }
        assertThrows(Exception::class.java) { store.stage(index, data.clone().apply { set(0, 0) }) }
        assertEquals(2, store.restore()!!.revision)
        File(temp.root, "active.pack").writeBytes(byteArrayOf(0))
        assertNull(store.restore())
        assertThrows(Exception::class.java) { data.inputStream().readLimited(3) }
    }

    @Test fun `即使正确签名也拒绝额外路径 缺表 格式错误和模板尺寸变化`() {
        val store = store()
        val cases = listOf(
            files - tpl,
            files - BattleConfig.PATH,
            files + (BattleConfig.PATH to ByteArray(BattleConfig.MAX_BYTES + 1)),
            files + (BattleConfig.PATH to config.replace(""""schema": 1""", """"schema": 2""").toByteArray()),
            files + (BattleConfig.PATH to config.replace("pressMs", "unknownKey").toByteArray()),
            files + (BattleConfig.PATH to config.replace(""""cardDx": 0.0""", """"cardDx": 0.5""").toByteArray()),
            files + (BattleConfig.PATH to config.replace(""""cardPlanWindowMs": 650""", """"cardPlanWindowMs": 100""").toByteArray()),
            files + (BattleConfig.PATH to config.replace(""""stableFrames": 3""", """"stableFrames": 0""").toByteArray()),
            files + ("../file" to byteArrayOf()),
            files + ("classes.dex" to byteArrayOf()),
            files + ("display-names.tsv" to "不明\t不存在".toByteArray()),
            files + ("support-essences.tsv" to "1\tA\tB\tbad".toByteArray()),
            files + (tpl to files.getValue(tpl).clone().apply { set(4, 1) }),
        )
        for (bad in cases) {
            val data = zip(bad)
            assertThrows(Exception::class.java) { store.stage(store.verifyIndex(signed(data)), data) }
        }
        assertNull(store.restore())
    }

    @Test fun signedSettingsAreReloadedAndResetWithTemplates() {
        val original = BattleConfig.current
        val x = Rois.commandCardCx(1)
        val changed = config.replace("\"cardDx\": 0.0", "\"cardDx\": 0.01")
            .replace("\"stableFrames\": 3", "\"stableFrames\": 4")
            .replace("\"cardConfidence\": 0.70", "\"cardConfidence\": 0.8")
            .replace("\"busterHue\": 16", "\"busterHue\": 12")
            .replace("\"cardIntervalMs\": 300", "\"cardIntervalMs\": 450")
            .replace("\"cardPlanWindowMs\": 650", "\"cardPlanWindowMs\": 0")
            .replace("\"actionTimeoutMs\": 8000", "\"actionTimeoutMs\": 9000")
        val store = store()
        val data = zip(files + (BattleConfig.PATH to changed.toByteArray()))
        store.stage(store.verifyIndex(signed(data)), data).use { it.commit(0) }
        val snapshot = store.restore()!!
        val bundled = { path: String -> File(resources, path).inputStream() }
        try {
            CardTypeReader.classifyHue(16f)
            TemplateIO.setResourceOpener { snapshot.open(it) ?: bundled(it) }
            assertEquals(4, MIN_STABLE_FRAMES)
            assertEquals(0.8f, CardResolver.MIN_CONFIDENCE, 0.001f)
            assertEquals(x + 0.01f, Rois.commandCardCx(1), 0.0001f)
            assertEquals(1f, CardTypeReader.classifyHue(12f).second, 0f)
            assertEquals(9000L, expectationOf(QueueStep.TapAttack()).timeoutMs)
            val ready = Cursor(listOf(
                QueueStep.TapCard(AxisAction.PickNoble(3), 1),
                QueueStep.TapCard(AxisAction.Pick(slot = 1), 2),
                QueueStep.TapCard(AxisAction.Pick(slot = 2), 3),
            ), snapshot = CardSnapshot(emptyList(), emptyList()))
            val first = (Engine.decide(Scene.CARD_SELECT, 3, ready, 999, 100) as Decision.Tap).next
            assertTrue(Engine.decide(Scene.CARD_SELECT, 0, first, 449, 100) is Decision.Wait)
            assertTrue(Engine.decide(Scene.CARD_SELECT, 0, first, 450, 100) is Decision.Tap)
            assertTrue(Engine.decide(Scene.ANIMATING, 0, first, 450, 100) is Decision.Wait)
        } finally {
            TemplateIO.setResourceOpener { path -> checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) }
        }
        assertEquals(original, BattleConfig.current)
        assertEquals(x, Rois.commandCardCx(1), 0f)
        assertEquals(1f, CardTypeReader.classifyHue(16f).second, 0f)
    }

    @Test fun `验证发布工具产物`() {
        val path = System.getenv("FGOBOT_RESOURCE_PACK") ?: return
        val pack = File(path)
        val names = File(resources, "fgobot/templates").walkTopDown().filter { it.extension == "tpl" }
            .map { it.relativeTo(resources).invariantSeparatorsPath }.toSet()
        val store = ResourceStore(temp.root, BuildConfig.VERSION_CODE, File(assets, "resource-update.pub").readText(),
            names) { File(resources, it).inputStream() }
        val index = store.verifyIndex(File(pack, "latest.txt").readText())
        store.stage(index, File(pack, "resources.zip").readBytes()).use { it.commit(0) }
        val restored = store.restore()!!
        assertEquals(index.revision, restored.revision)
        assertNotNull(restored.open(BattleConfig.PATH))
        for (name in names) assertArrayEquals(File(resources, name).readBytes(), restored.open(name)!!.readBytes())
        for (name in listOf("servants.tsv", "support-essences.tsv")) {
            assertEquals(File(assets, name).readLines(), restored.open(name)!!.bufferedReader().readLines())
        }
    }
}
