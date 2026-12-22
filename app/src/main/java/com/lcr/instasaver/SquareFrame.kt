package com.lcr.instasaver

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/** 정사각형 그리드 셀 */
class SquareFrame @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : FrameLayout(ctx, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, widthMeasureSpec)
    }
}
