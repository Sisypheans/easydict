package com.easydict.anki

import com.easydict.data.LookupEntry
import com.easydict.data.LookupResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CssScopeTest {

    @Test
    fun `类选择器加作用域前缀`() {
        assertEquals(".ed-dict .a{color:red}", CssScope.apply(".a{color:red}"))
    }

    @Test
    fun `选择器列表逐个加前缀`() {
        assertEquals(".ed-dict .a,.ed-dict .b{color:red}", CssScope.apply(".a,.b{color:red}"))
    }

    @Test
    fun `body 与 html 换成根选择器`() {
        assertEquals(
            ".ed-dict{margin:0}.ed-dict .x{font-size:14px}",
            CssScope.apply("body{margin:0}html .x{font-size:14px}")
        )
    }

    @Test
    fun `媒体查询内部同样加前缀`() {
        assertEquals(
            "@media (max-width:600px){.ed-dict .b{color:blue}}",
            CssScope.apply("@media (max-width:600px){.b{color:blue}}")
        )
    }

    @Test
    fun `字体面与动画声明保持原样`() {
        val css = "@font-face{font-family:x;src:url(a.woff)}@keyframes k{0%{opacity:0}}"
        assertEquals(css, CssScope.apply(css))
    }

    @Test
    fun `注释被剥离，嵌套结构不被破坏`() {
        val css = "/* head */\n.lm6 .sense{color:#333}"
        assertEquals(".ed-dict .lm6 .sense{color:#333}", CssScope.apply(css))
    }

    @Test
    fun `原始词条带上作用域后的词典样式`() {
        val html = "<link rel=\"stylesheet\" href=\"lm6.css\"><div class=\"lm6\"><span class=\"def\">苹果</span></div>"
        val result = LookupResult(
            dictId = "longman",
            dictTitle = "朗文",
            entries = listOf(LookupEntry("apple", html)),
            format = "Html"
        )
        val fields = AnkiNote.build("apple", result) { href ->
            if (href == "lm6.css") ".lm6 .def{color:red}" else null
        }
        val raw = fields[AnkiNote.FIELD_RAW].orEmpty()
        assertTrue(raw.contains(".ed-dict .lm6 .def{color:red}"))
        assertTrue(raw.contains("<div class=\"ed-dict\">"))
        assertTrue(!raw.contains("<link"))
    }
}
