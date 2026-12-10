package com.easydict.ui

/**
 * 极简 Markdown → HTML：只覆盖在线翻译输出会用到的那部分语法
 * （标题、加粗、斜体、行内代码、代码块、列表、引用、表格、分隔线、链接）。
 */
object Markdown {

    private const val STYLE = """<style>
        .md-table{width:100%;border-collapse:collapse;margin:8px 0;}
        .md-table th,.md-table td{border:1px solid #E6E9EE;padding:6px 8px;text-align:left;vertical-align:top;}
        .md-table th{background:#F7F8FA;font-weight:600;}
        blockquote{margin:8px 0;padding:6px 12px;border-left:3px solid #E6E9EE;color:#4A5058;}
        code{background:#F2F4F8;border-radius:4px;padding:1px 4px;font-size:0.92em;}
        pre{background:#F7F8FA;border-radius:8px;padding:10px 12px;overflow:auto;}
        pre code{background:none;padding:0;}
        hr{border:none;border-top:1px solid #ECEDF0;margin:14px 0;}
        h4{font-size:17px;font-weight:600;margin:0.6em 0 0.3em;}
        h5,h6{font-size:16px;font-weight:600;margin:0.6em 0 0.3em;}
    </style>"""

    fun toHtml(markdown: String): String {
        val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = StringBuilder(STYLE)
        var index = 0
        var openList: String? = null

        fun closeList() {
            if (openList != null) {
                out.append("</").append(openList).append(">")
                openList = null
            }
        }

        while (index < lines.size) {
            val trimmed = lines[index].trim()

            if (trimmed.startsWith("```")) {
                closeList()
                val code = StringBuilder()
                index++
                while (index < lines.size && !lines[index].trim().startsWith("```")) {
                    code.append(lines[index]).append('\n')
                    index++
                }
                index++
                out.append("<pre><code>")
                    .append(escape(code.toString().trimEnd('\n')))
                    .append("</code></pre>")
                continue
            }

            if (trimmed.isEmpty()) {
                closeList()
                index++
                continue
            }

            if (trimmed == "---" || trimmed == "***" || trimmed == "___") {
                closeList()
                out.append("<hr>")
                index++
                continue
            }

            val heading = HEADING.matchEntire(trimmed)
            if (heading != null) {
                closeList()
                val level = (heading.groupValues[1].length + 1).coerceAtMost(6)
                out.append("<h").append(level).append(">")
                    .append(inline(heading.groupValues[2]))
                    .append("</h").append(level).append(">")
                index++
                continue
            }

            if (trimmed.startsWith("|") && index + 1 < lines.size &&
                TABLE_DIVIDER.matches(lines[index + 1].trim())
            ) {
                closeList()
                out.append("<table class=\"md-table\"><thead><tr>")
                cells(trimmed).forEach { out.append("<th>").append(inline(it)).append("</th>") }
                out.append("</tr></thead><tbody>")
                index += 2
                while (index < lines.size && lines[index].trim().startsWith("|")) {
                    out.append("<tr>")
                    cells(lines[index].trim()).forEach {
                        out.append("<td>").append(inline(it)).append("</td>")
                    }
                    out.append("</tr>")
                    index++
                }
                out.append("</tbody></table>")
                continue
            }

            if (trimmed.startsWith(">")) {
                closeList()
                val quote = StringBuilder()
                while (index < lines.size && lines[index].trim().startsWith(">")) {
                    if (quote.isNotEmpty()) quote.append('\n')
                    quote.append(lines[index].trim().removePrefix(">").trim())
                    index++
                }
                out.append("<blockquote>").append(inline(quote.toString())).append("</blockquote>")
                continue
            }

            val bullet = BULLET.matchEntire(trimmed)
            val ordered = ORDERED.matchEntire(trimmed)
            if (bullet != null || ordered != null) {
                val tag = if (bullet != null) "ul" else "ol"
                if (openList != tag) {
                    closeList()
                    out.append("<").append(tag).append(">")
                    openList = tag
                }
                val content = if (bullet != null) bullet.groupValues[1] else ordered!!.groupValues[1]
                out.append("<li>").append(inline(content)).append("</li>")
                index++
                continue
            }

            closeList()
            val paragraph = StringBuilder()
            while (index < lines.size) {
                val current = lines[index].trim()
                if (current.isEmpty() || isBlockStart(current)) break
                if (paragraph.isNotEmpty()) paragraph.append('\n')
                paragraph.append(current)
                index++
            }
            out.append("<p>").append(inline(paragraph.toString())).append("</p>")
        }

        closeList()
        return out.toString()
    }

    private fun isBlockStart(line: String): Boolean =
        line.startsWith("#") || line.startsWith("|") || line.startsWith(">") ||
            line.startsWith("```") || line == "---" || line == "***" || line == "___" ||
            BULLET.matches(line) || ORDERED.matches(line)

    private fun cells(line: String): List<String> =
        line.trim().trim('|').split('|').map { it.trim() }

    private fun inline(text: String): String {
        var value = escape(text)
        value = BOLD.replace(value) { "<strong>${it.groupValues[1]}</strong>" }
        value = ITALIC.replace(value) { "<em>${it.groupValues[1]}</em>" }
        value = CODE.replace(value) { "<code>${it.groupValues[1]}</code>" }
        value = LINK.replace(value) { "<a href=\"${it.groupValues[2]}\">${it.groupValues[1]}</a>" }
        return value.replace("\n", "<br>")
    }

    private fun escape(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private val HEADING = Regex("^(#{1,6})\\s+(.*)$")
    private val BULLET = Regex("^[-*+]\\s+(.*)$")
    private val ORDERED = Regex("^\\d+[.)]\\s+(.*)$")
    private val TABLE_DIVIDER = Regex("^\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?$")
    private val BOLD = Regex("\\*\\*([^*]+)\\*\\*")
    private val ITALIC = Regex("(?<!\\*)\\*([^*\\n]+)\\*(?!\\*)")
    private val CODE = Regex("`([^`\\n]+)`")
    private val LINK = Regex("\\[([^\\]]+)]\\(([^)\\s]+)\\)")
}
