package com.easydict.anki

import org.jsoup.Jsoup

/**
 * 朗文当代高级英语词典。
 *
 * 词源、语料库例句、词群、搭配全部挂在 .buttons 的弹层里，先整块移除，
 * 正文的义项在 .sense 中（.def 英文 + .defcn 中文）。
 */
object LongmanExtractor : DictExtractor {

    private val CLASS_LM6 = Regex("class=\"[^\"]*\\blm6\\b")
    private val CLASS_HWD = Regex("class=\"[^\"]*\\bhwd\\b")
    private val CLASS_PRON = Regex("class=\"[^\"]*\\bpron\\b")
    private val CLASS_SENSE = Regex("class=\"[^\"]*\\bsense\\b")
    private val CLASS_DEFCN = Regex("class=\"[^\"]*\\bdefcn\\b")

    override val name: String = "longman"

    override val required: List<Regex> = listOf(CLASS_LM6)
    override val optional: List<Regex> = listOf(CLASS_HWD, CLASS_PRON, CLASS_SENSE, CLASS_DEFCN)
    override val minScore: Int = 2

    override fun extract(html: String): DictEntry? {
        val doc = Jsoup.parse(html)
        doc.select("span.buttons").remove()
        val word = doc.selectFirst(".entryhead .hwd")?.text().orEmpty()
        val phonetic = doc.selectFirst(".proncodes .pron")?.text()?.replace(" ", "").orEmpty()

        val senses = mutableListOf<String>()
        val examples = mutableListOf<String>()
        for (sense in doc.select(".sense")) {
            val definition = sense.selectFirst(".def")?.text().orEmpty()
            if (definition.isBlank()) continue
            val number = sense.selectFirst(".sensenum")?.text().orEmpty().trim()
            val grammar = sense.selectFirst(".gram")?.text().orEmpty().trim()
            val chinese = sense.selectFirst(".defcn")?.text().orEmpty().trim()
            val head = listOfNotNull(
                number.takeIf { it.isNotBlank() }?.let { "$it." },
                grammar.takeIf { it.isNotBlank() },
                definition
            ).joinToString(" ")
            senses += if (chinese.isBlank()) head else "$head\n$chinese"
            for (example in sense.select(".example")) {
                val en = example.selectFirst("expen")?.text()?.trim().orEmpty()
                if (en.isBlank()) continue
                val zh = example.selectFirst("expcn")?.text()?.trim().orEmpty()
                examples += if (zh.isBlank()) en else "$en\n$zh"
            }
        }
        if (senses.isEmpty()) return null
        return DictEntry(word, phonetic, senses, examples)
    }
}
