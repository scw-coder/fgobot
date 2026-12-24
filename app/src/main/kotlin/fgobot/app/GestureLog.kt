package fgobot.app

class GestureLog(private val capacity: Int = 20, private val clock: () -> Long = System::currentTimeMillis) {

    private val entries = ArrayDeque<Pair<Long, String>>()

    /** 记一笔，满了丢最早的。 */
    @Synchronized
    fun add(event: String) {
        entries.addLast(clock() to event)
        while (entries.size > capacity) entries.removeFirst()
    }

    /** 报告里的那一段：每行「距现在多少 ms + 事件」，自旧到新；一条都没有时照实说。 */
    @Synchronized
    fun format(): String {
        if (entries.isEmpty()) return "最近的注入记录：无（这个进程里还没注入过）"
        val now = clock()
        return (listOf("最近的注入记录（距写报告 ms）：") + entries.map { (t, e) -> "  ${t - now}  $e" }).joinToString("\n")
    }

    companion object {
        /** 进程内唯一的一份：[InjectService] 写，[OverlayService] 写停机报告时读。 */
        val shared = GestureLog()
    }
}
