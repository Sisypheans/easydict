package com.easydict.ui

import android.content.Context
import android.content.res.Resources
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import com.easydict.R
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object Ui {

    /** Result-page title: show at most this many lines, overflow scrolls vertically. */
    private const val TITLE_MAX_LINES = 5

    /**
     * Wrap long text visually without making the field multi-line to the IME: this is
     * how AOSP's TextView implements "not single line". The input type keeps no
     * TYPE_TEXT_FLAG_MULTI_LINE flag, so Enter still fires the IME search action
     * instead of inserting a newline.
     *
     * @param maxLines display cap; [Int.MAX_VALUE] keeps the field growing freely.
     */
    fun enableVisualWrap(input: EditText, maxLines: Int = Int.MAX_VALUE) {
        input.setHorizontallyScrolling(false)
        input.maxLines = maxLines
    }

    fun dp(value: Int): Int =
        (value * Resources.getSystem().displayMetrics.density + 0.5f).toInt()

    /**
     * 结果页标题的原地编辑：平时是不可编辑的文本，长按进入编辑态并获得焦点，
     * 点键盘搜索键提交新词（回调 onCommit）；焦点移开则恢复原标题不查询。
     */
    fun bindInlineTitleEdit(input: EditText, getWord: () -> String, onCommit: (String) -> Unit) {
        var original = ""
        var editing = false
        enableVisualWrap(input, TITLE_MAX_LINES)
        input.isFocusable = false
        input.isFocusableInTouchMode = false
        input.imeOptions = EditorInfo.IME_ACTION_SEARCH

        fun exitEdit(commit: Boolean) {
            // clearFocus 会回调焦点变化，需先退出编辑态避免重入后被当成"取消"
            if (!editing) return
            editing = false
            val value = input.text.toString().trim()
            input.isFocusable = false
            input.isFocusableInTouchMode = false
            hideKeyboard(input)
            input.clearFocus()
            if (commit && value.isNotEmpty() && value != original) {
                onCommit(value)
            } else {
                input.setText(original)
            }
        }

        input.setOnLongClickListener {
            original = getWord()
            if (original.isBlank()) return@setOnLongClickListener true
            editing = true
            input.isFocusable = true
            input.isFocusableInTouchMode = true
            // 编辑时保持多行，长查询词可完整查看和修改；回车提交由下方监听负责
            input.requestFocus()
            input.setSelection(input.text.length)
            val imm =
                input.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            true
        }
        input.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                exitEdit(commit = true)
                true
            } else {
                false
            }
        }
        input.setOnKeyListener { _, keyCode, event ->
            // 部分输入法不走 IME 动作，直接派发回车键
            if (keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN) {
                exitEdit(commit = true)
                true
            } else {
                false
            }
        }
        input.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) exitEdit(commit = false)
        }
    }

    fun hideKeyboard(view: View) {
        val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    fun relativeTime(context: Context, time: Long): String {
        val now = System.currentTimeMillis()
        val diff = now - time
        if (diff < 60_000L) return context.getString(R.string.time_just_now)
        if (diff < 3_600_000L) {
            return context.getString(R.string.time_minutes_ago, diff / 60_000L)
        }

        val target = Calendar.getInstance().apply { timeInMillis = time }
        val today = Calendar.getInstance()
        val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }

        fun sameDay(a: Calendar, b: Calendar) =
            a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
                a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)

        val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
        return when {
            sameDay(target, today) ->
                context.getString(R.string.time_today, timeFormat.format(Date(time)))
            sameDay(target, yesterday) ->
                context.getString(R.string.time_yesterday, timeFormat.format(Date(time)))
            target.get(Calendar.YEAR) == today.get(Calendar.YEAR) ->
                SimpleDateFormat(
                    context.getString(R.string.time_date_pattern),
                    Locale.getDefault()
                ).format(Date(time))
            else -> SimpleDateFormat(
                context.getString(R.string.time_date_pattern_year),
                Locale.getDefault()
            ).format(Date(time))
        }
    }

    /** 在线翻译入口展示的查询词：超过 16 个字符时截断并加省略号。 */
    fun truncateForEntry(text: String, maxChars: Int = 16): String {
        if (text.codePointCount(0, text.length) <= maxChars) return text
        val end = text.offsetByCodePoints(0, maxChars)
        return text.substring(0, end) + "…"
    }

    fun formatSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }
}
