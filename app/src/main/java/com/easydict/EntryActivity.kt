package com.easydict

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.easydict.anki.AnkiAddDialog
import com.easydict.anki.AnkiAudio
import com.easydict.anki.AnkiDroidClient
import com.easydict.anki.AnkiNote
import com.easydict.anki.AnkiPrefs
import com.easydict.data.DictionaryManager
import com.easydict.data.HistoryDb
import com.easydict.data.LookupEntry
import com.easydict.data.LookupResult
import com.easydict.data.OnlineEngine
import com.easydict.data.OnlineEngines
import com.easydict.data.OnlineTranslator
import com.easydict.data.SudachiTokenizer
import com.easydict.databinding.ActivityEntryBinding
import com.easydict.ui.DictResources
import com.easydict.ui.EntryRenderer
import com.easydict.ui.Markdown
import com.easydict.ui.SoundPlayer
import com.easydict.ui.Ui
import com.easydict.ui.WordPickerDialog
import com.easydict.tts.Pronouncer
import com.easydict.tts.TtsLanguages
import java.util.concurrent.Executors

/**
 * 单词查询结果页：独立页面展示词条内容，支持文内跳转、发音与收藏。
 */
class EntryActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_WORD = "extra_word"
        /** 从查词页「在线翻译」入口进入：跳过本地词典，直接开始在线翻译。 */
        const val EXTRA_AUTO_ONLINE = "extra_auto_online"
        private const val BASE_URL = "https://easydict.local/"
    }

    private lateinit var binding: ActivityEntryBinding
    private lateinit var dictManager: DictionaryManager
    private lateinit var db: HistoryDb

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var currentWord: String? = null
    private var currentDictTitle: String = ""
    private var currentDictId: String? = null
    private var seenRevision = 0
    private var lookupToken = 0
    private var results: List<LookupResult> = emptyList()
    /** 在线结果页里作为句子来源的查询原文。 */
    private var onlineSentence: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEntryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        dictManager = DictionaryManager.get(this)
        db = HistoryDb(this)
        seenRevision = dictManager.revision
        dictManager.warmUp()

        setupWebView()
        binding.backButton.setOnClickListener { finish() }
        Ui.bindInlineTitleEdit(
            binding.titleInput,
            getWord = { currentWord ?: binding.titleInput.text.toString() },
            onCommit = { beginLookup(it) }
        )
        binding.speakButton.setOnClickListener {
            val text = currentWord ?: onlineSentence
                ?: binding.titleInput.text?.toString()?.trim().orEmpty()
            if (text.isNotBlank()) {
                Pronouncer.speakText(
                    this,
                    text,
                    onUnavailable = { tag -> showTtsUnavailable(tag) },
                    dictTitle = currentDictTitle
                )
            }
        }
        binding.favButton.setOnClickListener { toggleFavorite() }
        binding.scissorsButton.setOnClickListener { showWordPicker() }

        val saved = savedInstanceState?.getString("current_word")
        val word = saved?.takeIf { it.isNotBlank() }
            ?: intent.getStringExtra(EXTRA_WORD)?.trim().orEmpty().takeIf { it.isNotEmpty() }
            ?: sharedText(intent)
        if (word == null) {
            finish()
            return
        }
        if (intent.getBooleanExtra(EXTRA_AUTO_ONLINE, false)) {
            intent.removeExtra(EXTRA_AUTO_ONLINE)
            beginAutoOnline(word)
        } else {
            beginLookup(word)
        }
    }

    /** 系统分享入口：文本直接进入查询结果页。 */
    private fun sharedText(intent: Intent): String? {
        if (intent.action != Intent.ACTION_SEND) return null
        val text = EntryRenderer.sanitizeSelection(
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
        )
        return text.takeIf { it.isNotEmpty() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val word = intent.getStringExtra(EXTRA_WORD)?.trim().orEmpty()
        if (word.isNotEmpty()) {
            intent.removeExtra(EXTRA_WORD)
            beginLookup(word)
        }
    }

    override fun onResume() {
        super.onResume()
        // 从词库管理返回后，词库/样式/脚本可能有变化，重新查询以刷新当前词条
        if (dictManager.revision != seenRevision) {
            seenRevision = dictManager.revision
            // 词库变化后的自动重查不是用户主动发起的查询，不计入历史。
            currentWord?.let { beginLookup(it, record = false) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        currentWord?.let { outState.putString("current_word", it) }
    }

    override fun onDestroy() {
        Pronouncer.stop()
        main.removeCallbacksAndMessages(null)
        io.shutdownNow()
        binding.entryWeb.destroy()
        super.onDestroy()
    }

    private fun setupWebView() {
        binding.entryWeb.settings.apply {
            // 词库自带的折叠、切换等交互依赖 JS
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = true
            builtInZoomControls = false
            displayZoomControls = false
            loadsImagesAutomatically = true
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                forceDark = android.webkit.WebSettings.FORCE_DARK_OFF
            }
        }
        binding.entryWeb.setBackgroundColor(
            androidx.core.content.ContextCompat.getColor(this, R.color.surface)
        )
        binding.entryWeb.addJavascriptInterface(AnkiBridge(), "EasyDictAnki")
        binding.entryWeb.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                Log.d("EasyDictJS", "${msg.message()} @${msg.lineNumber()}")
                return true
            }
        }
        binding.entryWeb.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                handleUrl(request.url.toString())

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? = DictResources.intercept(dictManager, request)
        }
    }

    private fun handleUrl(url: String): Boolean {
        if (url.startsWith("entry://", ignoreCase = true)) {
            val word = Uri.decode(url.substring(8).substringBefore('#'))
            if (word.isNotBlank()) beginLookup(word)
            return true
        }
        if (url.startsWith("sound://", ignoreCase = true)) {
            val path = Uri.decode(url.substring(8))
            val dictId = currentDictId
            io.execute { SoundPlayer.play(this, dictManager.readResource(dictId, path)) }
            return true
        }
        if (url.startsWith(DictResources.ORIGIN, ignoreCase = true)) return true
        if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            return true
        }
        return false
    }

    private fun beginLookup(word: String, record: Boolean = true) {
        if (!dictManager.hasEnabledDictionary()) {
            showMessage(getString(R.string.empty_no_dict))
            return
        }
        // 发起查询即记录，不再依赖是否查到结果；记用户输入的原词而非还原后的词头。
        if (record) db.recordHistoryAsync(word.trim())
        val token = ++lookupToken
        binding.titleInput.setText(word)
        currentWord = null
        onlineSentence = null
        binding.scissorsButton.visibility = View.GONE
        binding.favButton.setImageResource(R.drawable.ic_star)
        binding.favButton.imageTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, R.color.secondary))
        showMessage(getString(R.string.loading))
        io.execute {
            val resolved = dictManager.resolveQuery(this, word)
            val found = resolved?.let { dictManager.lookup(it.word) }.orEmpty()
            val matchedWord = resolved?.word ?: word
            val results = found
            main.post {
                if (token != lookupToken || isFinishing || isDestroyed) return@post
                if (results.isEmpty()) {
                    currentWord = null
                    currentDictId = null
                    showNotFound(word)
                    return@post
                }
                val primary = results.first()
                val displayWord = primary.primaryKey.ifBlank { matchedWord }
                currentWord = displayWord
                currentDictTitle = primary.dictTitle
                currentDictId = primary.dictId
                this.results = results
                binding.titleInput.setText(displayWord)
                val html = EntryRenderer.buildHtml(
                    results,
                    cssProvider = { dictId, href -> dictManager.stylesheet(dictId, href) },
                    scriptProvider = { dictId, href -> dictManager.script(dictId, href) },
                    showAnkiButton = true
                )
                binding.entryWeb.loadDataWithBaseURL(BASE_URL, html, "text/html", "utf-8", null)
                binding.entryWeb.visibility = View.VISIBLE
                binding.emptyContainer.visibility = View.GONE
                updateFavoriteButton()
                // 自动发音固定使用 TTS，词库音频只在点击词条内发音链接时播放
                Pronouncer.autoSpeak(this, displayWord, primary.dictTitle)
            }
        }
    }

    /** 从查词页「在线翻译」入口进入：跳过本地词典，直接开始在线翻译。 */
    private fun beginAutoOnline(word: String) {
        db.recordHistoryAsync(word.trim())
        currentWord = null
        onlineSentence = word
        binding.titleInput.setText(word)
        binding.favButton.setImageResource(R.drawable.ic_star)
        binding.favButton.imageTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, R.color.secondary))
        val engine = OnlineEngines.firstEnabled(this)
        if (engine == null) {
            showMessage(getString(R.string.online_no_engine))
            return
        }
        binding.entryWeb.visibility = View.GONE
        binding.emptyContainer.visibility = View.VISIBLE
        startOnlineTranslate(word, engine)
    }

    private fun showTtsUnavailable(tag: String) {
        val message = when {
            tag == Pronouncer.FAILED -> getString(R.string.tts_speak_failed)
            tag.isBlank() -> getString(R.string.tts_no_language)
            else -> getString(R.string.tts_unsupported, TtsLanguages.label(this, tag))
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun showMessage(text: String) {
        binding.entryWeb.visibility = View.GONE
        binding.emptyContainer.visibility = View.VISIBLE
        binding.scissorsButton.visibility = View.GONE
        binding.emptyText.movementMethod = null
        binding.emptyText.text = text
    }

    /** 没有词典结果：给出可点击的「在线翻译 xxxx」入口。 */
    private fun showNotFound(word: String, error: String? = null) {
        binding.entryWeb.visibility = View.GONE
        binding.emptyContainer.visibility = View.VISIBLE
        onlineSentence = word
        binding.scissorsButton.visibility =
            if (word.isNotBlank()) View.VISIBLE else View.GONE
        val builder = SpannableStringBuilder()
        if (!error.isNullOrBlank()) {
            builder.append(getString(R.string.online_translate_failed, error))
        }
        val engine = OnlineEngines.firstEnabled(this)
        if (engine != null) {
            if (builder.isNotEmpty()) builder.append("\n\n")
            val start = builder.length
            builder.append(getString(R.string.online_translate_word, word))
            builder.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) {
                    startOnlineTranslate(word, engine)
                }

                override fun updateDrawState(ds: TextPaint) {
                    ds.color = ContextCompat.getColor(this@EntryActivity, R.color.accent)
                    ds.isUnderlineText = false
                }
            }, start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        } else if (builder.isEmpty()) {
            builder.append(getString(R.string.not_found, word))
        }
        binding.emptyText.text = builder
        binding.emptyText.movementMethod = LinkMovementMethod.getInstance()
        binding.emptyText.highlightColor = Color.TRANSPARENT
    }

    private fun startOnlineTranslate(word: String, engine: OnlineEngine) {
        binding.emptyText.movementMethod = null
        binding.emptyText.text = getString(R.string.online_translating, word)
        val token = ++lookupToken
        io.execute {
            val outcome = OnlineTranslator.translate(this, engine, word)
            main.post {
                if (token != lookupToken || isFinishing || isDestroyed) return@post
                outcome.onSuccess { showOnlineResult(word, engine, it) }
                    .onFailure { showNotFound(word, it.message ?: "") }
            }
        }
    }

    /** 在线翻译结果按词典条目的样式展示（同名折叠区块）。 */
    private fun showOnlineResult(word: String, engine: OnlineEngine, markdown: String) {
        currentWord = word
        currentDictTitle = engine.name
        currentDictId = null
        onlineSentence = word
        binding.scissorsButton.visibility =
            if (word.isNotBlank()) View.VISIBLE else View.GONE
        binding.titleInput.setText(word)
        val result = LookupResult(
            dictId = "",
            dictTitle = engine.name,
            entries = listOf(LookupEntry(word, Markdown.toHtml(markdown))),
            format = "HTML"
        )
        val html = EntryRenderer.buildHtml(listOf(result))
        binding.entryWeb.loadDataWithBaseURL(BASE_URL, html, "text/html", "utf-8", null)
        binding.entryWeb.visibility = View.VISIBLE
        binding.emptyContainer.visibility = View.GONE
        updateFavoriteButton()
    }

    /** 在线结果页的剪刀：扫描句子中的可查词及其原型。 */
    private fun showWordPicker() {
        val sentence = onlineSentence ?: return
        // 日语（含假名）的分词由 Sudachi 提供；词典未下载时提示并跳到日语设置页。
        if (sentence.any { it in '\u3040'..'\u30FF' } && !SudachiTokenizer.isReady(this)) {
            Toast.makeText(this, R.string.sudachi_need_download, Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, JapaneseSettingsActivity::class.java))
            return
        }
        io.execute {
            val picks = dictManager.sentencePicks(this, sentence)
            main.post {
                if (isFinishing || isDestroyed) return@post
                if (picks.isEmpty()) {
                    Toast.makeText(this, R.string.word_not_found, Toast.LENGTH_SHORT).show()
                    return@post
                }
                WordPickerDialog.show(this, picks) { pick ->
                    lookupWordForCard(pick.word, sentence, pick.surface)
                }
            }
        }
    }

    /** 选中单词后把所有含该词条的词典合并进一张卡片。 */
    private fun lookupWordForCard(word: String, sentence: String, surface: String) {
        io.execute {
            val found = dictManager.lookup(word)
            main.post {
                if (isFinishing || isDestroyed) return@post
                if (found.isEmpty()) {
                    Toast.makeText(this, R.string.word_not_found, Toast.LENGTH_SHORT).show()
                    return@post
                }
                openAnkiPreview(found.take(2), word, sentence, surface)
            }
        }
    }

    /** 标题栏的「＋」：把对应词典的结果加入 Anki。 */
    private inner class AnkiBridge {
        @android.webkit.JavascriptInterface
        fun edAnki(index: String) {
            main.post { openAnkiPreview(index.toIntOrNull() ?: return@post) }
        }
    }

    private fun openAnkiPreview(index: Int) {
        val result = results.getOrNull(index) ?: return
        openAnkiPreview(result, currentWord ?: result.primaryKey, "")
    }

    private fun openAnkiPreview(result: LookupResult, word: String, context: String) {
        if (!AnkiDroidClient.isReady(this)) {
            startActivity(Intent(this, AnkiSettingsActivity::class.java))
            return
        }
        val noteType = AnkiDroidClient.findNoteType(this) ?: return
        // 打开预览即校准模板，不必等真正提交；app 更新后已有卡片也能尽快用上新版式
        io.execute { AnkiDroidClient.syncLayout(this, noteType) }
        val fields = AnkiNote.build(word, result, context) { href ->
            dictManager.stylesheet(result.dictId, href)
        }
        AnkiAddDialog.show(this, fields) { edited ->
            io.execute {
                val audio = AnkiAudio.build(this, word, result.dictTitle)
                val content = if (audio == null) edited else HashMap(edited).apply {
                    put(AnkiNote.FIELD_AUDIO, audio)
                }
                val noteId = AnkiDroidClient.addNote(
                    this,
                    noteType,
                    AnkiPrefs.deck(this),
                    AnkiPrefs.tags(this),
                    content
                )
                main.post {
                    if (isFinishing || isDestroyed) return@post
                    Toast.makeText(
                        this,
                        if (noteId != null) R.string.anki_added else R.string.anki_add_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    /** 多词典合并卡片：每个词典独立样式作用域，依次排列在同一张卡里。 */
    private fun openAnkiPreview(
        found: List<LookupResult>,
        word: String,
        context: String,
        highlightWord: String
    ) {
        if (!AnkiDroidClient.isReady(this)) {
            startActivity(Intent(this, AnkiSettingsActivity::class.java))
            return
        }
        val noteType = AnkiDroidClient.findNoteType(this) ?: return
        io.execute { AnkiDroidClient.syncLayout(this, noteType) }
        val fields = AnkiNote.buildMulti(word, found, context, highlightWord = highlightWord) { dictId, href ->
            dictManager.stylesheet(dictId, href)
        }
        AnkiAddDialog.show(this, fields) { edited ->
            io.execute {
                val audio = AnkiAudio.build(this, word, found.first().dictTitle)
                val content = if (audio == null) edited else HashMap(edited).apply {
                    put(AnkiNote.FIELD_AUDIO, audio)
                }
                val noteId = AnkiDroidClient.addNote(
                    this,
                    noteType,
                    AnkiPrefs.deck(this),
                    AnkiPrefs.tags(this),
                    content
                )
                main.post {
                    if (isFinishing || isDestroyed) return@post
                    Toast.makeText(
                        this,
                        if (noteId != null) R.string.anki_added else R.string.anki_add_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun toggleFavorite() {
        val word = currentWord ?: return
        io.execute {
            val favorite = db.toggleFavorite(word)
            main.post {
                updateFavoriteButton()
                Toast.makeText(
                    this,
                    if (favorite) R.string.favorited else R.string.unfavorited,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun updateFavoriteButton() {
        val word = currentWord ?: return
        io.execute {
            val favorite = db.isFavorite(word)
            main.post {
                if (isFinishing || isDestroyed) return@post
                binding.favButton.setImageResource(
                    if (favorite) R.drawable.ic_star_filled else R.drawable.ic_star
                )
                binding.favButton.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(
                        this,
                        if (favorite) R.color.accent else R.color.secondary
                    )
                )
                binding.favButton.contentDescription =
                    getString(if (favorite) R.string.unfavorite else R.string.favorite)
            }
        }
    }
}
