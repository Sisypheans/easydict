package com.easydict.ui

import android.content.Context
import android.util.AttributeSet
import android.view.ViewGroup

/**
 * 轻量流式布局：子视图从左到右排列，超出宽度自动换行。
 *
 * 句子选词用它排布单词胶囊，等价于 Google FlexboxLayout 的 wrap 行为，
 * 但无需引入额外依赖。
 */
class FlowLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : ViewGroup(context, attrs) {

    var horizontalSpacing: Int = Ui.dp(6)
    var verticalSpacing: Int = Ui.dp(6)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val innerWidth = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        var rowWidth = 0
        var rowHeight = 0
        var totalHeight = paddingTop + paddingBottom
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == GONE) continue
            measureChild(
                child,
                MeasureSpec.makeMeasureSpec(innerWidth, MeasureSpec.AT_MOST),
                heightMeasureSpec
            )
            val childWidth = child.measuredWidth
            val childHeight = child.measuredHeight
            if (rowWidth > 0 && rowWidth + horizontalSpacing + childWidth > innerWidth) {
                totalHeight += rowHeight + verticalSpacing
                rowWidth = 0
                rowHeight = 0
            }
            rowWidth += (if (rowWidth > 0) horizontalSpacing else 0) + childWidth
            rowHeight = maxOf(rowHeight, childHeight)
        }
        totalHeight += rowHeight
        setMeasuredDimension(width, resolveSize(totalHeight, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val innerWidth = (r - l - paddingLeft - paddingRight).coerceAtLeast(0)
        var x = paddingLeft
        var y = paddingTop
        var rowHeight = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == GONE) continue
            val childWidth = child.measuredWidth
            val childHeight = child.measuredHeight
            if (x > paddingLeft && x + childWidth > paddingLeft + innerWidth) {
                x = paddingLeft
                y += rowHeight + verticalSpacing
                rowHeight = 0
            }
            child.layout(x, y, x + childWidth, y + childHeight)
            x += childWidth + horizontalSpacing
            rowHeight = maxOf(rowHeight, childHeight)
        }
    }
}
