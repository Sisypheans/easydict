package com.easydict.ui

import android.content.Context
import android.util.AttributeSet
import androidx.recyclerview.widget.RecyclerView

/**
 * RecyclerView with an optional maximum height, used by the floating suggestion list.
 */
class MaxHeightRecyclerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : RecyclerView(context, attrs, defStyleAttr) {

    var maxHeight: Int = 0

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        if (maxHeight > 0) {
            val spec = MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST)
            super.onMeasure(widthSpec, spec)
        } else {
            super.onMeasure(widthSpec, heightSpec)
        }
    }
}
