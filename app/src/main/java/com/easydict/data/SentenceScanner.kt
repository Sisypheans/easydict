package com.easydict.data

/**
 * 不依赖 Android 的日语句子候选扫描器。
 *
 * 从每个字符位置尝试不同长度的原文，原文和词形还原结果都必须由词典确认。
 * 这对应 Yomitan 的 substring/deinflection 候选生成，而不是把 BreakIterator
 * 的边界当成唯一正确答案。
 */
internal class SentenceScanner(
    private val rules: Deinflector.InflectionRules,
    private val contains: (String) -> Boolean,
    private val maxLength: Int = 32
) {
    private val functionalWords = setOf(
        "の", "を", "に", "へ", "と", "で", "は", "が", "も", "か", "ね", "よ", "な", "さ",
        "ぞ", "ぜ", "や", "から", "まで", "より", "ので", "のに", "けど", "けれど",
        "です", "ます", "ました", "ません", "でした", "た", "だ", "て", "ない", "ぬ", "ん",
        "う", "よう", "れる", "られる", "せる", "させる", "たり", "だり", "そう", "よね",
        "ですから", "ですが", "ください", "ばかり", "さん", "ちゃん", "お"
    )
    private val particles = listOf(
        "から", "まで", "より", "ので", "のに", "けど", "で", "に", "へ", "と", "は", "が",
        "も", "を", "か", "ね", "よ", "な"
    )
    data class Match(
        val surface: String,
        val start: Int,
        val end: Int,
        /** 可实际查询的词。原文存在时在首位，其后是所有经词典确认的原型。 */
        val queries: List<String>,
        val exact: Boolean,
        val depth: Int = 0
    )

    /** 句中所有位置的全部有效候选，包括互相重叠的候选。 */
    fun candidates(sentence: String): List<Match> {
        val output = ArrayList<Match>()
        val lemmaCache = HashMap<String, List<Deinflector.Transformation>>()
        for (start in sentence.indices) {
            if (!isWordChar(sentence[start])) continue
            val limit = maxEndpoint(sentence, start)
            for (end in start + 1..limit) {
                val surface = sentence.substring(start, end)
                val direct = contains(surface)
                if (shouldSkipBoundary(sentence, start, end, surface, direct)) continue
                val transformations = if (direct) {
                    emptyList()
                } else {
                    lemmaCache.getOrPut(surface) {
                        val matched = rules.transformCandidates(surface)
                            .filter { contains(it.text) }
                        val shortest = matched.minOfOrNull { it.depth } ?: Int.MAX_VALUE
                        matched.filter { it.depth == shortest }
                    }
                }
                if (!direct && transformations.isEmpty()) {
                    if (surface in functionalWords) {
                        output.add(Match(surface, start, end, emptyList(), exact = false))
                    }
                    continue
                }
                val queries = LinkedHashSet<String>()
                if (direct) queries.add(surface)
                queries.addAll(transformations.map { it.text })
                output.add(
                    Match(
                        surface = surface,
                        start = start,
                        end = end,
                        queries = queries.toList(),
                        exact = direct,
                        depth = transformations.minOfOrNull { it.depth } ?: 0
                    )
                )
            }
        }
        return output
    }

    /**
     * 从左到右选择覆盖当前位置的最长有效候选。完整活用形通常比词干更长，
     * 因而自然得到「終えた / 拾って / 止まりました」，无需给每个词干额外加权。
     */
    fun scan(sentence: String): List<Match> {
        val atStart = candidates(sentence).groupBy { it.start }
        val result = ArrayList<Match>()
        val seenQueries = HashSet<String>()
        var index = 0
        while (index < sentence.length) {
            val choices = atStart[index].orEmpty()
            if (choices.isEmpty()) {
                index++
                continue
            }
            val contextual = choices.filterNot { match ->
                // 助词「と」后若能形成完整动词短语，不采用「としゃ」这类跨词直接词条。
                match.exact && match.surface.startsWith("と") && match.surface.length > 1 &&
                    sentence.getOrNull(index + 1) in '\u3040'..'\u30FF' &&
                    atStart[index + 1].orEmpty().any { it.end > match.end && !it.exact }
            }
            val best = (contextual.ifEmpty { choices }).maxWithOrNull(
                compareBy<Match> { it.end }
                    .thenBy { if (it.queries.isEmpty()) 1 else 0 }
                    .thenBy { it.depth }
                    .thenBy { if (it.exact) 0 else 1 }
            )!!
            for (query in best.queries) {
                val singleKana = best.surface.length == 1 && best.surface[0] in '\u3040'..'\u309F'
                if (!singleKana && seenQueries.add(query.lowercase())) {
                    result.add(best.copy(surface = best.surface, queries = listOf(query)))
                }
            }
            index = best.end.coerceAtLeast(index + 1)
        }
        return result
    }

    private fun shouldSkipBoundary(
        sentence: String,
        start: Int,
        end: Int,
        surface: String,
        direct: Boolean
    ): Boolean {
        // 「そこです」中的「そこで」是跨词片段；です应从で开始单独识别。
        if (surface.endsWith("で") && end < sentence.length && sentence[end] == 'す') return true
        // 动词て形后续「そう」时，不应把「驚いてそう」整体还原成另一个动词。
        if (!surface.endsWith("てそう") && !surface.endsWith("でそう")) {
            // 普通长度候选继续判断；只有含该边界的长变形需要排除。
        } else if (surface.length > 4) {
            return true
        }
        // 「終えたばかり」中的「たばかり」不是动词「たばかる」的活用。
        if (surface.length > 3 && surface.endsWith("ばかり") &&
            surface.dropLast(3).endsWith("た")
        ) return true
        // 「犯さん」中的「さん」是接在名词后的敬称，不是「す」的拨音变形。
        if (surface.endsWith("さん") && surface.length > 2) {
            val prefix = surface.dropLast(2)
            if (prefix.isNotEmpty() && prefix.any { it in '\u4E00'..'\u9FFF' } && contains(prefix)) return true
        }
        // 「ばかり」是独立语法词，不能因为词典未收录就退化成「ばか」。
        if (surface == "ばか" && start >= 3 && sentence[start - 1] == 'た' &&
            end < sentence.length && sentence[end] == 'り'
        ) return true
        // 排除「そこに / そこで」这类内容词+助词被当成一个查询目标；
        // 助词自身（如「から」）不受影响。
        // 排除「そこに / そこで」这类内容词+助词被当成一个变形目标。
        // 直接收录的词条（例如「そこに」作为固定表达）不做此限制。
        if (!direct && surface !in functionalWords) {
            for (particle in particles.sortedByDescending { it.length }) {
                if (surface.length > particle.length + 1 && surface.endsWith(particle)) {
                    val prefix = surface.dropLast(particle.length)
                    if (prefix.length >= 2 && contains(prefix)) return true
                }
            }
        }
        // 「がする」「に置いて」把前面的助词并入了动词变形；直接词条不拆。
        if (!direct && surface.length > 1) {
            for (particle in listOf("が", "を", "に", "と", "で", "は", "も")) {
                if (surface.startsWith(particle) && surface.length > particle.length + 1) {
                    val rest = surface.substring(particle.length)
                    val restIsWord = contains(rest) || rules.transformCandidates(rest)
                        .any { contains(it.text) }
                    if (restIsWord) return true
                }
            }
        }
        return false
    }

    private fun maxEndpoint(sentence: String, start: Int): Int {
        var end = start
        while (end < sentence.length && end - start < maxLength && isWordChar(sentence[end])) {
            end++
        }
        return end
    }

    private fun isWordChar(char: Char): Boolean =
        Character.isLetterOrDigit(char) || char == 'ー' || char == '々' || char == '〆'
}
