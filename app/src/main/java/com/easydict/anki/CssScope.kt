package com.easydict.anki

/** 把词典自带的 CSS 限定在卡片内的 .ed-dict 作用域里，避免污染卡片其余部分。 */
internal object CssScope {

    private const val ROOT = ".ed-dict"

    private val COMMENT = Regex("(?s)/\\*.*?\\*/")
    private val NESTED = listOf("@media", "@supports", "@document", "@layer", "@container")
    private val ROOT_SELECTORS = setOf("html", "body", ":root")

    fun apply(css: String, root: String = ROOT): String =
        scope(COMMENT.replace(css, ""), root).trim()

    private fun scope(css: String, root: String): String {
        val out = StringBuilder()
        var index = 0
        while (index < css.length) {
            val brace = css.indexOf('{', index)
            if (brace < 0) {
                out.append(css, index, css.length)
                break
            }
            val end = matchBrace(css, brace)
            if (end < 0) {
                out.append(css, index, css.length)
                break
            }
            val prelude = css.substring(index, brace).trim()
            val body = css.substring(brace + 1, end)
            when {
                NESTED.any { prelude.startsWith(it, ignoreCase = true) } ->
                    out.append(prelude).append('{').append(scope(body, root)).append('}')
                prelude.startsWith("@") ->
                    out.append(prelude).append('{').append(body).append('}')
                prelude.isEmpty() -> out.append('{').append(body).append('}')
                else -> out.append(selector(prelude, root)).append('{').append(body).append('}')
            }
            index = end + 1
        }
        return out.toString()
    }

    private fun selector(prelude: String, root: String): String =
        prelude.split(',').joinToString(",") { part ->
            val sel = part.trim()
            when {
                sel.isEmpty() -> sel
                sel.startsWith(root) -> sel
                ROOT_SELECTORS.contains(sel.lowercase()) -> root
                else -> {
                    val first = sel.substringBefore(' ')
                    if (ROOT_SELECTORS.contains(first.lowercase())) {
                        root + sel.substring(first.length)
                    } else {
                        "$root $sel"
                    }
                }
            }
        }

    private fun matchBrace(css: String, open: Int): Int {
        var depth = 0
        var index = open
        while (index < css.length) {
            when (css[index]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return index
                }
            }
            index++
        }
        return -1
    }
}
