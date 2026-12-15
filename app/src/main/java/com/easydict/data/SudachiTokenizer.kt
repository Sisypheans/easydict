package com.easydict.data

import android.content.Context
import com.worksap.nlp.sudachi.Config
import com.worksap.nlp.sudachi.Dictionary
import com.worksap.nlp.sudachi.Morpheme
import com.worksap.nlp.sudachi.Tokenizer

/**
 * Sudachi 形态素分析器的进程内单例。
 *
 * 词典按当前启用的档位懒加载；切换、更新或删除词典后调用 [release] 释放，
 * 下次使用时重新加载。
 */
object SudachiTokenizer {

    private class Loaded(
        val path: String,
        val dictionary: Dictionary,
        val tokenizer: Tokenizer
    )

    private var loaded: Loaded? = null

    /** 是否已下载并选中了日语词典（是否加载成功由首次分词时验证）。 */
    fun isReady(context: Context): Boolean = SudachiDicts.activeFile(context) != null

    /** 用当前启用的词典分词（SplitMode.B，单词级粒度）；词典未就绪或加载失败返回 null。 */
    fun tokenize(context: Context, text: String): List<Morpheme>? {
        val tokenizer = acquire(context) ?: return null
        return runCatching { tokenizer.tokenize(Tokenizer.SplitMode.B, text) }.getOrNull()
    }

    /**
     * 词形还原的词头候选。
     *
     * 只有单个词（含「用言 + 助动词/接续助词/辅助动词」的活用形）才返回词头，
     * 避免把整句的分词结果当作联想候选。变形还原完全由 Sudachi 的结果提供，
     * 替代原仿 Yomitan 的日语规则表。
     */
    fun lemmas(context: Context, word: String): List<String> {
        val tokens = tokenize(context, word) ?: return emptyList()
        val parts = tokens.filter { it.surface().isNotBlank() }
        if (parts.isEmpty()) return emptyList()
        val original = word.trim()
        val out = LinkedHashSet<String>()
        fun addForms(m: Morpheme) {
            val base = m.dictionaryForm()
            val normalized = m.normalizedForm()
            if (base.isNotBlank() && base != original) out.add(base)
            if (normalized.isNotBlank() && normalized != original && normalized != base) {
                out.add(normalized)
            }
        }
        if (parts.size == 1) {
            addForms(parts[0])
            return out.toList()
        }
        // 多词素：只接受「一个活用词 + 助动词 / 接续助词 / 非自立辅助词」的词形，如 食べて、食べている、巻き込まれたらしい。
        if (parts.size > 5) return emptyList()
        val firstPos = parts[0].partOfSpeech()
        val inflectable = firstPos.getOrNull(0) in setOf("動詞", "形容詞", "形状詞")
        if (!inflectable) return emptyList()
        for (index in 1 until parts.size) {
            val pos = parts[index].partOfSpeech()
            val head = pos.getOrNull(0).orEmpty()
            val sub = pos.getOrNull(1).orEmpty()
            val suffix = head == "助動詞" ||
                (head == "助詞" && sub == "接続助詞") ||
                (head == "動詞" && sub == "非自立可能") ||
                (head == "形容詞" && sub == "非自立可能")
            if (!suffix) return emptyList()
        }
        addForms(parts[0])
        return out.toList()
    }

    /** 释放已加载的词典（切换、更新或删除词典后调用）。 */
    fun release() {
        synchronized(this) {
            val current = loaded
            loaded = null
            runCatching { current?.dictionary?.close() }
        }
    }

    @Synchronized
    private fun acquire(context: Context): Tokenizer? {
        val file = SudachiDicts.activeFile(context) ?: return null
        val path = file.absolutePath
        loaded?.let {
            if (it.path == path) return it.tokenizer
            release()
        }
        if (!file.isFile) return null
        return try {
            val config = Config.defaultConfig().systemDictionary(file.toPath())
            val dictionary = Dictionary.load(config)
            val tokenizer = dictionary.tokenizer()
            loaded = Loaded(path, dictionary, tokenizer)
            tokenizer
        } catch (e: Throwable) {
            null
        }
    }
}
