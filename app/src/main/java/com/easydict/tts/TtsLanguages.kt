package com.easydict.tts

import java.util.Locale

/**
 * 可选发音语言目录。
 *
 * 每个条目就是一个具体语言变体（含英语的美式 / 英式），本地 TTS 与微软在线
 * 都按同一个标签取语音，用户只关心自己启用了哪些语言。
 */
object TtsLanguages {

    data class Option(
        val tag: String,
        val label: String,
        val voice: String,
        val sample: String
    )

    /** 默认不启用任何语言，由用户在设置里自行添加。 */
    val ALL = listOf(
        Option("en-US", "英语（美式）", "en-US-AriaNeural", "hello"),
        Option("en-GB", "英语（英式）", "en-GB-SoniaNeural", "hello"),
        Option("zh-CN", "中文（普通话）", "zh-CN-XiaoxiaoNeural", "你好"),
        Option("zh-TW", "中文（台湾）", "zh-TW-HsiaoChenNeural", "你好"),
        Option("ja-JP", "日语", "ja-JP-NanamiNeural", "こんにちは"),
        Option("ko-KR", "韩语", "ko-KR-SunHiNeural", "안녕하세요"),
        Option("ru-RU", "俄语", "ru-RU-SvetlanaNeural", "привет"),
        Option("fr-FR", "法语", "fr-FR-DeniseNeural", "bonjour"),
        Option("de-DE", "德语", "de-DE-KatjaNeural", "hallo"),
        Option("es-ES", "西班牙语", "es-ES-ElviraNeural", "hola"),
        Option("it-IT", "意大利语", "it-IT-ElsaNeural", "ciao"),
        Option("pt-BR", "葡萄牙语", "pt-BR-FranciscaNeural", "olá")
    )

    fun option(tag: String): Option? = ALL.firstOrNull { it.tag.equals(tag, ignoreCase = true) }

    fun label(tag: String): String = option(tag)?.label ?: tag

    fun voice(tag: String): String = option(tag)?.voice ?: ALL.first().voice

    fun sample(tag: String): String = option(tag)?.sample ?: "hello"

    fun locale(tag: String): Locale = Locale.forLanguageTag(tag)

    /** 取语言主体（en、zh、ja…），用于把查询词匹配到用户启用的变体。 */
    fun base(tag: String): String = tag.substringBefore('-').lowercase()
}
