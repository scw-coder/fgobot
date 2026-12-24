package fgobot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupFilesTest {

    @Test
    fun `单条导出的文件名带轴名与时间戳`() {
        val name = BackupFiles.singleName("双狐所长三宝", "0830-2210")
        assertEquals("fgobot-axis-双狐所长三宝-0830-2210.json", name)
    }

    /**
     * 路径分隔符是最要紧的一个：轴名里一个 `/` 就会让文件被当成子目录去建。
     */
    @Test
    fun `轴名里的文件名非法字符被换掉`() {
        val name = BackupFiles.singleName("""a/b\c:d*e?f"g<h>i|j""", "0830-2210")
        assertEquals("fgobot-axis-a_b_c_d_e_f_g_h_i_j-0830-2210.json", name)
    }

    @Test
    fun `轴名里的换行与制表符被换掉`() {
        assertEquals("fgobot-axis-a_b-0830-2210.json", BackupFiles.singleName("a\n\tb", "0830-2210"))
    }

    /** 名字整个都是非法字符时，不能产出 `fgobot-axis--0830-2210.json` 这种没头没尾的东西。 */
    @Test
    fun `名字清洗后为空时回落到一个占位名`() {
        assertEquals("fgobot-axis-轴-0830-2210.json", BackupFiles.singleName("///", "0830-2210"))
        assertEquals("fgobot-axis-轴-0830-2210.json", BackupFiles.singleName("   ", "0830-2210"))
    }

    /** 文件系统对文件名长度有上限，轴名却没有——截断这一刀必须由我们来切。 */
    @Test
    fun `过长的轴名被截断`() {
        val long = "标".repeat(200)
        val name = BackupFiles.singleName(long, "0830-2210")
        assertTrue("文件名不该无限长：${name.length}", name.length <= 80)
        assertTrue("截断后仍应能看出是哪条轴：$name", name.contains("标标标标标"))
        assertTrue(name.endsWith("-0830-2210.json"))
    }

    @Test
    fun `认得出哪些文件是本 App 生成的`() {
        assertTrue(BackupFiles.isOurs(BackupFiles.BACKUP_NAME))
        assertTrue(BackupFiles.isOurs("fgobot-axis-甲-0830-2210.json"))
        // MediaStore 遇到重名会自动改成「… (1).json」，那仍是我们生成的文件
        assertTrue(BackupFiles.isOurs("fgobot-axes-backup (1).json"))

        assertFalse(BackupFiles.isOurs("我的照片.json"))
        assertFalse(BackupFiles.isOurs("fgobot-日志.txt"))
        assertFalse(BackupFiles.isOurs("axis-1.json"))
    }

    @Test
    fun `不到 1 KB 的文件按字节显示`() {
        assertEquals("297 B", BackupFiles.humanSize(297))
        assertEquals("515 B", BackupFiles.humanSize(515))
        assertEquals("0 B", BackupFiles.humanSize(0))
        assertEquals("1023 B", BackupFiles.humanSize(1023))
    }

    @Test
    fun `1 KB 起按 KB 显示`() {
        assertEquals("1 KB", BackupFiles.humanSize(1024))
        assertEquals("2 KB", BackupFiles.humanSize(2048))
        assertEquals("12 KB", BackupFiles.humanSize(12800))
    }
}
