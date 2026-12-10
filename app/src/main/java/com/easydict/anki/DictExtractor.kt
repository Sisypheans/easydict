package com.easydict.anki

/** 词条 HTML 的结构化抽取结果。 */
data class DictEntry(
    val word: String = "",
    val phonetic: String = "",
    val senses: List<String> = emptyList(),
    val examples: List<String> = emptyList()
)

/**
 * 词典结构抽取器。
 *
 * 判断依据是词条 HTML 的结构特征而不是词典名：required 全部命中才算候选，
 * optional 的命中数作为得分，得分越高越优先；抽取失败则继续尝试下一个候选。
 */
interface DictExtractor {

    val name: String

    /** 必须命中的特征，任一不命中即不适用。 */
    val required: List<Regex> get() = emptyList()

    /** 加分特征，命中越多越优先。 */
    val optional: List<Regex> get() = emptyList()

    /** optional 的最低命中数。 */
    val minScore: Int get() = 0

    fun extract(html: String): DictEntry?
}

object DictExtractors {

    /** 具体词典的结构抽取器排在前面，兜底永远放最后。 */
    internal val registry: List<DictExtractor> = listOf(
        LongmanExtractor,
        XinshijiExtractor,
        XsjrihExtractor,
        MojiExtractor,
        PlainTextExtractor
    )

    fun extract(html: String): DictEntry? = extract(registry, html)

    internal fun extract(extractors: List<DictExtractor>, html: String): DictEntry? =
        candidates(extractors, html).firstNotNullOfOrNull { it.extract(html) }

    /** 按结构指纹过滤并按得分排序，得分相同时保持注册顺序。 */
    internal fun candidates(extractors: List<DictExtractor>, html: String): List<DictExtractor> =
        extractors
            .mapNotNull { extractor ->
                if (!extractor.required.all { it.containsMatchIn(html) }) return@mapNotNull null
                val score = extractor.optional.count { it.containsMatchIn(html) }
                if (score < extractor.minScore) null else extractor to score
            }
            .sortedByDescending { it.second }
            .map { it.first }
}

/** 兜底：整个词条当纯文本，不丢内容。 */
object PlainTextExtractor : DictExtractor {

    override val name: String = "plain-text"

    override fun extract(html: String): DictEntry? {
        val text = htmlToText(RAW_DIVIDER.replace(html, "\n\n"))
        if (text.isBlank()) return null
        return DictEntry(senses = listOf(text))
    }

    private val RAW_DIVIDER = Regex("(?i)<hr\\b[^>]*>")
}

/** 词条 HTML 转纯文本：块级标签转换行，去掉脚本、样式与所有标签。 */
internal fun htmlToText(html: String): String {
    var text = SCRIPT_STYLE.replace(html, " ")
    text = text.replace(BLOCK_BREAK, "\n")
    text = text.replace("<br>", "\n")
    text = text.replace(TAG, " ")
    text = decodeEntities(text)
    return text.lines()
        .joinToString("\n") { it.replace(WHITESPACE, " ").trim() }
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()
}

internal val SCRIPT_STYLE = Regex("(?is)<(script|style)\\b[^>]*>.*?</\\1\\s*>")

private val BLOCK_BREAK = Regex(
    "(?i)<\\s*/\\s*(p|div|li|tr|h[1-6]|blockquote|section|article|table)\\b[^>]*>"
)

private val TAG = Regex("(?s)<[^>]+>")

private val WHITESPACE = Regex("[\\t\\u00a0 ]+")

private val NUMERIC_ENTITY = Regex("&#(\\d+);")

private fun decodeEntities(text: String): String = text
    .replace("&nbsp;", " ")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&quot;", "\"")
    .replace("&#39;", "'")
    .replace("&amp;", "&")
    .replace(NUMERIC_ENTITY) { match ->
        val code = match.groupValues[1].toIntOrNull() ?: return@replace match.value
        code.toChar().toString()
    }
