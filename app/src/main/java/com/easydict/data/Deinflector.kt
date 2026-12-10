package com.easydict.data

import android.content.Context
import android.icu.text.BreakIterator
import org.json.JSONObject
import java.util.Locale

/**
 * 词形还原与句子分词。
 *
 * 规则表直接来自 Yomitan（GPL-3.0）的 MultiLanguageTransformer：
 * assets/deinflect_ja.json / deinflect_en.json 从
 * ext/js/language/ja/japanese-transforms.js 与 en/english-transforms.js 导出，
 * 条件位与广度优先转换逻辑保持一致，不再手写词形规则。
 */
object Deinflector {

    private const val TYPE_SUFFIX = 0
    private const val TYPE_PREFIX = 1
    private const val TYPE_WHOLE = 2

    private val LATIN_WORD = Regex("[A-Za-z][A-Za-z'’-]*")
    private val cache = HashMap<String, InflectionRules>()

    /** 从整句里切出单词，用于句子分词。 */
    fun words(sentence: String): List<String> =
        if (sentence.any { it.isCjk() }) cjkWords(sentence)
        else LATIN_WORD.findAll(sentence).map { it.value }.toList()

    /** 按可信度返回可能的原型，原词本身不会包含在内。 */
    fun lemmas(context: Context, word: String): List<String> {
        val w = word.trim()
        if (w.isEmpty()) return emptyList()
        val lang = when {
            w.any { it.isKana() } -> "ja"
            w.all { it in 'a'..'z' || it in 'A'..'Z' || it == '\'' || it == '-' } -> "en"
            else -> return emptyList()
        }
        return descriptor(context, lang).transform(w)
    }

    /** 取最可信的原型；没有规则命中时返回原词。 */
    fun baseForm(context: Context, word: String): String =
        lemmas(context, word).firstOrNull() ?: word

    // ---------------- 分词 ----------------

    private fun cjkWords(sentence: String): List<String> {
        val locale = when {
            sentence.any { it.isKana() } -> Locale.JAPANESE
            sentence.any { it in '\uAC00'..'\uD7AF' } -> Locale.KOREAN
            else -> Locale.CHINESE
        }
        val iterator = BreakIterator.getWordInstance(locale)
        iterator.setText(sentence)
        val out = ArrayList<String>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val piece = sentence.substring(start, end).trim()
            if (piece.isNotEmpty() && piece.any { it.isLetter() } && !piece.isSingleHiragana()) {
                out.add(piece)
            }
            start = end
            end = iterator.next()
        }
        return out
    }

    // ---------------- Yomitan 规则引擎 ----------------

    internal fun rules(context: Context, lang: String): InflectionRules = descriptor(context, lang)

    private fun descriptor(context: Context, lang: String): InflectionRules = synchronized(cache) {
        cache.getOrPut(lang) {
            val json = context.assets.open("deinflect_$lang.json")
                .bufferedReader()
                .use { it.readText() }
            InflectionRules(json)
        }
    }

internal data class Transformation(val text: String, val depth: Int)

internal class InflectionRules(raw: String) {

        private class Rule(
            val type: Int,
            val inflected: String,
            val deinflected: String,
            val conditionsIn: Long,
            val conditionsOut: Long
        ) {
            fun matches(text: String): Boolean = when (type) {
                TYPE_SUFFIX -> text.length >= inflected.length && text.endsWith(inflected)
                TYPE_PREFIX -> text.startsWith(inflected)
                else -> text == inflected
            }

            fun deinflect(text: String): String = when (type) {
                TYPE_SUFFIX -> text.dropLast(inflected.length) + deinflected
                TYPE_PREFIX -> deinflected + text.substring(inflected.length)
                else -> deinflected
            }
        }

        private class State(val text: String, val conditions: Long, val depth: Int)

        private val transforms: List<List<Rule>>

        init {
            val json = JSONObject(raw)
            val conditionsJson = json.getJSONObject("conditions")
            val flags = HashMap<String, Long>()
            var nextFlag = 0
            var pending = conditionsJson.keys().asSequence().toMutableList()
            while (pending.isNotEmpty()) {
                val next = ArrayList<String>()
                for (key in pending) {
                    val condition = conditionsJson.getJSONObject(key)
                    val subConditions = condition.optJSONArray("subConditions")
                    if (subConditions == null) {
                        flags[key] = 1L shl nextFlag
                        nextFlag++
                    } else {
                        var value = 0L
                        var ready = true
                        for (i in 0 until subConditions.length()) {
                            val flag = flags[subConditions.getString(i)]
                            if (flag == null) {
                                ready = false
                                break
                            }
                            value = value or flag
                        }
                        if (ready) flags[key] = value else next.add(key)
                    }
                }
                check(next.size != pending.size) { "Invalid condition hierarchy in deinflection rules" }
                pending = next
            }

            val transformsJson = json.getJSONArray("transforms")
            transforms = (0 until transformsJson.length()).map { index ->
                val rulesJson = transformsJson.getJSONObject(index).getJSONArray("rules")
                (0 until rulesJson.length()).map { ruleIndex ->
                    val rule = rulesJson.getJSONObject(ruleIndex)
                    val type = when (rule.getString("type")) {
                        "suffix" -> TYPE_SUFFIX
                        "prefix" -> TYPE_PREFIX
                        else -> TYPE_WHOLE
                    }
                    Rule(
                        type = type,
                        inflected = rule.getString("inflected"),
                        deinflected = rule.optString("deinflected", ""),
                        conditionsIn = flagsOf(flags, rule.getJSONArray("conditionsIn")),
                        conditionsOut = flagsOf(flags, rule.getJSONArray("conditionsOut"))
                    )
                }
            }
        }

        fun transform(word: String): List<String> = transformCandidates(word).map { it.text }

        fun transformCandidates(word: String): List<Transformation> {
            val out = LinkedHashMap<String, Transformation>()
            val queue = ArrayDeque<State>()
            val visited = HashSet<String>()
            queue.add(State(word, 0L, 0))
            visited.add(key(word, 0L))
            var created = 0
            while (queue.isNotEmpty() && created < 256) {
                val state = queue.removeFirst()
                for (rules in transforms) {
                    for (rule in rules) {
                        if (!conditionsMatch(state.conditions, rule.conditionsIn)) continue
                        if (!rule.matches(state.text)) continue
                        val next = rule.deinflect(state.text)
                        if (next.isEmpty() || next.length > 64) continue
                        if (!visited.add(key(next, rule.conditionsOut))) continue
                        val depth = state.depth + 1
                        if (next != word) {
                            out.putIfAbsent(next, Transformation(next, depth))
                        }
                        queue.add(State(next, rule.conditionsOut, depth))
                        created++
                    }
                }
            }
            return out.values.toList()
        }

        private fun conditionsMatch(current: Long, next: Long): Boolean =
            current == 0L || (current and next) != 0L

        private fun key(text: String, conditions: Long): String = "$text|$conditions"

        private fun flagsOf(flags: Map<String, Long>, conditions: org.json.JSONArray): Long {
            var value = 0L
            for (i in 0 until conditions.length()) {
                value = value or (flags[conditions.getString(i)] ?: 0L)
            }
            return value
        }
    }

    private fun String.isSingleHiragana(): Boolean =
        length == 1 && this[0] in '\u3040'..'\u309F'

    private fun Char.isKana(): Boolean = this in '\u3040'..'\u30FF'

    private fun Char.isCjk(): Boolean =
        this in '\u3040'..'\u30FF' || this in '\u4E00'..'\u9FFF' || this in '\uAC00'..'\uD7AF'
}
