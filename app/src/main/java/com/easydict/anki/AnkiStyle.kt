package com.easydict.anki

/**
 * 用户在 Anki 设置页调整的卡片样式。
 *
 * 模板本体仍然来自 assets/EasyDict.apkg，这里只在其上做开关与字号变换，
 * 变换结果会算出新的指纹，由 [AnkiDroidClient.syncLayout] 同步到 Anki。
 */
data class AnkiStyle(
    val showPhoneticOnFront: Boolean = true,
    val showSentenceOnFront: Boolean = false,
    val speakOnFront: Boolean = false,
    val fontSize: FontSize = FontSize.MEDIUM
) {

    enum class FontSize { SMALL, MEDIUM, LARGE }

    internal fun apply(template: AnkiTemplate.Template): AnkiTemplate.Template {
        var qfmt = template.qfmt
        if (!showPhoneticOnFront) qfmt = qfmt.replace(FRONT_PHONETIC, "")
        if (showSentenceOnFront) qfmt = qfmt.replace("</main>", "$FRONT_SENTENCE\n</main>")
        if (speakOnFront) qfmt = qfmt.replace("</main>", "$FRONT_AUDIO\n</main>")

        val css = template.css + "\n" + FONT_SIZE_CSS.getValue(fontSize) + FRONT_AUDIO_CSS
        return AnkiTemplate.Template(qfmt, template.afmt, css)
    }

    private companion object {
        const val FRONT_PHONETIC =
            "{{#Phonetic}}<div class=\"front-phonetic\">{{Phonetic}}</div>{{/Phonetic}}"
        const val FRONT_AUDIO = "<div class=\"front-audio\">{{Audio}}</div>"
        const val FRONT_SENTENCE = "{{#Context}}<div class=\"front-sentence\">{{Context}}</div>{{/Context}}"

        val FONT_SIZE_CSS = mapOf(
            FontSize.SMALL to ":root { --pc-main-def-size: 18px; --mobile-main-def-size: 15px; }",
            FontSize.MEDIUM to "",
            FontSize.LARGE to ":root { --pc-main-def-size: 23px; --mobile-main-def-size: 18px; }"
        )

        const val FRONT_AUDIO_CSS = "\n.front-audio { font-size: 0; margin-top: 8px; }"
    }
}
