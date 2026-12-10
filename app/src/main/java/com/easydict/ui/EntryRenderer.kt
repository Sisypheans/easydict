package com.easydict.ui

import com.easydict.data.LookupResult

object EntryRenderer {

    private const val CSS = """
        html,body{margin:0;padding:0;background:#ffffff;}
        body{padding:14px 16px 30px;font-family:-apple-system,"Noto Sans SC","PingFang SC","Helvetica Neue",sans-serif;
        font-size:16px;line-height:1.65;color:#111114;word-wrap:break-word;overflow-wrap:break-word;
        -webkit-text-size-adjust:100%;-webkit-tap-highlight-color:transparent;}
        a{color:#3478F6;text-decoration:none;}
        h1{font-size:24px;font-weight:600;margin:0.2em 0;}
        h2{font-size:21px;font-weight:600;margin:0.2em 0;}
        h3{font-size:18px;font-weight:600;margin:0.2em 0;}
        p{margin:0.5em 0;}
        img{max-width:100%;height:auto;}
        table{max-width:100%;border-collapse:collapse;}
        td,th{padding:2px 6px;}
        .dictname{font-size:12px;color:#8A8F98;margin:18px 0 6px;padding-top:12px;
        border-top:1px solid #ECEDF0;}
        .dictname:first-child{margin-top:0;padding-top:0;border-top:none;}
        .edc-section{margin:0 0 4px;}
        .edc-head{display:flex;align-items:center;justify-content:flex-start;
        margin:10px -16px 10px;padding:12px 16px;background:#F2F4F8;
        border-top:1px solid #E6E9EE;border-bottom:1px solid #E6E9EE;
        font-size:14px;color:#4A5058;cursor:pointer;user-select:none;-webkit-user-select:none;
        -webkit-tap-highlight-color:transparent;}
        .edc-section:first-child .edc-head{margin-top:0;border-top:none;}
        .edc-title{overflow:hidden;text-overflow:ellipsis;white-space:nowrap;
        flex:0 1 auto;min-width:0;}
        .edc-add{flex:none;width:22px;height:22px;margin:0 0 0 5px;border-radius:11px;
        line-height:21px;text-align:center;font-size:17px;color:#3478F6;
        border:1px solid #B9CBE8;background:#fff;-webkit-tap-highlight-color:transparent;}
        .edc-chev{width:10px;height:10px;flex:none;margin:-5px 4px 0 auto;
        border-right:2.2px solid #7A828E;border-bottom:2.2px solid #7A828E;
        transform:rotate(45deg);transition:transform .2s ease,margin-top .2s ease;}
        .edc-section.edc-collapsed .edc-chev{transform:rotate(-45deg);margin-top:0;}
        .edc-section.edc-collapsed .edc-body{display:none;}
        .edc-body{padding-top:10px;overflow:hidden;}
        ul,ol{padding-left:1.25em;}
        pre{white-space:pre-wrap;word-wrap:break-word;font-family:inherit;}
        @media (prefers-color-scheme: dark){
            html,body{background:#101114;color:#E7E8EA;}
            a{color:#6FA0FF;}
            .dictname{color:#9AA0A9;border-top-color:#26282D;}
            .edc-head{background:#1B1D21;border-color:#26282D;color:#C6C9CE;}
            .edc-add{background:#101114;border-color:#3B4B66;color:#6FA0FF;}
            .edc-chev{border-color:#9AA0A9;}
        }
    """

    fun buildHtml(
        results: List<LookupResult>,
        cssProvider: ((dictId: String, href: String) -> String?)? = null,
        scriptProvider: ((dictId: String, href: String) -> String?)? = null,
        showAnkiButton: Boolean = false
    ): String {
        if (results.isEmpty()) return ""
        val body = StringBuilder()
        val styles = StringBuilder()
        val loadedStyles = HashSet<String>()
        results.forEachIndexed { index, result ->
            // 每个词典一个可折叠区块，标题栏点击展开 / 收起
            body.append("<div class=\"edc-section\">")
            body.append("<div class=\"edc-head\" onclick=\"edcToggle(this)\">")
            body.append("<span class=\"edc-title\">")
            body.append(escapeHtml(result.dictTitle))
            body.append("</span>")
            if (showAnkiButton) {
                body.append("<span class=\"edc-add\" onclick=\"event.stopPropagation();")
                body.append("if(window.EasyDictAnki)EasyDictAnki.edAnki('")
                body.append(index)
                body.append("')\">+</span>")
            }
            body.append("<span class=\"edc-chev\"></span></div>")
            body.append("<div class=\"edc-body\">")
            result.entries.forEach { entry ->
                body.append(
                    cleanContent(
                        entry.html, result.format, result.dictId,
                        cssProvider, scriptProvider, styles, loadedStyles
                    )
                )
            }
            body.append("</div></div>")
        }
        return buildString {
            append("<!doctype html><html><head><meta charset=\"utf-8\">")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
            append(styles)
            append("<style>").append(CSS).append("</style></head><body>")
            append(body)
            append("<script>function edcToggle(h){h.parentNode.classList.toggle('edc-collapsed');}</script>")
            append("</body></html>")
        }
    }

    fun sanitizeSelection(raw: CharSequence?): String {
        val text = raw?.toString()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        if (text.isEmpty()) return ""
        return text.trim { it.isWhitespace() || it in "“”\"'‘’()（）[]【】<>《》.,;:!?，。；：！？、" }
    }

    private fun cleanContent(
        html: String,
        format: String,
        dictId: String,
        cssProvider: ((String, String) -> String?)?,
        scriptProvider: ((String, String) -> String?)?,
        styles: StringBuilder,
        loadedStyles: MutableSet<String>
    ): String {
        if (format.equals("Text", ignoreCase = true)) {
            return "<pre>" + escapeHtml(html) + "</pre>"
        }
        // 词库里的空命名锚点不显示内容，却会占出一行高度；触摸后还会被 a:hover 画出蓝色下划线，直接移除
        var content = EMPTY_ANCHOR.replace(html, "")
        // 外链脚本替换为内联脚本，保持原来的执行顺序；词库自带的交互逻辑依赖它
        content = SCRIPT_TAG.replace(content) { match ->
            val attrs = match.groupValues[1]
            if (!attrs.contains("src", ignoreCase = true)) return@replace match.value
            val src = attrValue(SRC_ATTR, attrs) ?: return@replace ""
            val js = scriptProvider?.invoke(dictId, src) ?: return@replace ""
            "<script>" + js + "</script>"
        }
        content = LINK_TAG.replace(content) { match ->
            val tag = match.value
            if (!tag.contains("stylesheet", ignoreCase = true)) return@replace ""
            val href = attrValue(HREF_ATTR, tag) ?: return@replace ""
            val key = "$dictId|$href"
            if (loadedStyles.add(key)) {
                val css = cssProvider?.invoke(dictId, href)
                if (!css.isNullOrBlank()) {
                    styles.append("<style>").append(rewriteResources(css, dictId)).append("</style>")
                }
            }
            ""
        }
        return rewriteResources(content, dictId)
    }

    /** 从属性正则的匹配结果中取出引号内的值（兼容双引号和单引号）。 */
    private fun attrValue(regex: Regex, source: String): String? {
        val match = regex.find(source) ?: return null
        return if (match.groupValues[2].isNotEmpty() || match.groupValues[1].startsWith("\"")) {
            match.groupValues[2]
        } else {
            match.groupValues[3]
        }
    }

    /** 把 mdd 里的图片/音频地址改写成可被 WebView 拦截的绝对地址。 */
    private fun rewriteResources(html: String, dictId: String): String {
        if (dictId.isEmpty()) return html
        val withAttrs = RESOURCE_ATTR.replace(html) { match ->
            val attr = match.groupValues[1]
            val quoted = match.groupValues[2]
            val quote = quoted[0]
            val value = quoted.substring(1, quoted.length - 1)
            val resolved = resolveResource(dictId, value) ?: return@replace match.value
            "$attr=$quote$resolved$quote"
        }
        return CSS_URL.replace(withAttrs) { match ->
            val quote = match.groupValues[1]
            val value = match.groupValues[2]
            val resolved = resolveResource(dictId, value) ?: return@replace match.value
            "url($quote$resolved$quote)"
        }
    }

    private fun resolveResource(dictId: String, raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val lower = value.lowercase()
        // 部分词库用 file:/// 前缀引用 mdd 内的资源
        if (lower.startsWith("file://")) {
            val path = value.substring(7).trimStart('/', '\\')
            return if (path.isEmpty()) null else DictResources.resourceUrl(dictId, path)
        }
        if (lower.startsWith("#") || lower.startsWith("data:") || lower.startsWith("javascript:") ||
            lower.startsWith("about:") || lower.startsWith("entry://") || lower.startsWith("sound://") ||
            lower.contains("://")
        ) {
            return null
        }
        val path = value.trimStart('/', '\\')
        if (path.isEmpty()) return null
        return DictResources.resourceUrl(dictId, path)
    }

    private fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private val LINK_TAG = Regex("""<link\b[^>]*>""", RegexOption.IGNORE_CASE)

    /** 匹配没有任何可见内容的命名锚点，如 <a name="xxx"></a>。 */
    private val EMPTY_ANCHOR = Regex(
        """<a\b[^>]*\bname\s*=\s*("[^"]*"|'[^']*')[^>]*>\s*</a>""",
        RegexOption.IGNORE_CASE
    )

    private val SCRIPT_TAG = Regex(
        """<script\b([^>]*)>([\s\S]*?)</script\s*>""",
        RegexOption.IGNORE_CASE
    )

    private val SRC_ATTR = Regex(
        """\bsrc\s*=\s*("([^"]*)"|'([^']*)')""",
        RegexOption.IGNORE_CASE
    )

    private val HREF_ATTR = Regex(
        """\bhref\s*=\s*("([^"]*)"|'([^']*)')""",
        RegexOption.IGNORE_CASE
    )

    private val RESOURCE_ATTR = Regex(
        """(src|href|poster)\s*=\s*("[^"]*"|'[^']*')""",
        RegexOption.IGNORE_CASE
    )

    private val CSS_URL = Regex(
        """url\(\s*(['"]?)([^)'"]*)\1\s*\)""",
        RegexOption.IGNORE_CASE
    )
}
