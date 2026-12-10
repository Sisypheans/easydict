package com.easydict.anki

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DictExtractorTest {

    private class FakeExtractor(
        override val name: String,
        override val required: List<Regex> = emptyList(),
        override val optional: List<Regex> = emptyList(),
        override val minScore: Int = 0,
        private val result: DictEntry? = null
    ) : DictExtractor {
        override fun extract(html: String): DictEntry? = result
    }

    @Test
    fun `required 不命中时不是候选`() {
        val extractor = FakeExtractor("a", required = listOf(Regex("class=\"ldoce\"")))
        assertTrue(DictExtractors.candidates(listOf(extractor), "<div class=\"other\">x</div>").isEmpty())
    }

    @Test
    fun `optional 命中越多越优先`() {
        val low = FakeExtractor("low", required = listOf(Regex("entry")), optional = listOf(Regex("phon")))
        val high = FakeExtractor(
            "high",
            required = listOf(Regex("entry")),
            optional = listOf(Regex("phon"), Regex("def"))
        )
        val picked = DictExtractors.candidates(listOf(low, high), "<div class=\"entry\"><b class=\"phon\"/><i class=\"def\"/></div>")
        assertEquals(listOf("high", "low"), picked.map { it.name })
    }

    @Test
    fun `低于 minScore 的候选被排除`() {
        val extractor = FakeExtractor(
            "a",
            required = listOf(Regex("entry")),
            optional = listOf(Regex("phon"), Regex("def")),
            minScore = 2
        )
        assertTrue(DictExtractors.candidates(listOf(extractor), "<div class=\"entry phon\"></div>").isEmpty())
    }

    @Test
    fun `抽取失败时继续尝试下一个候选`() {
        val empty = FakeExtractor("empty", required = listOf(Regex("entry")), optional = listOf(Regex("phon")))
        val hit = FakeExtractor(
            "hit",
            required = listOf(Regex("entry")),
            optional = listOf(Regex("phon"), Regex("def")),
            result = DictEntry(word = "apple", phonetic = "ˈæpl", senses = listOf("苹果"))
        )
        val entry = DictExtractors.extract(listOf(empty, hit), "<div class=\"entry phon def\"></div>")
        assertEquals("apple", entry?.word)
        assertEquals(listOf("苹果"), entry?.senses)
    }

    @Test
    fun `全部候选失败时返回 null`() {
        val empty = FakeExtractor("empty", required = listOf(Regex("entry")))
        assertNull(DictExtractors.extract(listOf(empty), "<div class=\"entry\"></div>"))
    }

    @Test
    fun `兜底抽取器保留整段文本`() {
        val html = "<div class=\"entry\"><p>apple</p><p>苹果</p></div>"
        val entry = DictExtractors.extract(html)
        assertEquals(1, entry?.senses?.size)
        assertEquals("apple\n苹果", entry?.senses?.first())
    }
}
