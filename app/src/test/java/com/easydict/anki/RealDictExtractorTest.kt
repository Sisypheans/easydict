package com.easydict.anki

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RealDictExtractorTest {

    private val longmanHtml = """
        <link rel="stylesheet" href="lm6.css"><div class="lm6"><span class="entry">
        <div class="ws_info"><span class="related_topics">Related topics: <a>Food/Dish</a></span></div>
        <span class="entryhead">
        <span class="hwd">apple</span>
        <span class="proncodes"><span class="neutral">/</span><span class="pron">ˈæp<i>ə</i>l</span><span class="neutral">/</span></span>
        <span class="pos">noun</span>
        <span class="buttons">
          <span class="popup-button">Examples</span>
          <div class="at-link"><span class="entry"><span class="popheader popexa">EXAMPLES FROM THE CORPUS</span>
          <ul class="exas"><li>a rotten apple</li></ul></span></div>
          <span class="popup-button">Collocations</span>
          <div class="at-link"><span class="entry"><span class="colloc collo">juicy</span></span></div>
        </span>
        </span>
        <span class="sense newline"><span class="sensenum">1</span>
        <span class="gram">[countable, uncountable]</span>
        <span class="def">a hard round fruit</span><span class="defcn">苹果</span>
        <span class="example"><expen>apple pie</expen><expcn>苹果派</expcn></span></span>
        <span class="sense newline"><span class="sensenum">2</span>
        <span class="def">the tree that produces apples</span><span class="defcn">苹果树</span></span>
        </span></div>
    """.trimIndent()

    private val xinshijiHtml = """
        <link href="ncecd.css" rel="stylesheet"/><h2 class="header">apple</h2>
        <section class="ncecd_con"><pron>/ˈæp<sup>ə</sup>l/</pron><span class="class">n.</span>
        <div class="sense"><b class="num">1.</b><strong class="brief_ex">(fruit)</strong><span class="zh">苹果(果实)</span></div>
        <p class="ex">I want an apple.<span class="zh">我想要一个苹果。</span></p>
        <div class="sense"><b class="num">2.</b><strong class="brief_ex">(apple tree)</strong><span class="zh">苹果树</span></div>
        <div class="maybe_phrase"><span class="mphr_en">apple tree</span><span class="zh">苹果树</span></div>
        </section>
    """.trimIndent()

    private val mojiHtml = """
        <link rel="stylesheet" type="text/css" href="mojicishu.css">
        <h3 class="entry_name">傷痕【しょうこん①】</h3>
        <div class="seealso">See also: <a href="entry://傷痕【きずあと◎】">傷痕【きずあと◎】</a></div>
        <div class="cixing"><div id="bE5908D" class="cixing_title">名</div>
        <div class="explanation">伤痕。</div>
        <div class="sentence"><div class="sentence_o">ほおに残る傷痕。</div><div class="sentence_t">留在脸颊的伤痕。</div></div></div>
    """.trimIndent()

    private val xsjrihHtml = """
        <link rel="stylesheet" href="xinrihanshuangjie.css"><div class="wrap-switch">
        <div class="ncdata-header"><h1><span class="word">きずあと</span><span>【<span>傷痕</span>】</span></h1></div>
        <div class="ncdata-body"><div class="ncdata-sense"><ul class="ncdata-sense-wrap"><li>
        <span>きずが治ったのち，皮膚に残ったあと。</span><span class="divide-imgs"></span><span>伤痕，伤疤。</span>
        <div class="unit-example"><strong class="dot">⇒</strong>
        <p><span class="example-source">—が残る</span><span>留下伤疤。</span></p></div>
        </li></ul></div></div></div>
        <div class="wrap-switch">
        <div class="ncdata-header"><h1><span class="word">しょうこん</span><span>【<span>傷痕</span>】</span></h1></div>
        <div class="ncdata-body"><div class="ncdata-sense"><ul class="ncdata-sense-wrap"><li>
        <span>きずあと。</span><span class="divide-imgs"></span><span>伤痕。创伤痕迹。</span>
        </li></ul></div></div></div>
    """.trimIndent()

    private val xsjrihCatHtml = """
        <div class="wrap-switch"><div class="ncdata-header"><h1><span class="word">そんな</span></h1></div>
        <div class="ncdata-body"><p class="sense-cat">(形动)</p><div class="ncdata-sense">
        <ul class="ncdata-sense-wrap"><li><span>そのような。そういう。</span>
        <span class="divide-imgs"></span><span>那么，那般。</span></li></ul></div></div></div>
    """.trimIndent()

    @Test
    fun `朗文只取正文义项，弹层噪声被丢掉`() {
        val entry = LongmanExtractor.extract(longmanHtml)
        assertEquals("apple", entry?.word)
        assertEquals("ˈæpəl", entry?.phonetic)
        assertEquals(2, entry?.senses?.size)
        assertTrue(entry!!.senses[0].startsWith("1. [countable, uncountable] a hard round fruit"))
        assertTrue(entry.senses[0].endsWith("苹果"))
        assertEquals("apple pie\n苹果派", entry.examples.first())
        val joined = entry.senses.joinToString("\n")
        assertFalse(joined.contains("CORPUS"))
        assertFalse(joined.contains("juicy"))
    }

    @Test
    fun `新世纪义项与例句分开取`() {
        val entry = XinshijiExtractor.extract(xinshijiHtml)
        assertEquals("apple", entry?.word)
        assertEquals("/ˈæpəl/", entry?.phonetic)
        assertEquals(listOf("1. (fruit) 苹果(果实)", "2. (apple tree) 苹果树"), entry?.senses)
        assertEquals("I want an apple.\n我想要一个苹果。", entry?.examples?.first())
    }

    @Test
    fun `MOJi 从词条名拆出读音并跳过索引页`() {
        val entry = MojiExtractor.extract(mojiHtml)
        assertEquals("傷痕", entry?.word)
        assertEquals("しょうこん①", entry?.phonetic)
        assertEquals(listOf("名. 伤痕。"), entry?.senses)
        assertEquals("ほおに残る傷痕。\n留在脸颊的伤痕。", entry?.examples?.first())
        assertNull(MojiExtractor.extract("@@@LINK=リンゴ【りんご◎】"))
    }

    @Test
    fun `日汉双解按读音块抽义项并拆出表记`() {
        val entry = XsjrihExtractor.extract(xsjrihHtml)
        assertEquals("傷痕", entry?.word)
        assertEquals("きずあと / しょうこん", entry?.phonetic)
        assertEquals(2, entry?.senses?.size)
        assertEquals("きずが治ったのち，皮膚に残ったあと。\n伤痕，伤疤。", entry?.senses?.first())
        assertEquals("—が残る\n留下伤疤。", entry?.examples?.first())
    }

    @Test
    fun `日汉双解把词性挂在首个义项前`() {
        val entry = XsjrihExtractor.extract(xsjrihCatHtml)
        assertEquals("そんな", entry?.word)
        assertEquals("そんな", entry?.phonetic)
        assertEquals(listOf("(形动) そのような。そういう。\n那么，那般。"), entry?.senses)
    }

    @Test
    fun `按结构指纹选中对应词典`() {
        assertEquals("longman", DictExtractors.candidates(DictExtractors.registry, longmanHtml).first().name)
        assertEquals("xinshiji", DictExtractors.candidates(DictExtractors.registry, xinshijiHtml).first().name)
        assertEquals("xsjrih", DictExtractors.candidates(DictExtractors.registry, xsjrihHtml).first().name)
        assertEquals("moji", DictExtractors.candidates(DictExtractors.registry, mojiHtml).first().name)
    }

    @Test
    fun `没有指纹命中时整段兜底`() {
        val entry = DictExtractors.extract("<div class=\"unknown\"><p>苹果</p></div>")
        assertEquals(listOf("苹果"), entry?.senses)
    }
}
