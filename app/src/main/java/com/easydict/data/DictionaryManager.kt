package com.easydict.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import com.easydict.R
import io.github.eb4j.mdict.MDictDictionary
import java.io.File

/**
 * 词库条目。
 *
 * 词库、资源库、样式和脚本都以外部文件的持久化 URI 引用，应用内部只保留解析后的索引缓存，
 * 不再把词典内容复制到应用目录。
 */
data class DictItem(
    val id: String,
    val uri: String,
    val name: String,
    val title: String,
    val enabled: Boolean,
    val sizeBytes: Long,
    val hasResources: Boolean = false
) {
    val baseName: String get() = name.substringBeforeLast('.')
    val isResource: Boolean get() = name.endsWith(".mdd", ignoreCase = true)
    val isStylesheet: Boolean get() = name.endsWith(".css", ignoreCase = true)
    val isScript: Boolean get() = name.endsWith(".js", ignoreCase = true)
}

data class LookupEntry(val key: String, val html: String)

data class QueryMatch(
    val word: String,
    val surface: String,
    val candidates: List<String>
)

data class SentencePick(val word: String, val surface: String, val found: Boolean = true)

/** 词典详情：能解析到的元信息。 */
data class DictStats(
    val title: String,
    val name: String,
    val format: String,
    val entryCount: Int,
    val sizeBytes: Long,
    val resourceCount: Int,
    val enabled: Boolean,
    val uri: String
)

data class LookupResult(
    val dictId: String,
    val dictTitle: String,
    val entries: List<LookupEntry>,
    val format: String
) {
    val primaryKey: String get() = entries.firstOrNull()?.key ?: ""
}

/**
 * 多词库管理：负责导入、启停、查词与联想。
 *
 * MDX 解析使用成熟的 mdict4j（GPL-3.0，https://codeberg.org/miurahr/mdict4j），
 * 这里只做 Android 侧的文件引用管理、大小写兼容与多词库合并。
 */
class DictionaryManager private constructor(context: Context) {

    companion object {
        private const val ORDER_KEY = "dictionary_order"
        private const val DOCS_KEY = "dict_documents"
        private const val READY_KEY = "dict_documents_ready"
        private const val MAX_MDD_PARTS = 32

        private val MDD_PART = Regex("^.+\\.\\d+\\.mdd$", RegexOption.IGNORE_CASE)

        @Volatile
        private var instance: DictionaryManager? = null

        fun get(context: Context): DictionaryManager =
            instance ?: synchronized(this) {
                instance ?: DictionaryManager(context.applicationContext).also { instance = it }
            }
    }

    private val appContext = context.applicationContext
    private val resolver = context.contentResolver
    /** 旧版本会把词库复制到该目录，现在只用于把历史文件登记为本地引用。 */
    private val legacyDir = File(context.filesDir, "dicts")
    /** 索引缓存目录：只保存解析后的索引，不含词典内容。 */
    private val cacheDir = File(legacyDir, "cache").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("easydict_dicts", Context.MODE_PRIVATE)
    private val openDictionaries = HashMap<String, MDictDictionary>()

    /** 每个词库/资源库一把锁，保证只解析一次，同时允许不同词库并行解析。 */
    private val loadLocks = HashMap<String, Any>()

    /** MDD 资源库缓存，key 为条目 id。 */
    private val openResources = HashMap<String, MDictDictionary>()

    /** 外部文件描述符，词典存活期间必须保持打开。 */
    private val openDescriptors = HashMap<String, ParcelFileDescriptor>()

    /** 外部样式/脚本的内容缓存，避免每次渲染都读文件。 */
    private val textCache = HashMap<String, String>()

    /** 词库、资源或样式发生变化时递增，界面据此刷新当前词条。 */
    @Volatile
    var revision: Int = 0
        private set

    /** 词库列表缓存，避免每次按键都扫描文件。 */
    private var cachedItems: List<DictItem>? = null

    /** 全部登记文件（词库、资源库、样式、脚本）的缓存。 */
    private var cachedDocuments: List<DictItem>? = null

    /** 登记项：条目 id、原始文件名与持久化 URI。 */
    private data class StoredDoc(val id: String, val name: String, val uri: String)

    /** 查询结果缓存（包含 revision，词库变化后自然失效）。 */
    private val resultCache = object : LinkedHashMap<String, List<LookupResult>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<LookupResult>>) =
            size > 24
    }

    /** 输入联想缓存，减少重复前缀的 trie 遍历。 */
    private val suggestCache = object : LinkedHashMap<String, List<String>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>) =
            size > 64
    }

    /** 已确认查不到的纯假名，避免重复触发全库读音兜底。 */
    private val readingMisses = HashSet<String>()

    private fun invalidate() {
        revision++
        cachedItems = null
        cachedDocuments = null
        resultCache.clear()
        suggestCache.clear()
        synchronized(this) {
            readingMisses.clear()
            textCache.clear()
        }
    }

    @Synchronized
    fun list(): List<DictItem> {
        cachedItems?.let { return it }
        val docs = documents()
        // 用户拖动排序后的顺序；没有记录过的词库排在最后
        val order = prefs.getString(ORDER_KEY, null)
            ?.split('\n')
            ?.filter { it.isNotBlank() }
            ?.withIndex()
            ?.associate { it.value to it.index }
            ?: emptyMap()
        val result = docs
            .filterNot { it.isResource || it.isStylesheet || it.isScript }
            .sortedWith(
                compareBy<DictItem> { order[it.id] ?: Int.MAX_VALUE }
                    .thenBy { it.name.lowercase() }
            )
            .map { it.copy(hasResources = mddParts(it.id, docs).isNotEmpty()) }
        cachedItems = result
        return result
    }

    /** 保存词库顺序；该顺序同时决定多词库查询结果的合并顺序。 */
    @Synchronized
    fun saveOrder(ids: List<String>) {
        prefs.edit().putString(ORDER_KEY, ids.joinToString("\n")).apply()
        invalidate()
    }

    fun hasEnabledDictionary(): Boolean = list().any { it.enabled }

    /** 读取词典详情；词典打不开时返回 null。 */
    fun stats(item: DictItem): DictStats? {
        val dict = open(item) ?: return null
        return DictStats(
            title = dict.title?.takeIf { it.isNotBlank() } ?: item.title,
            name = item.name,
            format = dict.format ?: "",
            entryCount = dict.entryCount,
            sizeBytes = item.sizeBytes,
            resourceCount = mddParts(item.id).size,
            enabled = item.enabled,
            uri = item.uri
        )
    }

    /**
     * 后台预热已启用词库的索引。
     * 每个词库单独解析，最多 3 个并行，避免串行累加等待。
     */
    fun warmUp() {
        val items = list().filter { it.enabled }
        items.chunked(2).forEach { chunk ->
            Thread({
                for (item in chunk) {
                    runCatching { open(item) }
                    // 资源库索引也预热，避免首屏图片/发音等好几秒才出现
                    mddParts(item.id).forEach { runCatching { openResource(it) } }
                }
            }, "easydict-warmup").start()
        }
    }

    @Synchronized
    fun setEnabled(id: String, enabled: Boolean) {
        prefs.edit().putBoolean(enabledKey(id), enabled).apply()
        invalidate()
    }

    /**
     * 从外部文件导入（引用）一个词库/资源库/样式/脚本。
     *
     * 文件保存在原位置，只登记持久化 URI 并校验能否解析。
     * 解析可能耗时，因此不在类锁内执行，避免阻塞界面读取词库列表。
     *
     * @return 登记后使用的条目 id（通常就是文件名）
     */
    fun importDocument(uri: Uri): String {
        val name = displayName(uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "dictionary"
        val storedUri = uri.toString()
        val docs = synchronized(this) { readDocuments() }
        val existingId = docs.firstOrNull { it.uri == storedUri }?.id
        val id = existingId ?: uniqueId(name, docs.map { it.id }.toSet())
        val item = DictItem(
            id = id,
            uri = storedUri,
            name = name,
            title = prefs.getString(titleKey(id), null) ?: name.substringBeforeLast('.'),
            enabled = prefs.getBoolean(enabledKey(id), true),
            sizeBytes = querySize(uri)
        )

        // 先验证文件确实可用，失败时不要留下无效登记
        try {
            when {
                item.isStylesheet || item.isScript -> {
                    requireNotNull(readBytes(item)) { appContext.getString(R.string.dict_error_read, name) }
                }
                item.isResource -> {
                    if (openResource(item) == null) {
                        throw IllegalStateException(appContext.getString(R.string.dict_error_resource, name))
                    }
                }
                else -> loadDictionary(item).let {
                    synchronized(this) { openDictionaries[id] = it }
                    prefs.edit().putString(titleKey(id), displayTitle(it.title, name)).apply()
                }
            }
        } catch (e: Throwable) {
            Log.e("EasyDict", "import $name failed", e)
            throw IllegalStateException(describeFailure(e, name), e)
        }
        persistPermission(uri)

        synchronized(this) {
            val record = StoredDoc(id, name, storedUri)
            val current = readDocuments()
            val updated = if (existingId == null) {
                current + record
            } else {
                current.map { if (it.id == existingId) record else it }
            }
            writeDocuments(updated)
            prefs.edit().putLong(sizeKey(id), item.sizeBytes).apply()
            invalidate()
        }
        return id
    }

    /**
     * 从词库列表移除条目：只删除引用与索引缓存，原文件保持不变。
     */
    @Synchronized
    fun delete(item: DictItem) {
        val removed = HashSet<String>()
        removed.add(item.id)
        openDictionaries.remove(item.id)
        openDescriptors.remove(item.id)
        deleteCache(item.name)
        mddParts(item.id).forEach { part ->
            removed.add(part.id)
            openResources.remove(part.id)
            openDescriptors.remove(part.id)
            deleteCache(part.name)
        }
        releasePermission(item.uri)
        writeDocuments(readDocuments().filterNot { it.id in removed })
        prefs.edit()
            .remove(titleKey(item.id))
            .remove(enabledKey(item.id))
            .remove(sizeKey(item.id))
            .apply()
        // 在线导入保存在应用私有目录的文件，移除条目时一并删除文件
        uploadedFile(item)?.let { file -> runCatching { file.delete() } }
        invalidate()
    }

    /** 是否为在线导入保存在应用私有目录（filesDir/imported）的文件。 */
    fun isUploadedFile(item: DictItem): Boolean = uploadedFile(item) != null

    private fun uploadedFile(item: DictItem): File? {
        val uri = Uri.parse(item.uri)
        if (uri.scheme != "file") return null
        val path = uri.path ?: return null
        return runCatching {
            val file = File(path).canonicalFile
            val dir = File(appContext.filesDir, "imported").canonicalFile
            if (file.parentFile == dir) file else null
        }.getOrNull()
    }

    private fun deleteCache(fileName: String) {
        runCatching { File(cacheDir, "${cacheFileName(fileName)}.idx").delete() }
    }

    /** 索引缓存以源文件名命名，只替换文件系统不允许的字符。 */
    private fun cacheFileName(fileName: String) =
        fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_")

    /**
     * 清除已失效的词典索引缓存：只保留仍登记在列表中的词库/资源库对应的索引。
     * @return 释放的字节数
     */
    @Synchronized
    fun clearStaleCaches(): Long {
        val valid = documents().mapTo(HashSet()) { cacheFileName(it.name) }
        var freed = 0L
        cacheDir.listFiles()?.forEach { file ->
            val base = file.name.removeSuffix(".idx")
            if (base == file.name || base in valid) return@forEach
            freed += file.length()
            runCatching { file.delete() }
        }
        return freed
    }

    /** 读取词条引用的样式：优先登记的本地 .css，其次尝试 MDD 内的资源。 */
    fun stylesheet(dictId: String?, href: String): String? = asset(true, dictId, href)

    /** 读取词条引用的脚本：优先登记的本地 .js，其次尝试 MDD 内的资源。 */
    fun script(dictId: String?, href: String): String? = asset(false, dictId, href)

    private fun asset(stylesheet: Boolean, dictId: String?, href: String): String? {
        val name = href.substringAfterLast('/').substringAfterLast('\\')
            .substringBefore('?').substringBefore('#').trim()
        if (name.isEmpty()) return null
        val local = documents().firstOrNull { doc ->
            doc.name.equals(name, ignoreCase = true) &&
                if (stylesheet) doc.isStylesheet else doc.isScript
        }
        if (local != null) {
            textOf(local)?.let { return it }
        }
        if (dictId.isNullOrBlank()) return null
        val bytes = readResource(dictId, href) ?: readResource(dictId, "/$name") ?: return null
        return runCatching { decodeText(bytes) }.getOrNull()
    }

    private fun textOf(item: DictItem): String? {
        synchronized(this) { textCache[item.uri] }?.let { return it }
        val bytes = readBytes(item) ?: return null
        val text = runCatching { decodeText(bytes) }.getOrNull() ?: return null
        synchronized(this) { textCache[item.uri] = text }
        return text
    }

    /** 读取词库对应的 MDD 资源；先查当前词库，再回退到其它已启用词库。 */
    fun readResource(dictId: String?, path: String): ByteArray? {
        if (path.isBlank()) return null
        if (!dictId.isNullOrBlank()) {
            readFromResource(dictId, path)?.let { return it }
        }
        for (item in list()) {
            if (item.id == dictId) continue
            if (!item.enabled) continue
            readFromResource(item.id, path)?.let { return it }
        }
        return null
    }

    fun lookup(query: String): List<LookupResult> {
        val word = query.trim()
        if (word.isEmpty()) return emptyList()
        val cacheKey = revision.toString() + "|" + word.lowercase()
        synchronized(this) { resultCache[cacheKey] }?.let { return it }
        val result = ArrayList<LookupResult>()
        for (item in list()) {
            if (!item.enabled) continue
            val dict = open(item) ?: continue
            val entries = lookupIn(dict, word)
            if (entries.isNotEmpty()) {
                result.add(
                    LookupResult(
                        dictId = item.id,
                        dictTitle = item.title,
                        entries = entries.take(4),
                        format = dict.format ?: ""
                    )
                )
            }
        }
        synchronized(this) { resultCache[cacheKey] = result }
        return result
    }

    /** 只检查词条索引，不读取/解压正文；供整句扫描大量子串使用。 */
    fun containsWord(query: String): Boolean {
        val word = query.trim()
        if (word.isEmpty()) return false
        for (item in list()) {
            if (!item.enabled) continue
            val dict = open(item) ?: continue
            if (indexEntries(dict, word).isNotEmpty()) return true
        }
        return false
    }

    /**
     * 只做词头精确查询（含大小写、空白等常见变体）。
     * 词典通常为假名与汉字写法各建一个词条；只有少数混合写法词条缺少干净形式，
     * 那种情况由 [resolveQuery] 末尾的读音兜底处理。
     */
    private fun indexEntries(dict: MDictDictionary, word: String): List<Map.Entry<String, Long>> {
        for (variant in keyCandidates(word)) {
            dict.getEntries(variant).takeIf { it.isNotEmpty() }?.let { return it }
        }
        return emptyList()
    }

    /**
     * 纯假名查询的最后兜底：按「词头【读音】」里的读音匹配。
     *
     * 只在精确、变形、前缀联想全部落空时调用一次，不建立也不缓存任何全库索引。
     */
    private fun lookupByReading(word: String): QueryMatch? {
        if (word.isEmpty() || !word.all { it in '\u3040'..'\u30FF' }) return null
        synchronized(this) { if (word in readingMisses) return null }
        for (item in list()) {
            if (!item.enabled) continue
            val dict = open(item) ?: continue
            for (index in 0 until dict.keyCount()) {
                val key = dict.keyAt(index)
                var bracket = key.indexOf('【')
                while (bracket >= 0) {
                    val close = key.indexOf('】', bracket + 1)
                    if (close < 0) break
                    if (readingEquals(key, bracket + 1, close, word)) {
                        return QueryMatch(key, word, listOf(key))
                    }
                    bracket = key.indexOf('【', close + 1)
                }
            }
        }
        synchronized(this) {
            if (readingMisses.size > 64) readingMisses.clear()
            readingMisses.add(word)
        }
        return null
    }

    /** 读音忽略音调符号、空白与连接符后与 target 完全一致。 */
    private fun readingEquals(key: String, start: Int, end: Int, target: String): Boolean {
        var index = 0
        for (position in start until end) {
            val char = key[position]
            if (isReadingNoise(char)) continue
            if (index >= target.length || char != target[index]) return false
            index++
        }
        return index == target.length
    }

    private fun isReadingNoise(char: Char): Boolean =
        char in '\u2460'..'\u2473' ||
            char in '\u3402'..'\u3405' ||
            char == '-' || char == '_' || char == '.' || char.isWhitespace()

    fun suggest(prefix: String, limit: Int = 12): List<String> {
        val word = prefix.trim()
        if (word.isEmpty()) return emptyList()
        val cacheKey = revision.toString() + "|" + limit + "|" + word.lowercase()
        synchronized(this) { suggestCache[cacheKey] }?.let { return it }
        val result = computeSuggest(word, limit)
        synchronized(this) { suggestCache[cacheKey] = result }
        return result
    }

    /**
     * 输入联想除了词典前缀匹配，还补上回车实际会命中的词形还原结果。
     * 例如「食べて」没有前缀联想时，列出回车将查询的「食べる」。
     */
    fun suggestWithLemmas(
        context: Context,
        prefix: String,
        limit: Int = 12
    ): List<String> {
        val word = prefix.trim()
        if (word.isEmpty()) return emptyList()
        val direct = suggest(prefix, limit).toMutableList()
        val seen = direct.mapTo(HashSet()) { it.lowercase() }
        // 前缀联想和词形还原并行，不能因为存在前缀词就跳过动词/形容词变形。
        if (!containsWord(word)) {
            val lemmas = if (word.any { it in '\u3040'..'\u30FF' }) {
                SudachiTokenizer.lemmas(context.applicationContext, word)
            } else {
                Deinflector.lemmas(context.applicationContext, word)
            }
            for (lemma in lemmas) {
                if (containsWord(lemma) && seen.add(lemma.lowercase())) {
                    direct.add(lemma)
                    if (direct.size >= limit) break
                }
            }
        }
        return direct
    }

    /** 回车查询：原词、前缀命中的词和有效变形一起参与选择。 */
    fun resolveQuery(context: Context, query: String): QueryMatch? {
        val word = query.trim()
        if (word.isEmpty()) return null
        lookup(word).firstOrNull()?.let { return QueryMatch(word, word, listOf(word)) }
        val candidates = LinkedHashSet<String>()
        // 日语（含假名）的活用还原由 Sudachi 提供；英文仍走 Yomitan 英文规则。
        if (word.any { it in '\u3040'..'\u30FF' }) {
            candidates.addAll(SudachiTokenizer.lemmas(context.applicationContext, word))
        } else {
            candidates.addAll(Deinflector.lemmas(context.applicationContext, word))
        }
        candidates.addAll(suggest(word, 8))
        for (candidate in candidates) {
            val found = lookup(candidate)
            if (found.isNotEmpty()) return QueryMatch(candidate, word, listOf(candidate))
        }
        // 少数混合写法词条只以「词头【读音】」存在，纯假名输入时按读音兜底一次。
        return lookupByReading(word)
    }

    /**
     * 句子选择器：按原文顺序输出可查的词。
     *
     * 含假名的句子视为日语，分词与词头还原由 Sudachi 提供（需已下载并启用词典，
     * 由调用方在未就绪时提示下载）；其余句子沿用英文词形还原与通用切词。
     * 保留原文 surface 用于高亮。
     */
    fun sentencePicks(context: Context, sentence: String): List<SentencePick> {
        if (!sentence.any { it in '\u3040'..'\u30FF' }) {
            return Deinflector.words(sentence).distinctBy { it.lowercase() }.map { word ->
                // 原文本身也是候选且优先级最高，原文查不到才使用词形还原结果
                if (containsWord(word)) {
                    SentencePick(word, word)
                } else {
                    val lemma = Deinflector.lemmas(context, word).firstOrNull { containsWord(it) }
                    SentencePick(lemma ?: word, word, found = lemma != null)
                }
            }
        }
        val tokens = SudachiTokenizer.tokenize(context, sentence) ?: return emptyList()
        val picks = ArrayList<SentencePick>()
        for (m in tokens) {
            val surface = m.surface()
            if (surface.isBlank()) continue
            val pos = m.partOfSpeech()
            if (pos.isNotEmpty() && pos[0] == "補助記号") continue
            val base = m.dictionaryForm().ifBlank { surface }
            val normalized = m.normalizedForm()
            var word = base
            var found = containsWord(base)
            if (!found && surface != base && containsWord(surface)) {
                word = surface
                found = true
            }
            if (!found && normalized.isNotBlank() && normalized != base && containsWord(normalized)) {
                word = normalized
                found = true
            }
            picks.add(SentencePick(word, surface, found))
        }
        return picks
    }

    private fun computeSuggest(word: String, limit: Int): List<String> {
        val seen = HashSet<String>()
        val result = ArrayList<String>()
        val variants = lookupVariants(word)
        for (item in list()) {
            if (!item.enabled) continue
            val dict = open(item) ?: continue
            for (variant in variants) {
                val keys = try {
                    dict.getEntriesPredictive(variant, limit)
                } catch (e: Exception) {
                    emptyList()
                }
                for (entry in keys) {
                    val key = entry.key ?: continue
                    if (seen.add(key.lowercase())) {
                        result.add(key)
                        if (result.size >= limit) return result
                    }
                }
            }
        }
        return result
    }

    private fun lookupIn(dict: MDictDictionary, word: String): List<LookupEntry> {
        val matched = try {
            indexEntries(dict, word)
        } catch (e: Exception) {
            emptyList()
        }
        if (matched.isEmpty()) return emptyList()
        return matched.map { it.key }.distinct().flatMap { key ->
            try {
                dict.readArticles(key)
            } catch (e: Exception) {
                emptyList()
            }
        }.map { resolveLink(dict, it.key, it.value) }
    }

    /**
     * 依次尝试原词、大小写变体，以及去掉空格/连字符后的变体。
     * 不少词库的 @@@LINK 目标与真实词条大小写或连字符不一致（例如 M-cat 实际是 MCAT）。
     */
    private fun keyCandidates(word: String): List<String> {
        val candidates = LinkedHashSet<String>(lookupVariants(word))
        val stripped = word.replace(Regex("[\\s\\-_.'’]+"), "")
        if (stripped.isNotEmpty() && stripped != word) {
            candidates.addAll(lookupVariants(stripped))
        }
        return candidates.toList()
    }

    private fun lookupVariants(word: String): List<String> {
        val variants = LinkedHashSet<String>()
        variants.add(word)
        variants.add(word.lowercase())
        if (word.isNotEmpty()) {
            variants.add(word[0].uppercase() + word.substring(1))
        }
        variants.add(word.uppercase())
        return variants.toList()
    }

    /** 处理 mdx 里的 @@@LINK= 跳转词条。 */
    private fun resolveLink(dict: MDictDictionary, key: String, html: String): LookupEntry {
        var currentHtml = html
        repeat(3) {
            val link = Regex("^@@@LINK=(.+)$", RegexOption.IGNORE_CASE)
                .find(currentHtml.trim()) ?: return LookupEntry(key, currentHtml)
            val target = link.groupValues[1].trim()
            val next = readLinkedArticle(dict, target, currentHtml) ?: return LookupEntry(key, currentHtml)
            currentHtml = next.html
        }
        // 保留用户查询的词头（如「中国」），不显示跳转目标词头
        return LookupEntry(key, currentHtml)
    }

    /** 按跳转目标找词条；同样容忍大小写与连字符差异，并跳过内容未变化的自身候选。 */
    private fun readLinkedArticle(dict: MDictDictionary, target: String, currentHtml: String): LookupEntry? {
        for (candidate in keyCandidates(target)) {
            val entry = try {
                dict.readArticles(candidate).firstOrNull()
            } catch (e: Exception) {
                null
            }
            // 大小写变体可能绕回词条自身（如 M-cat -> m-cat），内容没变就继续尝试下一个候选
            if (entry != null && entry.value != currentHtml) {
                return LookupEntry(entry.key, entry.value)
            }
        }
        return null
    }

    private fun open(item: DictItem): MDictDictionary? {
        synchronized(this) { openDictionaries[item.id]?.let { return it } }
        val lock = synchronized(this) { loadLocks.getOrPut(item.id) { Any() } }
        synchronized(lock) {
            synchronized(this) { openDictionaries[item.id]?.let { return it } }
            return try {
                val startedAt = System.currentTimeMillis()
                val dict = loadDictionary(item)
                synchronized(this) {
                    openDictionaries[item.id] = dict
                    prefs.edit().putString(titleKey(item.id), displayTitle(dict.title, item.name)).apply()
                }
                Log.d(
                    "EasyDictPerf",
                    "open ${item.name} ${System.currentTimeMillis() - startedAt}ms"
                )
                dict
            } catch (e: Throwable) {
                // 损坏的词库不能拖垮整个查询流程
                null
            }
        }
    }

    /** 打开词库：本地文件直接用路径，外部文件用持久化 URI 的文件描述符。 */
    private fun loadDictionary(item: DictItem): MDictDictionary {
        val local = uriToFile(Uri.parse(item.uri))
        if (local != null) {
            return MDictDictionary.loadDictionary(local.absolutePath, cacheDir)
        }
        return loadExternal(item, resource = false)
    }

    /** 打开资源库，规则与词库一致。 */
    private fun loadResource(item: DictItem): MDictDictionary {
        val local = uriToFile(Uri.parse(item.uri))
        if (local != null) {
            return MDictDictionary.loadMdd(local.absolutePath, cacheDir)
        }
        return loadExternal(item, resource = true)
    }

    /**
     * 直接读取外部文件的文件描述符，不复制文件内容。
     *
     * 解析器内部会基于同一个 fd 建立 FileInputStream，因此这里保留 ParcelFileDescriptor
     * 的强引用直到条目被移除，避免 fd 被提前关闭导致词典失效。
     */
    private fun loadExternal(item: DictItem, resource: Boolean): MDictDictionary {
        val uri = Uri.parse(item.uri)
        val pfd = resolver.openFileDescriptor(uri, "r")
            ?: throw IllegalStateException(
                appContext.getString(R.string.dict_error_open, item.name)
            )
        val size = pfd.statSize.takeIf { it > 0 } ?: item.sizeBytes
        val modified = queryLastModified(uri)
        return try {
            val dict = if (resource) {
                MDictDictionary.loadMdd(pfd.fileDescriptor, size, modified, item.name, cacheDir)
            } else {
                MDictDictionary.loadDictionary(pfd.fileDescriptor, size, modified, item.name, cacheDir)
            }
            synchronized(this) { openDescriptors[item.id] = pfd }
            dict
        } catch (e: Throwable) {
            Log.e(
                "EasyDict",
                "open ${item.name} failed: size=$size modified=$modified uri=$uri",
                e
            )
            runCatching { pfd.close() }
            throw e
        }
    }

    /** 词库资源文件：主 mdd 与分卷 xxx.1.mdd、xxx.2.mdd…… */
    private fun mddParts(dictId: String, docs: List<DictItem> = documents()): List<DictItem> {
        val base = dictId.substringBeforeLast('.')
        val parts = ArrayList<DictItem>(2)
        docs.firstOrNull { it.isResource && it.baseName.equals(base, ignoreCase = true) }?.let {
            parts.add(it)
        }
        var index = 1
        while (index <= MAX_MDD_PARTS) {
            val expected = "$base.$index.mdd"
            val part = docs.firstOrNull { it.isResource && it.name.equals(expected, ignoreCase = true) } ?: break
            parts.add(part)
            index++
        }
        return parts
    }

    private fun readFromResource(dictId: String, path: String): ByteArray? {
        for (part in mddParts(dictId)) {
            val mdd = openResource(part) ?: continue
            val data = try {
                mdd.readData(path)
            } catch (e: Throwable) {
                null
            }
            if (data != null && data.isNotEmpty()) return data
        }
        return null
    }

    private fun openResource(item: DictItem): MDictDictionary? {
        synchronized(this) { openResources[item.id]?.let { return it } }
        val lockKey = "mdd:${item.id}"
        val lock = synchronized(this) { loadLocks.getOrPut(lockKey) { Any() } }
        synchronized(lock) {
            synchronized(this) { openResources[item.id]?.let { return it } }
            return try {
                val startedAt = System.currentTimeMillis()
                val dict = loadResource(item)
                synchronized(this) { openResources[item.id] = dict }
                Log.d(
                    "EasyDictPerf",
                    "open ${item.name} ${System.currentTimeMillis() - startedAt}ms entries=${dict.entryCount}"
                )
                dict
            } catch (e: Throwable) {
                Log.w("EasyDict", "open resource ${item.name} failed", e)
                null
            }
        }
    }

    /** 全部登记文件：词库、资源库、样式与脚本。 */
    @Synchronized
    private fun documents(): List<DictItem> {
        cachedDocuments?.let { return it }
        ensureMigrated()
        val result = readDocuments().map { doc ->
            DictItem(
                id = doc.id,
                uri = doc.uri,
                name = doc.name,
                title = prefs.getString(titleKey(doc.id), null) ?: doc.name.substringBeforeLast('.'),
                enabled = prefs.getBoolean(enabledKey(doc.id), true),
                sizeBytes = prefs.getLong(sizeKey(doc.id), 0L)
            )
        }
        cachedDocuments = result
        return result
    }

    /** 把旧版本复制到内部目录的词库登记为本地文件引用，避免升级后列表变空。 */
    @Synchronized
    private fun ensureMigrated() {
        if (prefs.getBoolean(READY_KEY, false)) return
        val existing = readDocuments().toMutableList()
        if (existing.isEmpty()) {
            val used = HashSet<String>()
            val legacy = legacyDir.listFiles { file -> file.isFile && isSupported(file.name) }.orEmpty()
            for (file in legacy) {
                val id = uniqueId(file.name, used)
                used.add(id)
                existing.add(StoredDoc(id, file.name, Uri.fromFile(file).toString()))
                prefs.edit().putLong(sizeKey(id), file.length()).apply()
            }
        }
        prefs.edit().putBoolean(READY_KEY, true).apply()
        if (existing.isNotEmpty()) writeDocuments(existing)
    }

    private fun isSupported(name: String): Boolean =
        name.endsWith(".mdx", ignoreCase = true) ||
            name.endsWith(".mdd", ignoreCase = true) ||
            name.endsWith(".css", ignoreCase = true) ||
            name.endsWith(".js", ignoreCase = true)

    private fun readDocuments(): List<StoredDoc> =
        prefs.getString(DOCS_KEY, null)
            ?.lineSequence()
            ?.filter { it.isNotBlank() }
            ?.mapNotNull { line ->
                val parts = line.split('\t')
                if (parts.size < 3 || parts[0].isBlank() || parts[2].isBlank()) {
                    null
                } else {
                    StoredDoc(parts[0], parts[1], parts[2])
                }
            }
            ?.toList()
            .orEmpty()

    private fun writeDocuments(docs: List<StoredDoc>) {
        prefs.edit()
            .putString(DOCS_KEY, docs.joinToString("\n") { "${it.id}\t${it.name}\t${it.uri}" })
            .apply()
    }

    private fun uriToFile(uri: Uri): File? = if (uri.scheme == "file") uri.path?.let { File(it) } else null

    private fun readBytes(item: DictItem): ByteArray? {
        val local = uriToFile(Uri.parse(item.uri))
        if (local != null) {
            return runCatching { local.readBytes() }.getOrNull()
        }
        return runCatching {
            resolver.openInputStream(Uri.parse(item.uri))?.use { it.readBytes() }
        }.getOrNull()
    }

    private fun displayName(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun querySize(uri: Uri): Long {
        val size = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
        }.getOrNull()
        return size ?: (uriToFile(uri)?.length() ?: 0L)
    }

    private fun queryLastModified(uri: Uri): Long {
        val modified = runCatching {
            resolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
        }.getOrNull()
        return modified ?: (uriToFile(uri)?.lastModified() ?: 0L)
    }

    private fun persistPermission(uri: Uri) {
        if (uri.scheme != "content") return
        runCatching {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun releasePermission(uri: String) {
        val parsed = Uri.parse(uri)
        if (parsed.scheme != "content") return
        runCatching {
            resolver.releasePersistableUriPermission(parsed, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** 保证条目 id 唯一：重名文件追加序号。 */
    private fun uniqueId(name: String, used: Set<String>): String {
        if (name !in used) return name
        val base = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "")
        var index = 2
        while (true) {
            val candidate = if (ext.isEmpty()) "$base ($index)" else "$base ($index).$ext"
            if (candidate !in used) return candidate
            index++
        }
    }

    /** 词库 header 的 Title 经常为空或占位符，这时用文件名做显示名。 */
    private fun displayTitle(title: String?, name: String): String {
        val value = title?.trim().orEmpty()
        if (value.isEmpty() ||
            value.equals("MDX Dictionary", ignoreCase = true) ||
            value.equals("Title (No HTML code allowed)", ignoreCase = true)
        ) {
            return name.substringBeforeLast('.')
        }
        return value
    }

    /** 汇总异常链上的信息，让导入失败时能看到具体原因。 */
    private fun describeFailure(error: Throwable, name: String): String {
        val messages = LinkedHashSet<String>()
        var cause: Throwable? = error
        var depth = 0
        while (cause != null && depth < 4) {
            cause.message?.takeIf { it.isNotBlank() }?.let { messages.add(it) }
            cause = cause.cause
            depth++
        }
        val detail = messages.joinToString("; ")
            .ifBlank { appContext.getString(R.string.dict_error_unreadable) }
        return appContext.getString(R.string.dict_error_unparseable, name, detail)
    }

    private fun decodeText(bytes: ByteArray): String {
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        return String(bytes, Charsets.UTF_8)
    }

    private fun titleKey(id: String) = "title_$id"
    private fun enabledKey(id: String) = "enabled_$id"
    private fun sizeKey(id: String) = "size_$id"
}