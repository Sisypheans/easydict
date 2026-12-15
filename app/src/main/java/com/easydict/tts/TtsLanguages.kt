package com.easydict.tts

import android.content.Context
import java.util.Locale

/**
 * 可选发音语言目录。
 *
 * 每个条目就是一个具体语言变体（含英语的美式 / 英式），本地 TTS 与微软在线
 * 都按同一个标签取语音，用户只关心自己启用了哪些语言。
 * 显示名从 Locale 获取，随系统语言自动本地化，不硬编码中文。
 */
object TtsLanguages {

    data class Option(
        val tag: String,
        val voice: String,
        val sample: String
    )

    /** 默认不启用任何语言，由用户在设置里自行添加。 */
    val ALL = listOf(
        Option("en-US", "en-US-AriaNeural", "hello"),
        Option("en-GB", "en-GB-SoniaNeural", "hello"),
        Option("zh-CN", "zh-CN-XiaoxiaoNeural", "你好"),
        Option("zh-TW", "zh-TW-HsiaoChenNeural", "你好"),
        Option("ja-JP", "ja-JP-NanamiNeural", "こんにちは"),
        Option("ko-KR", "ko-KR-SunHiNeural", "안녕하세요"),
        Option("ru-RU", "ru-RU-SvetlanaNeural", "привет"),
        Option("fr-FR", "fr-FR-DeniseNeural", "bonjour"),
        Option("de-DE", "de-DE-KatjaNeural", "hallo"),
        Option("es-ES", "es-ES-ElviraNeural", "hola"),
        Option("it-IT", "it-IT-ElsaNeural", "ciao"),
        Option("pt-BR", "pt-BR-FranciscaNeural", "olá")
    )

    fun option(tag: String): Option? = ALL.firstOrNull { it.tag.equals(tag, ignoreCase = true) }

    /** 按当前应用语言显示语言名（如「英语（美国）」/ "English (United States)"）。 */
    fun label(context: Context, tag: String): String {
        val locale = locale(tag)
        val display = context.resources.configuration.locales[0]
        return locale.getDisplayName(display).ifBlank { tag }
    }

    fun voice(tag: String): String = option(tag)?.voice ?: ALL.first().voice

    fun sample(tag: String): String = option(tag)?.sample ?: "hello"

    fun locale(tag: String): Locale = Locale.forLanguageTag(tag)

    /** 取语言主体（en、zh、ja…），用于把查询词匹配到用户启用的变体。 */
    fun base(tag: String): String = tag.substringBefore('-').lowercase()
}
