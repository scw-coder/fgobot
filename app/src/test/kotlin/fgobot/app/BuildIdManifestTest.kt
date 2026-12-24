package fgobot.app

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class BuildIdManifestTest {

    @Test
    fun `构建标识 meta-data 引用生成的字符串资源`() {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val ns = "http://schemas.android.com/apk/res/android"
        val metas = doc.getElementsByTagName("meta-data")
        val buildId = (0 until metas.length).map { metas.item(it) as Element }
            .single { it.getAttributeNS(ns, "name") == "fgobot.build_id" }
        assertEquals("@string/fgobot_build_id", buildId.getAttributeNS(ns, "value"))

        val gradle = File("build.gradle.kts").readText()
        assertTrue("build.gradle.kts 要用 resValue 生成这个字符串资源", "resValue(\"string\", \"fgobot_build_id\", buildIdentifier)" in gradle)
    }
}
