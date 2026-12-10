package com.easydict.anki

import org.jsoup.Jsoup

/**
 * 新世纪日汉双解大辞典。
 *
 * 一个读音一个 .wrap-switch 块，词头形如「きずあと【傷痕】」：前面是读音，方括号里是表记。
 * 每个 li 依次是日文释义与中文释义，例句放在 .unit-example 中。
 */
object XsjrihExtractor : DictExtractor {

    private val CLASS_SENSE = Regex("class=\"[^\"]*ncdata-sense\"")
    private val CLASS_WRAP = Regex("class=\"[^\"]*ncdata-sense-wrap\"")
    private val CLASS_WORD = Regex("class=\"[^\"]*\\bword\\b")
    private val CLASS_CAT = Regex("class=\"[^\"]*\\bsense-cat\\b")
    private val CLASS_EXAMPLE = Regex("class=\"[^\"]*\\bunit-example\\b")

    private val HEADER = Regex("^(.+?)【(.+?)】\\s*$")

    override val name: String = "xsjrih"

    override val required: List<Regex> = listOf(CLASS_SENSE, CLASS_WRAP)
    override val optional: List<Regex> = listOf(CLASS_WORD, CLASS_CAT, CLASS_EXAMPLE)
    override val minScore: Int = 1

    override fun extract(html: String): DictEntry? {
        val doc = Jsoup.parse(html)
        val blocks = doc.select(".wrap-switch")
        if (blocks.isEmpty()) return null

        val headers = blocks.mapNotNull { it.selectFirst(".ncdata-header h1")?.text()?.trim() }
        val parsed = headers.map { header ->
            val match = HEADER.find(header)
            (match?.groupValues?.get(1)?.trim() ?: header) to
                (match?.groupValues?.get(2)?.trim() ?: "")
        }
        val word = parsed.firstOrNull { it.second.isNotBlank() }?.second
            ?: parsed.firstOrNull()?.first.orEmpty()
        val phonetic = parsed.map { it.first }.filter { it.isNotBlank() }.distinct()
            .joinToString(" / ")

        val senses = mutableListOf<String>()
        val examples = mutableListOf<String>()
        for (block in blocks) {
            val category = block.selectFirst(".sense-cat")?.text()?.trim().orEmpty()
            var firstItem = true
            for (item in block.select(".ncdata-sense-wrap > li")) {
                val spans = item.children()
                    .filter { it.tagName() == "span" && !it.hasClass("divide-imgs") }
                val japanese = spans.getOrNull(0)?.text()?.trim().orEmpty()
                val chinese = spans.getOrNull(1)?.text()?.trim().orEmpty()
                val text = listOf(japanese, chinese).filter { it.isNotBlank() }.joinToString("\n")
                if (text.isBlank()) continue
                senses += if (firstItem && category.isNotBlank()) "$category $text" else text
                firstItem = false
                for (example in item.select(".unit-example p")) {
                    val source = example.selectFirst(".example-source")?.text()?.trim().orEmpty()
                    val rest = example.clone().apply {
                        select(".example-source, strong").remove()
                    }.text().trim()
                    val line = listOf(source, rest).filter { it.isNotBlank() }.joinToString("\n")
                    if (line.isNotBlank()) examples += line
                }
            }
        }
        if (senses.isEmpty()) return null
        return DictEntry(word, phonetic, senses, examples)
    }
}
