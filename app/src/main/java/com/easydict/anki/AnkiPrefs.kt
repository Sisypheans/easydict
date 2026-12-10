package com.easydict.anki

import android.content.Context

/** Anki 相关配置：目标牌组与标签。 */
object AnkiPrefs {

    private const val FILE = "anki"
    private const val KEY_DECK = "deck"
    private const val KEY_TAGS = "tags"
    private const val KEY_TEMPLATE_ID = "template_note_type_id"
    private const val KEY_TEMPLATE_HASH = "template_hash"
    private const val KEY_STYLE_PHONETIC = "style_show_phonetic"
    private const val KEY_STYLE_SENTENCE = "style_front_sentence"
    private const val KEY_STYLE_FRONT_AUDIO = "style_front_audio"
    private const val KEY_STYLE_FONT_SIZE = "style_font_size"

    const val DEFAULT_DECK = "EasyDict"
    const val DEFAULT_TAGS = "easydict"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun deck(context: Context): String =
        prefs(context).getString(KEY_DECK, DEFAULT_DECK)?.takeIf { it.isNotBlank() } ?: DEFAULT_DECK

    fun setDeck(context: Context, value: String) {
        prefs(context).edit().putString(KEY_DECK, value).apply()
    }

    fun tags(context: Context): String =
        prefs(context).getString(KEY_TAGS, DEFAULT_TAGS).orEmpty()

    fun setTags(context: Context, value: String) {
        prefs(context).edit().putString(KEY_TAGS, value).apply()
    }

    /** Anki 里的卡片类型是否已经是 app 当前这一版模板。 */
    fun templateUpToDate(context: Context, noteTypeId: Long, hash: String): Boolean {
        val prefs = prefs(context)
        return prefs.getLong(KEY_TEMPLATE_ID, -1L) == noteTypeId &&
            prefs.getString(KEY_TEMPLATE_HASH, null) == hash
    }

    fun setTemplateVersion(context: Context, noteTypeId: Long, hash: String) {
        prefs(context).edit()
            .putLong(KEY_TEMPLATE_ID, noteTypeId)
            .putString(KEY_TEMPLATE_HASH, hash)
            .apply()
    }

    /** 卡片样式设置。 */
    fun style(context: Context): AnkiStyle {
        val prefs = prefs(context)
        val size = runCatching {
            AnkiStyle.FontSize.valueOf(prefs.getString(KEY_STYLE_FONT_SIZE, null) ?: "")
        }.getOrDefault(AnkiStyle.FontSize.MEDIUM)
        return AnkiStyle(
            showPhoneticOnFront = prefs.getBoolean(KEY_STYLE_PHONETIC, true),
            showSentenceOnFront = prefs.getBoolean(KEY_STYLE_SENTENCE, false),
            speakOnFront = prefs.getBoolean(KEY_STYLE_FRONT_AUDIO, false),
            fontSize = size
        )
    }

    fun setStyle(context: Context, style: AnkiStyle) {
        prefs(context).edit()
            .putBoolean(KEY_STYLE_PHONETIC, style.showPhoneticOnFront)
            .putBoolean(KEY_STYLE_SENTENCE, style.showSentenceOnFront)
            .putBoolean(KEY_STYLE_FRONT_AUDIO, style.speakOnFront)
            .putString(KEY_STYLE_FONT_SIZE, style.fontSize.name)
            .apply()
    }
}
