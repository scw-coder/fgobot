package fgobot.app

import fgobot.vision.ServantClass

data class ServantEntry(
    val id: Int,
    val cn: String,
    val jp: String,
    val en: String,
    val page: String,
    val alias: List<String>,
    val method: String,
    val cls: ServantClass,
    val rarity: Int,
)

/**
 * 解析 `assets/servants.tsv`。
 *
 * 格式：`#` 开头是注释（含署名），其余每行九列制表符分隔，别名列内部用 `|` 分隔；
 * 第 8 列是职介枚举名（如 `CASTER`），第 9 列是星级。
 * 用 TSV 不用 JSON 的理由见 `ServantIndexTest` 的 KDoc——`org.json` 在 JVM 单测里是空壳桩。
 *
 * 列数不对就抛，不静默跳过：一行错位意味着资源生成脚本出了问题，
 * 而静默跳过会让「名单少了几个人」这件事无声滑过去。
 */
fun parseServantIndex(text: String): List<ServantEntry> =
    text.lineSequence()
        .map { it.trimEnd('\r') }
        .filter { it.isNotBlank() && !it.startsWith("#") }
        .map { line ->
            val f = line.split('\t')
            require(f.size == COLUMN_COUNT) {
                "从者名录每行应有 $COLUMN_COUNT 列，实际 ${f.size} 列：$line"
            }
            ServantEntry(
                id = f[0].toIntOrNull() ?: error("id 不是整数：$line"),
                cn = f[1],
                jp = f[2],
                en = f[3],
                page = f[4],
                alias = f[5].split('|').filter { it.isNotBlank() },
                method = f[6],
                cls = ServantClass.entries.firstOrNull { it.name == f[7] }
                    ?: error("职介不是枚举名：$line"),
                rarity = f[8].toIntOrNull() ?: error("星级不是整数：$line"),
            )
        }
        .toList()

private const val COLUMN_COUNT = 9

fun searchServants(query: String, all: List<ServantEntry>): List<ServantEntry> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return all
    return all.mapNotNull { e -> rankOf(q, e)?.let { it to e } }
        .sortedWith(compareBy({ it.first }, { it.second.id }))
        .map { it.second }
}

/** `null` 表示不匹配。0=完全匹配、1=前缀、2=子串。 */
private fun rankOf(q: String, e: ServantEntry): Int? {
    var best: Int? = null
    for (raw in sequenceOf(e.cn, e.jp, e.en) + e.alias.asSequence()) {
        val f = raw.lowercase()
        val r = when {
            f == q -> 0
            f.startsWith(q) -> 1
            f.contains(q) -> 2
            else -> continue
        }
        if (best == null || r < best) best = r
        if (best == 0) return 0
    }
    return best
}
