package com.easydict.ui

import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import androidx.appcompat.widget.AppCompatEditText

/**
 * 可在输入法处理返回键之前拦截 BACK 的输入框。
 *
 * 键盘弹出时系统会把返回键先交给输入法收起键盘，Activity 的 onBackPressed 收不到；
 * 通过 [onBackKey] 可以在这时一并收起联想区，返回 true 表示已消费本次返回键。
 */
class BackAwareEditText @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.editTextStyle
) : AppCompatEditText(context, attrs, defStyleAttr) {

    var onBackKey: (() -> Boolean)? = null

    private var backConsumed = false

    override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    backConsumed = onBackKey?.invoke() == true
                    if (backConsumed) return true
                }
                KeyEvent.ACTION_UP -> if (backConsumed) {
                    backConsumed = false
                    return true
                }
            }
        }
        return super.onKeyPreIme(keyCode, event)
    }
}
