package com.easydict.ui

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.easydict.data.SentencePick
import com.easydict.databinding.DialogWordPickerBinding

/**
 * 句子选词弹窗：按原文顺序展示去标点后的单词胶囊。
 *
 * 有词条结果的单词统一使用同一种颜色，查不到的单词使用灰色且不可点击，
 * 让用户可以快速定位并点击想加入 Anki 的单词。
 */
object WordPickerDialog {

    private const val CHIP_BACKGROUND = 0xFFE8F0FE.toInt()
    private const val CHIP_TEXT = 0xFF1967D2.toInt()
    private const val MISSING_BACKGROUND = 0xFFF4F5F7.toInt()
    private const val MISSING_TEXT = 0xFF8A8F98.toInt()

    fun show(
        activity: AppCompatActivity,
        picks: List<SentencePick>,
        onPick: (SentencePick) -> Unit
    ) {
        if (picks.isEmpty()) return
        val binding = DialogWordPickerBinding.inflate(activity.layoutInflater)
        picks.forEach { pick ->
            binding.wordContainer.addView(chip(activity, pick) { onPick(pick) })
        }

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(binding.root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.32f)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            val width = (activity.resources.displayMetrics.widthPixels - Ui.dp(40))
                .coerceAtLeast(Ui.dp(240))
            setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        binding.pickerRoot.setOnClickListener { dialog.dismiss() }
        binding.pickerCard.setOnClickListener { }
        binding.pickerCancel.setOnClickListener { dialog.dismiss() }
        dialog.show()

        // 长句可能排出很多行，限制弹窗高度并让内容滚动
        val maxHeight = (activity.resources.displayMetrics.heightPixels * 0.58f).toInt()
        binding.wordContainer.post {
            if (binding.wordContainer.height > maxHeight) {
                binding.pickerScroll.layoutParams =
                    binding.pickerScroll.layoutParams.apply { height = maxHeight }
                binding.pickerScroll.requestLayout()
            }
        }
    }

    private fun chip(
        context: Context,
        pick: SentencePick,
        onClick: () -> Unit
    ): TextView {
        val shape = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = Ui.dp(16).toFloat()
            setColor(if (pick.found) CHIP_BACKGROUND else MISSING_BACKGROUND)
        }
        return TextView(context).apply {
            text = pick.surface.ifBlank { pick.word }
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (pick.found) CHIP_TEXT else MISSING_TEXT)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(Ui.dp(12), Ui.dp(7), Ui.dp(12), Ui.dp(7))
            if (pick.found) {
                background = RippleDrawable(ColorStateList.valueOf(0x1F000000), shape, null)
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
            } else {
                background = shape
            }
        }
    }
}
