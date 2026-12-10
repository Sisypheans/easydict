package com.easydict.anki

import org.jsoup.Jsoup

/**
 * 新世纪英汉大词典。
 *
 * 义项是 div.sense（.num 序号 + .brief_ex 英文括注 + .zh 中文释义），
 * 例句是同级的 p.ex，与义项不构成父子关系。
 */
object XinshijiExtractor : DictExtractor {

    private val CLASS_ROOT = Regex("class=\"[^\"]*\\bncecd_con\\b")
    private val CLASS_HEADER = Regex("class=\"[^\"]*\\bheader\\b")
    private val CLASS_BRIEF = Regex("class=\"[^\"]*\\bbrief_ex\\b")
    private val CLASS_ZH = Regex("class=\"[^\"]*\\bzh\\b")

    override val name: String = "xinshiji"

    override val required: List<Regex> = listOf(CLASS_ROOT, CLASS_BRIEF)
    override val optional: List<Regex> = listOf(CLASS_HEADER, CLASS_ZH)
    override val minScore: Int = 1

    override fun extract(html: String): DictEntry? {
        val doc = Jsoup.parse(html)
        doc.select(".maybe_phrase").remove()
        val word = doc.selectFirst("h2.header")?.text().orEmpty()
        val phonetic = doc.selectFirst("pron")?.text()?.trim().orEmpty()

        val senses = doc.select("div.sense").mapNotNull { sense ->
            val chinese = sense.selectFirst(".zh")?.text()?.trim().orEmpty()
            if (chinese.isBlank()) return@mapNotNull null
            val number = sense.selectFirst(".num")?.text()?.trim().orEmpty()
            val brief = sense.selectFirst(".brief_ex")?.text()?.trim().orEmpty()
            listOfNotNull(
                number.takeIf { it.isNotBlank() },
                brief.takeIf { it.isNotBlank() },
                chinese
            ).joinToString(" ")
        }

        val examples = doc.select("p.ex").mapNotNull { example ->
            val zh = example.selectFirst(".zh")?.text()?.trim().orEmpty()
            val en = example.clone().apply { select(".zh").remove() }.text().trim()
            when {
                en.isBlank() && zh.isBlank() -> null
                zh.isBlank() -> en
                en.isBlank() -> zh
                else -> "$en\n$zh"
            }
        }

        if (senses.isEmpty()) return null
        return DictEntry(word, phonetic, senses, examples)
    }
}
