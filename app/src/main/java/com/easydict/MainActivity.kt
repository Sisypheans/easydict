package com.easydict

import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.PopupMenu
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.easydict.data.AppPrefs
import com.easydict.data.DictionaryManager
import com.easydict.data.HistoryDb
import com.easydict.data.OnlineEngines
import com.easydict.data.WordRecord
import com.easydict.databinding.ActivityMainBinding
import com.easydict.ui.EntryRenderer
import com.easydict.ui.SuggestionAdapter
import com.easydict.ui.Ui
import com.easydict.ui.WordAdapter
import com.easydict.tts.TtsAudioCache
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_WORD = "extra_word"
        private const val TAB_SEARCH = 0
        private const val TAB_FAVORITES = 1
        private const val TAB_SETTINGS = 2
        /** 查词页联想条数 */
        private const val SUGGEST_LIMIT = 30
        /** 自动检查更新的最短间隔 */
        private const val UPDATE_CHECK_INTERVAL = 24 * 60 * 60 * 1000L
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var dictManager: DictionaryManager
    private lateinit var db: HistoryDb

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var tab = TAB_SEARCH
    private var seenRevision = 0
    private var suggestToken = 0
    private var suggestRunnable: Runnable? = null
    /** 待弹出的键盘：窗口获得焦点后再处理 */
    private var pendingFocus = false

    private lateinit var suggestionAdapter: SuggestionAdapter
    private lateinit var wordAdapter: WordAdapter

    /** 收藏导出/导入：导出为 JSON，导入兼容单词字符串数组与完整记录数组。 */
    private val exportFavorites =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) writeFavorites(uri)
        }
    private val importFavorites =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) readFavorites(uri)
        }

    private val searchWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
            val query = s?.toString()?.trim().orEmpty()
            binding.clearButton.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
            if (tab == TAB_SEARCH) {
                if (query.isEmpty()) {
                    hideSuggestions()
                    loadHistory()
                } else {
                    scheduleSuggest(query)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        dictManager = DictionaryManager.get(this)
        db = HistoryDb(this)
        seenRevision = dictManager.revision
        // 启动时后台预热词库索引，首次查词无需等待解析
        dictManager.warmUp()
        // 清理超过 7 天的在线语音缓存
        val appContext = applicationContext
        io.execute { TtsAudioCache.prune(appContext) }

        setupSearch()
        setupTabs()
        setupList()

        val savedQuery = savedInstanceState?.getString("query").orEmpty()
        if (savedQuery.isNotEmpty()) {
            binding.searchInput.setText(savedQuery)
            binding.searchInput.setSelection(savedQuery.length)
        }
        // 主题切换会重建页面，恢复原来的标签页
        selectTab(savedInstanceState?.getInt("tab", TAB_SEARCH) ?: TAB_SEARCH)
        handleIntent(intent, savedInstanceState == null)
        maybeAutoCheckUpdate()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent, true)
    }

    override fun onResume() {
        super.onResume()
        if (dictManager.revision != seenRevision) {
            seenRevision = dictManager.revision
        }
        refreshCurrentTab()
        // 只要进入查词页就聚焦输入框并弹出键盘（不区分来源：冷启动、切 tab、结果页返回等）
        if (tab == TAB_SEARCH) {
            binding.searchInput.setSelection(binding.searchInput.text?.length ?: 0)
            focusSearch()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("query", binding.searchInput.text?.toString())
        outState.putInt("tab", tab)
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        io.shutdownNow()
        super.onDestroy()
    }

    override fun onBackPressed() {
        when {
            dismissSearchDropdown() -> Unit
            tab != TAB_SEARCH -> selectTab(TAB_SEARCH)
            else -> super.onBackPressed()
        }
    }

    /** 收起联想区域（有联想或无联想的空态/在线入口）；返回键与输入法预返回共用。 */
    private fun dismissSearchDropdown(): Boolean {
        val open = binding.suggestionList.visibility == View.VISIBLE ||
            binding.onlineTranslateEntry.visibility == View.VISIBLE
        if (!open) return false
        binding.searchInput.setText("")
        Ui.hideKeyboard(binding.searchInput)
        return true
    }

    private fun handleIntent(intent: Intent?, allowLookup: Boolean) {
        if (intent == null || !allowLookup) return
        val shared = if (intent.action == Intent.ACTION_SEND) {
            EntryRenderer.sanitizeSelection(intent.getCharSequenceExtra(Intent.EXTRA_TEXT))
        } else {
            ""
        }
        val word = shared.ifEmpty { intent.getStringExtra(EXTRA_WORD)?.trim().orEmpty() }
        if (word.isEmpty()) return
        intent.removeExtra(EXTRA_WORD)
        intent.removeExtra(Intent.EXTRA_TEXT)
        selectTab(TAB_SEARCH)
        binding.searchInput.setText(word)
        binding.searchInput.setSelection(word.length)
        openWord(word)
    }

    private fun setupSearch() {
        Ui.enableVisualWrap(binding.searchInput)
        binding.searchInput.addTextChangedListener(searchWatcher)
        // 键盘弹出时返回键先被输入法消费；拦截后同时收起键盘与联想区
        binding.searchInput.onBackKey = { dismissSearchDropdown() }
        binding.searchInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                submitSearch()
                true
            } else {
                false
            }
        }
        binding.clearButton.setOnClickListener {
            binding.searchInput.setText("")
            binding.searchInput.requestFocus()
        }
        binding.emptyAction.setOnClickListener {
            startActivity(Intent(this, DictManagerActivity::class.java))
        }

        suggestionAdapter = SuggestionAdapter { word ->
            binding.searchInput.setText(word)
            binding.searchInput.setSelection(word.length)
            hideSuggestions()
            openWord(word)
        }
        binding.suggestionList.layoutManager = LinearLayoutManager(this)
        binding.suggestionList.adapter = suggestionAdapter
        binding.suggestionList.maxHeight = Ui.dp(360)
        binding.onlineTranslateEntry.setOnClickListener { openOnlineTranslate() }
    }

    /** 联想为空时的「在线翻译」入口：有引擎直接带标记进结果页，没有则先去配置引擎。 */
    private fun openOnlineTranslate() {
        val query = binding.searchInput.text?.toString()?.trim().orEmpty()
        if (query.isEmpty()) return
        if (OnlineEngines.firstEnabled(this) == null) {
            startActivity(Intent(this, OnlineEnginesActivity::class.java))
            return
        }
        openWord(query, online = true)
    }

    private fun setupTabs() {
        binding.tabSearch.setOnClickListener { selectTab(TAB_SEARCH) }
        binding.tabFavorites.setOnClickListener { selectTab(TAB_FAVORITES) }
        binding.tabSettings.setOnClickListener { selectTab(TAB_SETTINGS) }
        binding.clearHistory.setOnClickListener { confirmClearHistory() }
        binding.ttsEntry.setOnClickListener {
            startActivity(Intent(this, TtsSettingsActivity::class.java))
        }
        binding.ankiEntry.setOnClickListener {
            startActivity(Intent(this, AnkiSettingsActivity::class.java))
        }
        binding.dictEntry.setOnClickListener {
            startActivity(Intent(this, DictManagerActivity::class.java))
        }
        binding.onlineEntry.setOnClickListener {
            startActivity(Intent(this, OnlineEnginesActivity::class.java))
        }
        binding.themeEntry.setOnClickListener { showThemeDialog() }
        binding.languageEntry.setOnClickListener {
            startActivity(Intent(this, LanguageSettingsActivity::class.java))
        }
        binding.aboutEntry.setOnClickListener {
            startActivity(Intent(this, AboutActivity::class.java))
        }
        binding.moreButton.setOnClickListener { showFavoritesMenu() }
    }

    private fun setupList() {
        wordAdapter = WordAdapter(
            onClick = { record -> openWord(record.word) },
            onAction = { record -> onListAction(record) }
        )
        binding.listView.layoutManager = LinearLayoutManager(this)
        binding.listView.adapter = wordAdapter
        // 历史与收藏的排序不同，切换标签时不要播放条目移动/重排动画。
        binding.listView.itemAnimator = null
    }

    private fun onListAction(record: WordRecord) {
        when (tab) {
            TAB_SEARCH -> {
                io.execute {
                    db.deleteHistory(record.word)
                    main.post { if (tab == TAB_SEARCH) loadHistory() }
                }
            }
            TAB_FAVORITES -> {
                io.execute {
                    db.removeFavorite(record.word)
                    main.post { if (tab == TAB_FAVORITES) loadFavorites() }
                }
            }
        }
    }

    private fun openWord(word: String, online: Boolean = false) {
        hideSuggestions()
        // 记录当前查询词：从结果页返回后仍保留在搜索框中
        if (binding.searchInput.text?.toString() != word) {
            binding.searchInput.setText(word)
        }
        binding.searchInput.setSelection(word.length)
        Ui.hideKeyboard(binding.searchInput)
        binding.searchInput.clearFocus()
        val intent = Intent(this, EntryActivity::class.java)
            .putExtra(EntryActivity.EXTRA_WORD, word)
        if (online) intent.putExtra(EntryActivity.EXTRA_AUTO_ONLINE, true)
        startActivity(intent)
    }

    private fun submitSearch() {
        val word = binding.searchInput.text?.toString()?.trim().orEmpty()
        if (word.isEmpty()) return
        openWord(word)
    }

    private fun scheduleSuggest(query: String) {
        suggestRunnable?.let { main.removeCallbacks(it) }
        if (!dictManager.hasEnabledDictionary()) {
            hideSuggestions()
            showEmptyState(getString(R.string.empty_no_dict), getString(R.string.import_dict))
            showOnlineEntry(query)
            return
        }
        val token = ++suggestToken
        val runnable = Runnable {
            io.execute {
                val suggestions = dictManager.suggestWithLemmas(this@MainActivity, query, SUGGEST_LIMIT)
                main.post {
                    if (token == suggestToken && tab == TAB_SEARCH) {
                        showSuggestions(suggestions, query)
                    }
                }
            }
        }
        suggestRunnable = runnable
        main.postDelayed(runnable, 150)
    }

    private fun showSuggestions(words: List<String>, query: String) {
        if (words.isEmpty()) {
            showEmptyState(getString(R.string.empty_suggestions), null)
            showOnlineEntry(query)
            return
        }
        suggestionAdapter.submitList(words)
        binding.onlineTranslateEntry.visibility = View.GONE
        binding.settingsContainer.visibility = View.GONE
        binding.listContainer.visibility = View.GONE
        binding.emptyContainer.visibility = View.GONE
        binding.suggestionList.visibility = View.VISIBLE
    }

    /** 没有任何联想时，在联想框下给出「在线翻译 xxx」入口。 */
    private fun showOnlineEntry(query: String) {
        val text = query.trim()
        if (text.isEmpty()) {
            binding.onlineTranslateEntry.visibility = View.GONE
            return
        }
        binding.onlineTranslateEntry.text =
            getString(R.string.online_translate_word, Ui.truncateForEntry(text))
        binding.onlineTranslateEntry.visibility = View.VISIBLE
    }

    private fun hideSuggestions() {
        suggestToken++
        suggestionAdapter.submitList(emptyList())
        binding.suggestionList.visibility = View.GONE
        binding.onlineTranslateEntry.visibility = View.GONE
    }

    private fun selectTab(newTab: Int) {
        tab = newTab
        updateTabStyles()
        hideSuggestions()
        binding.searchBar.visibility = if (newTab == TAB_SEARCH) View.VISIBLE else View.GONE
        if (newTab != TAB_SEARCH) {
            Ui.hideKeyboard(binding.searchInput)
            binding.searchInput.clearFocus()
        }
        when (newTab) {
            TAB_SEARCH -> {
                val query = binding.searchInput.text?.toString()?.trim().orEmpty()
                if (query.isEmpty()) {
                    loadHistory()
                } else if (dictManager.hasEnabledDictionary()) {
                    scheduleSuggest(query)
                } else {
                    showEmptyState(getString(R.string.empty_no_dict), getString(R.string.import_dict))
                }
                focusSearch()
            }
            TAB_FAVORITES -> loadFavorites()
            TAB_SETTINGS -> showSettings()
        }
    }

    /** 进入查词页即聚焦输入框，可以直接打字查词。 */
    private fun focusSearch() {
        binding.searchInput.requestFocus()
        pendingFocus = true
        // 冷启动时窗口还没拿到焦点，等 onWindowFocusChanged 再弹键盘
        if (hasWindowFocus()) showSearchKeyboard()
    }

    private fun showSearchKeyboard() {
        if (!pendingFocus) return
        pendingFocus = false
        binding.searchInput.post {
            val imm = getSystemService(InputMethodManager::class.java)
            imm?.showSoftInput(binding.searchInput, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) showSearchKeyboard()
    }

    private fun updateTabStyles() {
        val items = listOf(
            binding.tabSearch to TAB_SEARCH,
            binding.tabFavorites to TAB_FAVORITES,
            binding.tabSettings to TAB_SETTINGS
        )
        items.forEach { (view, itemTab) ->
            val selected = tab == itemTab
            view.imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, if (selected) R.color.accent else R.color.secondary)
            )
        }
        // 三点菜单只属于收藏页；查词页与设置页不显示
        binding.moreButton.visibility = if (tab == TAB_FAVORITES) View.VISIBLE else View.GONE
    }

    private fun refreshCurrentTab() {
        when (tab) {
            TAB_SEARCH -> {
                val query = binding.searchInput.text?.toString()?.trim().orEmpty()
                if (query.isEmpty()) loadHistory() else scheduleSuggest(query)
            }
            TAB_FAVORITES -> loadFavorites()
            TAB_SETTINGS -> showSettings()
        }
    }

    private fun loadHistory() {
        io.execute {
            val records = db.history()
            main.post {
                if (tab != TAB_SEARCH || binding.searchInput.text?.toString()?.trim().orEmpty().isNotEmpty()) return@post
                wordAdapter.mode = WordAdapter.Mode.HISTORY
                wordAdapter.submitList(records)
                if (records.isEmpty()) {
                    showEmptyState(getString(R.string.empty_history), null)
                } else {
                    showList(getString(R.string.count_items, records.size), clearHistory = true)
                }
            }
        }
    }

    private fun loadFavorites() {
        io.execute {
            val records = db.favorites()
            main.post {
                if (tab != TAB_FAVORITES) return@post
                wordAdapter.mode = WordAdapter.Mode.FAVORITE
                wordAdapter.submitList(records)
                if (records.isEmpty()) {
                    showEmptyState(getString(R.string.empty_favorites), null)
                } else {
                    showList(getString(R.string.count_words, records.size), clearHistory = false)
                }
            }
        }
    }

    private fun showList(countText: String, clearHistory: Boolean) {
        hideSuggestions()
        binding.settingsContainer.visibility = View.GONE
        binding.emptyContainer.visibility = View.GONE
        binding.listContainer.visibility = View.VISIBLE
        binding.listCount.text = countText
        binding.clearHistory.visibility = if (clearHistory) View.VISIBLE else View.GONE
    }

    private fun showSettings() {
        hideSuggestions()
        binding.listContainer.visibility = View.GONE
        binding.emptyContainer.visibility = View.GONE
        binding.settingsContainer.visibility = View.VISIBLE
        binding.themeValue.text = themeLabel()
    }

    private fun showEmptyState(text: String, action: String?) {
        hideSuggestions()
        binding.settingsContainer.visibility = View.GONE
        binding.listContainer.visibility = View.GONE
        binding.emptyContainer.visibility = View.VISIBLE
        binding.emptyText.text = text
        if (action.isNullOrEmpty()) {
            binding.emptyAction.visibility = View.GONE
        } else {
            binding.emptyAction.visibility = View.VISIBLE
            binding.emptyAction.text = action
        }
    }

    private fun confirmClearHistory() {
        AlertDialog.Builder(this)
            .setTitle(R.string.clear_history_title)
            .setMessage(R.string.clear_history_message)
            .setPositiveButton(R.string.confirm) { _, _ ->
                io.execute {
                    db.clearHistory()
                    main.post { if (tab == TAB_SEARCH) loadHistory() }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---------- 收藏菜单 ----------

    private fun showFavoritesMenu() {
        val popup = PopupMenu(this, binding.moreButton)
        popup.menuInflater.inflate(R.menu.menu_favorites, popup.menu)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_clear_favorites -> {
                    confirmClearFavorites()
                    true
                }
                R.id.action_export_favorites -> {
                    exportFavorites.launch("easydict-favorites.json")
                    true
                }
                R.id.action_import_favorites -> {
                    importFavorites.launch(arrayOf("application/json", "text/plain"))
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun confirmClearFavorites() {
        AlertDialog.Builder(this)
            .setTitle(R.string.clear_favorites_title)
            .setMessage(R.string.clear_favorites_message)
            .setPositiveButton(R.string.confirm) { _, _ ->
                io.execute {
                    db.clearFavorites()
                    main.post { if (tab == TAB_FAVORITES) loadFavorites() }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun writeFavorites(uri: Uri) {
        io.execute {
            val records = db.favorites(100_000)
            val array = JSONArray()
            records.forEach { record ->
                array.put(
                    JSONObject()
                        .put("word", record.word)
                        .put("time", record.time)
                )
            }
            val ok = runCatching {
                contentResolver.openOutputStream(uri)?.use {
                    it.write(array.toString().toByteArray())
                } ?: error(getString(R.string.error_write_file))
            }.isSuccess
            main.post {
                toast(
                    if (ok) getString(R.string.favorites_exported, records.size)
                    else getString(R.string.favorites_export_failed)
                )
            }
        }
    }

    private fun readFavorites(uri: Uri) {
        io.execute {
            val result = runCatching {
                val text = contentResolver.openInputStream(uri)
                    ?.bufferedReader()
                    ?.use { it.readText() }
                    ?: error(getString(R.string.error_read_file))
                val array = JSONArray(text)
                var added = 0
                for (index in 0 until array.length()) {
                    val item = array.opt(index)
                    val word = when (item) {
                        is JSONObject -> item.optString("word")
                        else -> item?.toString().orEmpty()
                    }.trim()
                    if (word.isEmpty()) continue
                    if (db.addFavorite(word)) added++
                }
                added
            }
            main.post {
                result.onSuccess { added ->
                    toast(getString(R.string.favorites_imported, added))
                    if (tab == TAB_FAVORITES) loadFavorites()
                }.onFailure { error ->
                    toast(getString(R.string.favorites_import_failed, error.message.orEmpty()))
                }
            }
        }
    }

    // ---------- 主题与更新 ----------

    private fun showThemeDialog() {
        val modes = intArrayOf(
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
            AppCompatDelegate.MODE_NIGHT_NO,
            AppCompatDelegate.MODE_NIGHT_YES
        )
        val labels = arrayOf(
            getString(R.string.theme_follow_system),
            getString(R.string.theme_light),
            getString(R.string.theme_dark)
        )
        val checked = modes.indexOf(AppPrefs.themeMode(this)).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(R.string.theme_settings)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                AppPrefs.setThemeMode(this, modes[which])
                AppCompatDelegate.setDefaultNightMode(modes[which])
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun themeLabel(): String = getString(
        when (AppPrefs.themeMode(this)) {
            AppCompatDelegate.MODE_NIGHT_NO -> R.string.theme_light
            AppCompatDelegate.MODE_NIGHT_YES -> R.string.theme_dark
            else -> R.string.theme_follow_system
        }
    )

    private fun maybeAutoCheckUpdate() {
        if (!AppPrefs.autoUpdate(this)) return
        val now = System.currentTimeMillis()
        if (now - AppPrefs.lastUpdateCheck(this) < UPDATE_CHECK_INTERVAL) return
        AppPrefs.setLastUpdateCheck(this, now)
        UpdateManager.check(this) { result ->
            if (isFinishing || isDestroyed) return@check
            if (result is UpdateManager.Result.Available) {
                UpdateUi.show(this, result.info)
            }
        }
    }

    private fun toast(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    }
}
