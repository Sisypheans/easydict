package com.easydict.anki

import com.easydict.data.LookupResult

/**
 * 把查词结果归一化成 EasyDict 卡片类型的字段。
 *
 * 词头与音标优先取结构抽取器识别的结果，没有匹配时退化到启发式。
 * 卡片只显示原始词条（带词典自身样式），纯文本释义不保留。
 */
object AnkiNote {

    const val FIELD_WORD = "Word"
    const val FIELD_PHONETIC = "Phonetic"
    const val FIELD_RAW = "RawEntry"
    const val FIELD_AUDIO = "Audio"
    const val FIELD_IMAGE = "Image"
    const val FIELD_SOURCE = "Source"
    const val FIELD_SOURCE_ID = "SourceId"
    const val FIELD_CONTEXT = "Context"
    const val FIELD_LANG = "Lang"

    fun build(
        word: String,
        result: LookupResult,
        context: String = "",
        styleProvider: ((href: String) -> String?)? = null
    ): MutableMap<String, String> {
        val rawHtml = result.entries.joinToString("<hr>") { it.html }
        val entry = DictExtractors.extract(rawHtml)
        return mutableMapOf(
            FIELD_WORD to (entry?.word?.takeIf { it.isNotBlank() } ?: word),
            FIELD_PHONETIC to (entry?.phonetic?.takeIf { it.isNotBlank() } ?: phoneticOf(rawHtml)),
            FIELD_RAW to buildRaw(rawHtml, collectStyle(rawHtml, styleProvider)),
            FIELD_AUDIO to "",
            FIELD_IMAGE to "",
            FIELD_SOURCE to result.dictTitle,
            FIELD_SOURCE_ID to result.dictId,
            FIELD_CONTEXT to highlightContext(context, word),
            FIELD_LANG to detectLang(word)
        )
    }

    /** 把多个词典的结果合并成一张卡片：每个词典独立作用域，依次排列。 */
    fun buildMulti(
        word: String,
        results: List<LookupResult>,
        context: String = "",
        highlightWord: String = word,
        styleProvider: ((dictId: String, href: String) -> String?)? = null
    ): MutableMap<String, String> {
        val body = StringBuilder()
        val styles = StringBuilder()
        var headWord = ""
        var phonetic = ""
        results.forEachIndexed { index, result ->
            val rawHtml = result.entries.joinToString("<hr>") { it.html }
            val entry = DictExtractors.extract(rawHtml)
            if (headWord.isBlank()) headWord = entry?.word.orEmpty()
            if (phonetic.isBlank()) {
                phonetic = entry?.phonetic?.takeIf { it.isNotBlank() } ?: phoneticOf(rawHtml)
            }
            val cleaned = cleanRaw(rawHtml)
            if (cleaned.isBlank()) return@forEachIndexed

            val root = "ed-dict-$index"
            val css = collectStyle(rawHtml, { href -> styleProvider?.invoke(result.dictId, href) }, ".$root")
            if (css.isNotBlank()) styles.append(css).append('\n')
            body.append("<div class=\"ed-def-page\" data-dict=\"")
                .append(escapeAttr(result.dictTitle))
                .append("\"><div class=\"").append(root).append("\">")
                .append(cleaned).append("</div></div>")
        }
        val raw = buildString {
            if (styles.isNotBlank()) append("<style>").append(styles).append("</style>")
            append(body)
        }
        return mutableMapOf(
            FIELD_WORD to (headWord.takeIf { it.isNotBlank() } ?: word),
            FIELD_PHONETIC to phonetic,
            FIELD_RAW to raw,
            FIELD_AUDIO to "",
            FIELD_IMAGE to "",
            FIELD_SOURCE to results.joinToString(" / ") { it.dictTitle },
            FIELD_SOURCE_ID to results.joinToString(",") { it.dictId },
            FIELD_CONTEXT to highlightContext(context, highlightWord),
            FIELD_LANG to detectLang(word)
        )
    }

    private fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

    private fun escapeAttr(text: String): String = escapeHtml(text).replace("\"", "&quot;")

    /** 原始词条连同它自己的样式一起放进卡片，避免在 Anki 里退化成无样式 HTML。 */
    private fun buildRaw(html: String, style: String): String {
        val body = cleanRaw(html)
        val content = if (body.isBlank()) "" else "<div class=\"ed-dict\">$body</div>"
        val styleTag = if (style.isBlank()) "" else "<style>$style</style>"
        return styleTag + content
    }

    /** 取出词条引用的词典样式并加作用域前缀。 */
    private fun collectStyle(
        html: String,
        provider: ((String) -> String?)?,
        root: String = ".ed-dict"
    ): String {
        if (provider == null) return ""
        val seen = HashSet<String>()
        val css = StringBuilder()
        for (tag in LINK_TAG.findAll(html)) {
            if (!tag.value.contains("stylesheet", ignoreCase = true)) continue
            val href = HREF_ATTR.find(tag.value)?.groupValues?.get(1) ?: continue
            if (!seen.add(href)) continue
            provider(href)?.takeIf { it.isNotBlank() }?.let { css.append(it).append('\n') }
        }
        return if (css.isBlank()) "" else CssScope.apply(css.toString(), root)
    }

    /** 句子里的查询词加粗高亮；其余部分做 HTML 转义。 */
    private fun highlightContext(context: String, word: String): String {
        if (context.isBlank() || word.isBlank()) return escapeHtml(context)
        val asciiWord = word.all { it in 'a'..'z' || it in 'A'..'Z' || it == '\'' || it == '-' }
        val pattern = if (asciiWord) {
            Regex("(?i)(?<![A-Za-z])${Regex.escape(word)}(?![A-Za-z])")
        } else {
            Regex("(?i)${Regex.escape(word)}")
        }
        val out = StringBuilder()
        var last = 0
        for (match in pattern.findAll(context)) {
            if (match.range.first > last) {
                out.append(escapeHtml(context.substring(last, match.range.first)))
            }
            out.append("<b class=\"ed-query\">")
                .append(escapeHtml(match.value))
                .append("</b>")
            last = match.range.last + 1
        }
        if (last < context.length) out.append(escapeHtml(context.substring(last)))
        return if (out.isEmpty()) escapeHtml(context) else out.toString()
    }

    /** 原始 HTML 兜底字段：去掉脚本、外部样式和图片，避免卡片里出现裂图。 */
    private fun cleanRaw(html: String): String {
        var raw = SCRIPT_STYLE.replace(html, "")
        raw = LINK_TAG.replace(raw, "")
        raw = IMG_TAG.replace(raw, "")
        return raw.trim()
    }

    /** 从词条里猜音标：第一个含国际音标字符的斜杠/方括号片段。 */
    private fun phoneticOf(html: String): String {
        val text = htmlToText(html)
        for (regex in PHONETIC_REGEXES) {
            regex.findAll(text).forEach { match ->
                val body = match.groupValues[1].trim()
                if (body.any { it in IPA_CHARS }) return body
            }
        }
        return ""
    }

    fun detectLang(text: String): String = when {
        KANA.containsMatchIn(text) -> "ja"
        HANGUL.containsMatchIn(text) -> "ko"
        HAN.containsMatchIn(text) -> "zh"
        else -> "en"
    }

    private const val IPA_CHARS = "ːˈˌəɜɔæʌθðʃʒŋɡɪʊ"

    private val PHONETIC_REGEXES = listOf(
        Regex("/([^/\\n]{1,40})/"),
        Regex("\\[([^\\]\\n]{1,40})\\]")
    )
    private val LINK_TAG = Regex("(?i)<link\\b[^>]*>")
    private val HREF_ATTR = Regex("(?i)href\\s*=\\s*[\"']([^\"']+)[\"']")

    private val IMG_TAG = Regex("(?i)<img\\b[^>]*>")
    private val KANA = Regex("[\\u3040-\\u30ff]")
    private val HANGUL = Regex("[\\uac00-\\ud7af]")
    private val HAN = Regex("[\\u4e00-\\u9fff]")
}
