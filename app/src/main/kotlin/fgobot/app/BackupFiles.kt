package fgobot.app

object BackupFiles {

    const val DIR = "Download/fgobot"

    /** 整库备份的固定文件名。固定是为了「每次导出覆写同一个文件」，手机里不堆文件。 */
    const val BACKUP_NAME = "fgobot-axes-backup.json"

    private const val PREFIX = "fgobot-"
    private const val SUFFIX = ".json"

    /** 轴名在文件名里最多占这么长。文件系统对文件名有长度上限，轴名却没有。 */
    private const val MAX_NAME = 40

    /** 清洗后什么都不剩时的占位名——`fgobot-axis--0830-2210.json` 那种没头没尾的名字不能出现。 */
    private const val FALLBACK = "轴"

    /**
     * 非法字符按**连续一段**替换成一个 `_`，不是逐字替换。
     *
     * 逐字的话「一个换行 + 一个制表符」会变成 `__`，两个空目录名似的下划线挨在一起，
     * 看着像文件坏了。这里包含 Windows/Android 双方的非法集合与全部控制字符——
     * 备份文件是会被 adb pull 到电脑上的，Windows 那边的限制更严，按严的来。
     */
    private val ILLEGAL = Regex("""[/\\:*?"<>|\p{Cntrl}]+""")

    /**
     * 单条导出的文件名：`fgobot-axis-<轴名>-<时间戳>.json`。
     *
     * [stamp] 由调用方给（形如 `0830-2210`），本对象不取当前时间：取时间就得注入时钟
     * 才能测，而这里要测的恰恰是名字怎么拼、怎么清洗。
     */
    fun singleName(axisName: String, stamp: String): String =
        "${PREFIX}axis-${sanitize(axisName)}-$stamp$SUFFIX"

    fun isOurs(displayName: String): Boolean =
        displayName.startsWith(PREFIX) && displayName.endsWith(SUFFIX)

    fun humanSize(bytes: Long): String = if (bytes < 1024) "$bytes B" else "${bytes / 1024} KB"

    private fun sanitize(raw: String): String {
        val cleaned = ILLEGAL.replace(raw.trim(), "_").trim('_').take(MAX_NAME).trim('_')
        return cleaned.ifEmpty { FALLBACK }
    }
}
