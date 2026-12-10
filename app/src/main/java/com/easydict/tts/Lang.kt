package com.easydict.tts

/**
 * 词面语言识别：按 Unicode 区段统计字符得到**候选语言**，再与用户启用的 TTS 语言求交集。
 *
 * 识别不下结论：纯汉字文本无法区分中文与日文（「傷痕」「英雄」），返回 [zh, ja] 两个候选，
 * 由已启用的语言与词典来源提示共同决定；假名、谚文等文字则唯一确定语言。
 * 交集为空时宁可不发音，也不用错误的语音去读。
 */
object Lang {

    /** 返回词面可能对应的语言，按可能性排序。 */
    fun candidates(text: String): List<String> {
        var han = 0
        var kana = 0
        var hangul = 0
        var cyrillic = 0
        var latin = 0
        for (ch in text) {
            when {
                ch in '\u3040'..'\u30FF' -> kana++
                ch in '\uAC00'..'\uD7AF' || ch in '\u1100'..'\u11FF' || ch in '\u3130'..'\u318F' -> hangul++
                ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF' -> han++
                ch in '\u0400'..'\u04FF' -> cyrillic++
                ch.isLetter() -> latin++
            }
        }
        return when {
            kana > 0 -> listOf("ja")
            hangul > 0 -> listOf("ko")
            han > 0 -> listOf("zh", "ja")
            cyrillic > 0 -> listOf("ru")
            latin > 0 -> listOf("en")
            else -> listOf("en")
        }
    }

    /**
     * 从用户启用的语言里选出朗读用的变体。
     *
     * @param dictTitle 命中的词典标题；仅在字形有歧义（如纯汉字）时用于裁决
     * @return 语言标签；启用的语言都读不了该文本时返回 null（不发音）
     */
    fun resolve(text: String, configured: List<String>, dictTitle: String? = null): String? {
        if (configured.isEmpty()) return null
        val enabled = configured.map { TtsLanguages.base(it) }.toSet()
        val possible = candidates(text).filter { it in enabled }
        val base = when {
            possible.size == 1 -> possible[0]
            possible.isEmpty() -> return null
            else -> dictBase(dictTitle)?.takeIf { it in possible } ?: possible.first()
        }
        val matched = configured.filter { TtsLanguages.base(it) == base }
        // 英语存在多个变体时优先美式
        return matched.firstOrNull { it.equals("en-US", ignoreCase = true) } ?: matched.first()
    }

    /** 从词典标题推断语言，用于纯汉字等歧义场景的裁决。 */
    private fun dictBase(title: String?): String? {
        if (title.isNullOrBlank()) return null
        val value = title.lowercase()
        return when {
            JA_HINTS.any { value.contains(it) } -> "ja"
            KO_HINTS.any { value.contains(it) } -> "ko"
            ZH_HINTS.any { value.contains(it) } -> "zh"
            else -> null
        }
    }

    private val JA_HINTS = listOf(
        "日本語", "日语", "和英", "和独", "日日", "日汉", "汉日", "j-j", "j-jp",
        "japanese", "moji", "大辞林", "大辞泉", "广辞苑", "広辞苑"
    )
    private val KO_HINTS = listOf("한국", "韩国", "韓國", "朝鲜", "朝鮮", "korean", "k-k")
    private val ZH_HINTS = listOf(
        "汉语", "漢語", "中文", "国语", "國語", "新华", "新華", "现代汉语", "chinese", "hanyu"
    )
}
