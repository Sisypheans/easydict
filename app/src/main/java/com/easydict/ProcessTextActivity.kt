package com.easydict

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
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
import com.easydict.databinding.ActivityProcessTextBinding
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
 * 划词翻译入口：注册 ACTION_PROCESS_TEXT 后，系统文本选择菜单里会出现「翻译」。
 */
class ProcessTextActivity : AppCompatActivity() {

    companion object {
        private const val BASE_URL = "https://easydict.local/"
        private const val PREFS = "process_text_sheet"
        private const val KEY_HEIGHT_FRACTION = "height_fraction"
        private const val DEFAULT_HEIGHT_FRACTION = 0.62f
        private const val MIN_HEIGHT_FRACTION = 0.28f
        private const val MAX_HEIGHT_FRACTION = 0.92f
        /** 遮罩不透明度 */
        private const val SCRIM_ALPHA = 0.32f
        /** 各家词典协议的查询字段名，按可能性逐个尝试 */
        private val QUERY_KEYS =
            listOf("EXTRA_QUERY", "query", "EXTRA_HEADWORD", "EXTRA_WORD", "word", "q")
    }

    private lateinit var binding: ActivityProcessTextBinding
    private lateinit var manager: DictionaryManager
    private lateinit var db: HistoryDb
    private var dismissing = false

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var queryWord: String = ""
    private var currentWord: String? = null
    private var currentDictTitle: String = ""
    private var currentDictId: String? = null
    private var results: List<LookupResult> = emptyList()
    /** 在线结果页里作为句子来源的查询原文。 */
    private var onlineSentence: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityProcessTextBinding.inflate(layoutInflater)
        setContentView(binding.root)

        manager = DictionaryManager.get(this)
        db = HistoryDb(this)

        queryWord = EntryRenderer.sanitizeSelection(readQuery(intent))
        if (queryWord.isEmpty()) {
            finish()
            return
        }

        setupSheet()
        binding.wordInput.setText(queryWord)
        binding.sheetRoot.setOnClickListener { dismissAnimated() }
        binding.sheet.setOnClickListener { }
        binding.closeButton.setOnClickListener { dismissAnimated() }
        Ui.bindInlineTitleEdit(
            binding.wordInput,
            getWord = { currentWord ?: binding.wordInput.text.toString() },
            onCommit = { lookup(it) }
        )
        binding.speakAction.setOnClickListener { speak() }
        binding.starAction.setOnClickListener { toggleFavorite() }
        binding.scissorsAction.setOnClickListener { showWordPicker() }
        binding.openAction.setOnClickListener { openInApp() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = dismissAnimated()
        })

        setupWebView()
        lookup(queryWord)
        animateIn()
    }

    /**
     * 读取待查词文本：标准 PROCESS_TEXT / 分享动作，以及各家词典协议使用的额外字段，
     * 不同调用方字段名不一致，逐个尝试避免收不到文本。
     */
    private fun readQuery(intent: Intent): CharSequence? {
        readExtra(intent, Intent.EXTRA_PROCESS_TEXT)?.let { return it }
        readExtra(intent, Intent.EXTRA_PROCESS_TEXT_READONLY)?.let { return it }
        readExtra(intent, Intent.EXTRA_TEXT)?.let { return it }
        for (key in QUERY_KEYS) {
            readExtra(intent, key)?.let { return it }
        }
        return null
    }

    /** 外部传入的 Intent 字段类型不可控，类型不符时按缺省处理。 */
    private fun readExtra(intent: Intent, key: String): CharSequence? =
        runCatching { intent.getCharSequenceExtra(key) }.getOrNull()

    /** 遮罩淡入 + 面板上滑，与关闭动画对称。 */
    private fun animateIn() {
        binding.sheetScrim.alpha = 0f
        binding.sheetScrim.animate().alpha(SCRIM_ALPHA).setDuration(180).start()
        binding.sheet.post {
            val distance = binding.sheet.height.takeIf { it > 0 } ?: Ui.dp(420)
            binding.sheet.translationY = distance.toFloat()
            binding.sheet.animate()
                .translationY(0f)
                .setDuration(260)
                .setInterpolator(PathInterpolator(0.05f, 0.7f, 0.1f, 1f))
                .start()
        }
    }

    /** 面板下滑 + 遮罩淡出，结束后再收窗口，避免窗口动画与内容动画打架。 */
    private fun dismissAnimated() {
        if (dismissing) return
        dismissing = true
        val distance = binding.sheet.height.takeIf { it > 0 } ?: Ui.dp(420)
        binding.sheet.animate()
            .translationY(distance.toFloat())
            .setDuration(200)
            .setInterpolator(PathInterpolator(0.3f, 0f, 1f, 1f))
            .start()
        binding.sheetScrim.animate()
            .alpha(0f)
            .setDuration(200)
            .withEndAction {
                finish()
                overridePendingTransition(0, 0)
            }
            .start()
    }

    override fun onDestroy() {
        Pronouncer.stop()
        io.shutdownNow()
        main.removeCallbacksAndMessages(null)
        binding.sheetWeb.destroy()
        super.onDestroy()
    }

    /** 顶部横线可上下拖动调整高度，底部固定；高度按屏高比例记住。 */
    private fun setupSheet() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val fraction = prefs.getFloat(KEY_HEIGHT_FRACTION, DEFAULT_HEIGHT_FRACTION)
        applySheetHeight((screenHeight() * fraction).toInt())
        binding.dragHandle.setOnTouchListener(object : View.OnTouchListener {
            private var startY = 0f
            private var startHeight = 0

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startY = event.rawY
                        startHeight = binding.sheet.layoutParams.height
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        // 向上拖动变高，向下拖动变矮
                        applySheetHeight((startHeight + startY - event.rawY).toInt())
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val saved = binding.sheet.layoutParams.height.toFloat() / screenHeight()
                        prefs.edit().putFloat(KEY_HEIGHT_FRACTION, saved).apply()
                        return true
                    }
                }
                return false
            }
        })
    }

    private fun screenHeight(): Int = resources.displayMetrics.heightPixels

    private fun applySheetHeight(height: Int) {
        val min = (screenHeight() * MIN_HEIGHT_FRACTION).toInt()
        val max = (screenHeight() * MAX_HEIGHT_FRACTION).toInt()
        val params = binding.sheet.layoutParams
        params.height = height.coerceIn(min, max)
        binding.sheet.layoutParams = params
    }

    private fun setupWebView() {
        binding.sheetWeb.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = true
            loadsImagesAutomatically = true
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                forceDark = android.webkit.WebSettings.FORCE_DARK_OFF
            }
        }
        binding.sheetWeb.setBackgroundColor(
            androidx.core.content.ContextCompat.getColor(this, R.color.surface)
        )
        binding.sheetWeb.addJavascriptInterface(AnkiBridge(), "EasyDictAnki")
        binding.sheetWeb.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                Log.d("EasyDictJS", "${msg.message()} @${msg.lineNumber()}")
                return true
            }
        }
        binding.sheetWeb.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (url.startsWith("entry://", ignoreCase = true)) {
                    val word = Uri.decode(url.substring(8).substringBefore('#'))
                    if (word.isNotBlank()) lookup(word)
                    return true
                }
                if (url.startsWith("sound://", ignoreCase = true)) {
                    val path = Uri.decode(url.substring(8))
                    val dictId = currentDictId
                    io.execute { SoundPlayer.play(this@ProcessTextActivity, manager.readResource(dictId, path)) }
                    return true
                }
                if (url.startsWith(DictResources.ORIGIN, ignoreCase = true)) return true
                if (url.startsWith("http://", ignoreCase = true) ||
                    url.startsWith("https://", ignoreCase = true)
                ) {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    return true
                }
                return false
            }

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? = DictResources.intercept(manager, request)
        }
    }

    private fun lookup(word: String, record: Boolean = true) {
        // 发起查询即记录，不再依赖是否查到结果；记用户输入的原词而非还原后的词头。
        if (record) db.recordHistoryAsync(word.trim())
        queryWord = word
        currentWord = null
        onlineSentence = null
        binding.scissorsAction.visibility = View.GONE
        binding.wordInput.setText(word)
        binding.sheetMessage.text = getString(R.string.loading)
        binding.sheetMessage.visibility = View.VISIBLE
        binding.sheetWeb.visibility = View.GONE

        io.execute {
            val resolved = manager.resolveQuery(this, word)
            val found = resolved?.let { manager.lookup(it.word) }.orEmpty()
            val matchedWord = resolved?.word ?: word
            val results = found
            main.post {
                if (isFinishing || isDestroyed) return@post
                if (results.isEmpty()) {
                    showNotFound(word)
                    return@post
                }
                val primary = results.first()
                val displayWord = primary.primaryKey.ifBlank { matchedWord }
                currentWord = displayWord
                currentDictTitle = primary.dictTitle
                currentDictId = primary.dictId
                this.results = results
                binding.wordInput.setText(displayWord)
                val html = EntryRenderer.buildHtml(
                    results,
                    cssProvider = { dictId, href -> manager.stylesheet(dictId, href) },
                    scriptProvider = { dictId, href -> manager.script(dictId, href) },
                    showAnkiButton = true
                )
                binding.sheetWeb.loadDataWithBaseURL(BASE_URL, html, "text/html", "utf-8", null)
                binding.sheetWeb.visibility = View.VISIBLE
                binding.sheetMessage.visibility = View.GONE
                updateStarIcon()
                Pronouncer.autoSpeak(this, displayWord, currentDictTitle)
            }
        }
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
            val picks = manager.sentencePicks(this, sentence)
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

    /** 选中单词后先列出有该词条的词典，再进入卡片预览。 */
    private fun lookupWordForCard(word: String, sentence: String, surface: String) {
        io.execute {
            val found = manager.lookup(word)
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
            manager.stylesheet(dictId, href)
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

    /** 标题栏的「＋」：把对应词典的结果加入 Anki。 */
    private inner class AnkiBridge {
        @android.webkit.JavascriptInterface
        fun edAnki(index: String) {
            main.post { openAnkiPreview(index.toIntOrNull() ?: return@post) }
        }
    }

    private fun openAnkiPreview(index: Int) {
        val result = results.getOrNull(index) ?: return
        val word = currentWord ?: result.primaryKey
        val context = queryWord.takeIf { it != word }.orEmpty()
        openAnkiPreview(result, word, context)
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
            manager.stylesheet(result.dictId, href)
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

    private fun speak() {
        val word = currentWord ?: queryWord
        if (word.isNotBlank()) {
            Pronouncer.speakText(
                this,
                word,
                onUnavailable = { tag -> showTtsUnavailable(tag) },
                dictTitle = currentDictTitle
            )
        }
    }

    private fun showTtsUnavailable(tag: String) {
        val message = when {
            tag == Pronouncer.FAILED -> getString(R.string.tts_speak_failed)
            tag.isBlank() -> getString(R.string.tts_no_language)
            else -> getString(R.string.tts_unsupported, TtsLanguages.label(this, tag))
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    /** 无词典结果：只给蓝色的「在线翻译 xxx」入口。 */
    private fun showNotFound(word: String, error: String? = null) {
        currentWord = null
        currentDictId = null
        onlineSentence = word
        binding.scissorsAction.visibility =
            if (word.isNotBlank()) View.VISIBLE else View.GONE
        val engine = OnlineEngines.firstEnabled(this)
        val builder = SpannableStringBuilder()
        if (!error.isNullOrBlank()) {
            builder.append(getString(R.string.online_translate_failed, error))
        }
        if (engine != null) {
            if (builder.isNotEmpty()) builder.append("\n\n")
            val start = builder.length
            builder.append(getString(R.string.online_translate_word, word))
            builder.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) {
                    startOnlineTranslate(word, engine)
                }

                override fun updateDrawState(ds: TextPaint) {
                    ds.color = ContextCompat.getColor(this@ProcessTextActivity, R.color.accent)
                    ds.isUnderlineText = false
                }
            }, start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        } else if (builder.isEmpty()) {
            builder.append(getString(R.string.not_found, word))
        }
        binding.sheetMessage.text = builder
        binding.sheetMessage.movementMethod =
            if (engine != null) LinkMovementMethod.getInstance() else null
        binding.sheetMessage.highlightColor = Color.TRANSPARENT
        binding.sheetMessage.visibility = View.VISIBLE
        binding.sheetWeb.visibility = View.GONE
    }

    private fun startOnlineTranslate(word: String, engine: OnlineEngine) {
        binding.sheetMessage.movementMethod = null
        binding.sheetMessage.text = getString(R.string.online_translating, word)
        io.execute {
            val outcome = OnlineTranslator.translate(this, engine, word)
            main.post {
                if (isFinishing || isDestroyed) return@post
                outcome.onSuccess { showOnlineResult(word, engine, it) }
                    .onFailure { showNotFound(word, it.message ?: "") }
            }
        }
    }

    /** 在线翻译结果与词典条目一致：一个可折叠区块。 */
    private fun showOnlineResult(word: String, engine: OnlineEngine, markdown: String) {
        currentWord = word
        currentDictTitle = engine.name
        currentDictId = null
        onlineSentence = word
        binding.scissorsAction.visibility =
            if (word.isNotBlank()) View.VISIBLE else View.GONE
        binding.wordInput.setText(word)
        val result = LookupResult(
            dictId = "",
            dictTitle = engine.name,
            entries = listOf(LookupEntry(word, Markdown.toHtml(markdown))),
            format = "HTML"
        )
        val html = EntryRenderer.buildHtml(listOf(result))
        binding.sheetWeb.loadDataWithBaseURL(BASE_URL, html, "text/html", "utf-8", null)
        binding.sheetWeb.visibility = View.VISIBLE
        binding.sheetMessage.visibility = View.GONE
        updateStarIcon()
    }

    private fun updateStarIcon() {
        val word = currentWord ?: return
        io.execute {
            val favorite = db.isFavorite(word)
            main.post {
                if (isFinishing || isDestroyed) return@post
                binding.starAction.setImageResource(
                    if (favorite) R.drawable.ic_star_filled else R.drawable.ic_star
                )
                binding.starAction.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(
                        this,
                        if (favorite) R.color.accent else R.color.secondary
                    )
                )
                binding.starAction.contentDescription =
                    getString(if (favorite) R.string.unfavorite else R.string.favorite)
            }
        }
    }

    private fun toggleFavorite() {
        val word = currentWord ?: return
        io.execute {
            val favorite = db.toggleFavorite(word)
            main.post {
                updateStarIcon()
                Toast.makeText(
                    this,
                    if (favorite) R.string.favorited else R.string.unfavorited,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun openInApp() {
        val word = currentWord ?: queryWord
        if (word.isBlank()) {
            finish()
            return
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_WORD, word)
        )
        finish()
    }
}
