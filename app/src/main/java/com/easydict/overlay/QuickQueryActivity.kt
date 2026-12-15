package com.easydict.overlay

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.easydict.EntryActivity
import com.easydict.OnlineEnginesActivity
import com.easydict.R
import com.easydict.data.DictionaryManager
import com.easydict.data.OnlineEngines
import com.easydict.databinding.OverlayQueryBinding
import com.easydict.ui.SuggestionAdapter
import com.easydict.ui.Ui
import java.util.concurrent.Executors

/**
 * 快捷开关触发的全屏查词。
 *
 * 用透明 Activity 铺满屏幕，不占用通知栏、不携带应用任务栈，也不申请悬浮窗权限；
 * 系统侧滑返回直接生效：搜索蒙版页再返回一次即关闭，交还给唤起查词之前的应用。
 * 输入回车后直接跳转 [EntryActivity] 展示结果，与 App 内结果页完全一致。
 */
class QuickQueryActivity : AppCompatActivity() {

    companion object {
        private const val SUGGEST_LIMIT = 15

        fun intent(context: Context): Intent =
            Intent(context, QuickQueryActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }

    private lateinit var binding: OverlayQueryBinding
    private lateinit var manager: DictionaryManager

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private lateinit var suggestionAdapter: SuggestionAdapter

    private var suggestRunnable: Runnable? = null
    private var suggestToken = 0
    private var dismissing = false

    /** 点词条内跳转时回填输入框，避免触发输入联想 */
    private var updatingInput = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = OverlayQueryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        manager = DictionaryManager.get(this)

        // 内容铺到状态栏下面，蒙版背景仍然覆盖整屏
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.overlayRoot) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(0, bars.top, 0, 0)
            insets
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                dismissAnimated()
            }
        })

        // 点击蒙版空白处关闭
        binding.overlaySearchLayer.setOnClickListener { dismissAnimated() }
        binding.overlaySuggestions.maxHeight = Ui.dp(300)

        suggestionAdapter = SuggestionAdapter { word ->
            updatingInput = true
            binding.overlayInput.setText(word)
            binding.overlayInput.setSelection(word.length)
            updatingInput = false
            hideSuggestions()
            openEntry(word)
        }.also {
            binding.overlaySuggestions.layoutManager = LinearLayoutManager(this)
            binding.overlaySuggestions.adapter = it
        }

        binding.overlayClose.setOnClickListener { dismissAnimated() }
        Ui.enableVisualWrap(binding.overlayInput)
        binding.overlayInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (updatingInput) return
                scheduleSuggest(s?.toString().orEmpty())
            }
        })
        binding.overlayInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                openEntry(binding.overlayInput.text.toString())
                true
            } else {
                false
            }
        }
        binding.overlayOnlineEntry.setOnClickListener { openOnlineTranslate() }

        focusInput()
        animateIn()
    }

    /** 蒙版整体淡入，搜索卡片从上方轻落入位。 */
    private fun animateIn() {
        binding.overlayRoot.alpha = 0f
        binding.overlayRoot.animate()
            .alpha(1f)
            .setDuration(160)
            .setInterpolator(PathInterpolator(0.2f, 0f, 0f, 1f))
            .start()
        binding.overlaySearchCard.post {
            binding.overlaySearchCard.translationY = -Ui.dp(14).toFloat()
            binding.overlaySearchCard.animate()
                .translationY(0f)
                .setDuration(220)
                .setInterpolator(PathInterpolator(0.05f, 0.7f, 0.1f, 1f))
                .start()
        }
    }

    /** 关闭时整体淡出并轻微上移，动画结束再收窗口，避免系统默认转场的突兀感。 */
    private fun dismissAnimated() {
        if (dismissing) return
        dismissing = true
        hideKeyboard()
        binding.overlaySearchCard.animate()
            .translationY(-Ui.dp(18).toFloat())
            .setDuration(180)
            .setInterpolator(PathInterpolator(0.3f, 0f, 1f, 1f))
            .start()
        binding.overlayRoot.animate()
            .alpha(0f)
            .setDuration(180)
            .withEndAction {
                finish()
                overridePendingTransition(0, 0)
            }
            .start()
    }

    override fun onDestroy() {
        suggestRunnable?.let { main.removeCallbacks(it) }
        main.removeCallbacksAndMessages(null)
        io.shutdownNow()
        super.onDestroy()
    }

    private fun openEntry(word: String, online: Boolean = false) {
        val query = word.trim()
        if (query.isEmpty()) return
        hideSuggestions()
        hideKeyboard()
        val intent = Intent(this, EntryActivity::class.java)
            .putExtra(EntryActivity.EXTRA_WORD, query)
        if (online) intent.putExtra(EntryActivity.EXTRA_AUTO_ONLINE, true)
        startActivity(intent)
    }

    /** 联想为空时的「在线翻译」入口：有引擎直接带标记进结果页，没有则先去配置引擎。 */
    private fun openOnlineTranslate() {
        val query = binding.overlayInput.text?.toString()?.trim().orEmpty()
        if (query.isEmpty()) return
        if (OnlineEngines.firstEnabled(this) == null) {
            startActivity(Intent(this, OnlineEnginesActivity::class.java))
            return
        }
        openEntry(query, online = true)
    }

    private fun focusInput() {
        binding.overlayInput.requestFocus()
        showKeyboard()
        binding.overlayInput.postDelayed({ showKeyboard() }, 400)
    }

    private fun showKeyboard() {
        binding.overlayInput.requestFocus()
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.showSoftInput(binding.overlayInput, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard() {
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(binding.overlayInput.windowToken, 0)
        binding.overlayInput.clearFocus()
    }

    private fun scheduleSuggest(query: String) {
        suggestRunnable?.let { main.removeCallbacks(it) }
        if (query.isBlank()) {
            hideSuggestions()
            return
        }
        val token = ++suggestToken
        val runnable = Runnable {
            io.execute {
                val suggestions = manager.suggestWithLemmas(this@QuickQueryActivity, query, SUGGEST_LIMIT)
                main.post {
                    if (token == suggestToken && !isFinishing) showSuggestions(suggestions, query)
                }
            }
        }
        suggestRunnable = runnable
        main.postDelayed(runnable, 140)
    }

    private fun showSuggestions(words: List<String>, query: String) {
        if (words.isEmpty()) {
            hideSuggestions()
            showOnlineEntry(query)
            return
        }
        suggestionAdapter.submitList(words)
        binding.overlayOnlineEntry.visibility = View.GONE
        binding.overlaySuggestions.visibility = View.VISIBLE
    }

    /** 没有任何联想时，在联想框下给出「在线翻译 xxx」入口。 */
    private fun showOnlineEntry(query: String) {
        val text = query.trim()
        if (text.isEmpty()) {
            binding.overlayOnlineEntry.visibility = View.GONE
            return
        }
        binding.overlayOnlineEntry.text =
            getString(R.string.online_translate_word, Ui.truncateForEntry(text))
        binding.overlayOnlineEntry.visibility = View.VISIBLE
    }

    private fun hideSuggestions() {
        suggestToken++
        suggestionAdapter.submitList(emptyList())
        binding.overlaySuggestions.visibility = View.GONE
        binding.overlayOnlineEntry.visibility = View.GONE
    }
}
