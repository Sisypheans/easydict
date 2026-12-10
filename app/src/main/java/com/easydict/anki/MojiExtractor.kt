package com.easydict.anki

import org.jsoup.Jsoup

/**
 * MOJi 辞書。
 *
 * 词条名带读音与声调（傷痕【しょうこん①】），拆出来正好当音标；
 * 每个 div.cixing 是一个词性块（.cixing_title 词性 + .explanation 释义），
 * 例句是 .sentence 里的 .sentence_o（日文）与 .sentence_t（中文）。
 */
object MojiExtractor : DictExtractor {

    private val CLASS_CIXING = Regex("class=\"[^\"]*\\bcixing\\b")
    private val CLASS_ENTRY_NAME = Regex("class=\"[^\"]*\\bentry_name\\b")
    private val CLASS_EXPLANATION = Regex("class=\"[^\"]*\\bexplanation\\b")
    private val CLASS_SENTENCE = Regex("class=\"[^\"]*\\bsentence_o\\b")

    private val ENTRY_NAME = Regex("^(.+?)【(.+?)】\\s*$")

    override val name: String = "moji"

    override val required: List<Regex> = listOf(CLASS_CIXING)
    override val optional: List<Regex> = listOf(CLASS_ENTRY_NAME, CLASS_EXPLANATION, CLASS_SENTENCE)
    override val minScore: Int = 1

    override fun extract(html: String): DictEntry? {
        if (html.trimStart().startsWith("@@@LINK=")) return null
        val doc = Jsoup.parse(html)
        doc.select(".seealso").remove()
        val raw = doc.selectFirst(".entry_name")?.text().orEmpty().trim()
        if (raw.isBlank()) return null
        val parsed = ENTRY_NAME.find(raw)
        val word = parsed?.groupValues?.get(1)?.trim() ?: raw
        val phonetic = parsed?.groupValues?.get(2)?.trim().orEmpty()

        val senses = doc.select("div.cixing").mapNotNull { block ->
            val explanation = block.selectFirst(".explanation")?.text()?.trim().orEmpty()
            if (explanation.isBlank()) return@mapNotNull null
            val pos = block.selectFirst(".cixing_title")?.text()?.trim().orEmpty()
            if (pos.isBlank()) explanation else "$pos. $explanation"
        }

        val examples = doc.select(".sentence").mapNotNull { sentence ->
            val ja = sentence.selectFirst(".sentence_o")?.text()?.trim().orEmpty()
            val zh = sentence.selectFirst(".sentence_t")?.text()?.trim().orEmpty()
            when {
                ja.isBlank() && zh.isBlank() -> null
                zh.isBlank() -> ja
                ja.isBlank() -> zh
                else -> "$ja\n$zh"
            }
        }

        if (senses.isEmpty()) return null
        return DictEntry(word, phonetic, senses, examples)
    }
}
