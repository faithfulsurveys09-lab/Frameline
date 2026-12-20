package com.example.frameline

import android.content.Context
import android.util.AttributeSet
import android.view.TextureView

/** TextureView that keeps a fixed aspect ratio (letterboxed inside its parent). */
class AutoFitTextureView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyle: Int = 0
) : TextureView(context, attrs, defStyle) {

    private var ratioW = 0
    private var ratioH = 0

    fun setAspectRatio(w: Int, h: Int) {
        ratioW = w; ratioH = h
        requestLayout()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        super.onMeasure(widthSpec, heightSpec)
        val w = MeasureSpec.getSize(widthSpec)
        val h = MeasureSpec.getSize(heightSpec)
        if (ratioW == 0 || ratioH == 0) {
            setMeasuredDimension(w, h)
        } else if (w * ratioH > h * ratioW) {
            setMeasuredDimension(h * ratioW / ratioH, h)
        } else {
            setMeasuredDimension(w, w * ratioH / ratioW)
        }
    }
}
