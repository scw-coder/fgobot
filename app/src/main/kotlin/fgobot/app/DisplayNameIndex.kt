package fgobot.app

class DisplayNameIndex(servantsTsv: String, displayNamesTsv: String) {

    /** 正式名 → 名录 id（同正式名多职介即多个 id）。 */
    private val idsByOfficial = mutableMapOf<String, MutableSet<Int>>()
    private val officialLayer = mutableMapOf<String, MutableSet<String>>()
    private val aliasLayer = mutableMapOf<String, MutableSet<String>>()
    private val supplementLayer = mutableMapOf<String, MutableSet<String>>()

    init {
        for (line in servantsTsv.lineSequence()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val cols = line.split("\t")
            if (cols.size < 2) continue
            val official = cols[1]
            cols[0].trim().toIntOrNull()?.let { idsByOfficial.getOrPut(official) { mutableSetOf() } += it }
            officialLayer.addTo(normalizeName(official), official)
            if (cols.size > 5) {
                for (alias in cols[5].split("|")) aliasLayer.addTo(normalizeName(alias), official)
            }
        }
        for (line in displayNamesTsv.lineSequence()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val cols = line.split("\t")
            if (cols.size < 2 || cols[0] == "显示名") continue
            supplementLayer.addTo(normalizeName(cols[0]), cols[1])
        }
    }

    /** 命中的最高一层给出的正式名集合；三层都不中为空集。只给 [officialNameOf] 用。 */
    private fun officialNamesOf(text: String): Set<String> {
        val k = normalizeName(text)
        if (k.isEmpty()) return emptySet()
        return supplementLayer[k] ?: officialLayer[k] ?: aliasLayer[k] ?: emptySet()
    }

    /**
     * 读到的一串字对应的全部候选 id：补充表、正式名、别名**三层的并集**（裁定 R52，见类注释）。**空集 = 不认识**。
     * 多于一个时调用方须另凭职介等消歧，不可任取其一。
     */
    fun candidatesOf(text: String): Set<Int> {
        val k = normalizeName(text)
        if (k.isEmpty()) return emptySet()
        val officials = supplementLayer[k].orEmpty() + officialLayer[k].orEmpty() + aliasLayer[k].orEmpty()
        return officials.flatMapTo(mutableSetOf()) { idsByOfficial[it].orEmpty() }
    }

    /**
     * 候选的正式名**恰好一个**时返回它；不认识或一名多人返回 `null`——
     * 明确的「认不出」，调用方据此退回按槽位跑。
     */
    fun officialNameOf(text: String): String? = officialNamesOf(text).singleOrNull()

    companion object {
        private fun MutableMap<String, MutableSet<String>>.addTo(key: String, official: String) {
            if (key.isNotEmpty()) getOrPut(key) { mutableSetOf() } += official
        }

        private const val PUNCT = "·・。、，；：！？〔〕【】（）()《》〈〉「」『』／/|－-—_.,、 　:：;!?[]［］“”‘’\"'"

        internal fun normalizeName(s: String): String =
            java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)
                .replace("等级", "")
                .filter { !it.isDigit() && it !in PUNCT }
                .trim()
                .uppercase()
    }
}
