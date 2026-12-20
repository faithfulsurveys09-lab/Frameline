package com.example.frameline

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.sqrt

/** Thirds grid, safe area, centre cross and 2.39:1 mask. */
class GuidesView @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : View(c, a) {
    var mode = 0
        set(v) { field = v; invalidate() }

    private val dp = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xB0FFFFFF.toInt(); strokeWidth = 1.2f * dp; style = Paint.Style.STROKE
    }
    private val shade = Paint().apply { color = 0xAA000000.toInt() }

    fun label() = arrayOf("OFF", "THIRDS", "SAFE", "2.39:1")[mode]

    override fun onDraw(canvas: Canvas) {
        if (mode == 0) return
        val w = width.toFloat(); val h = height.toFloat()
        for (i in 1..2) {
            canvas.drawLine(w * i / 3, 0f, w * i / 3, h, line)
            canvas.drawLine(0f, h * i / 3, w, h * i / 3, line)
        }
        if (mode >= 2) {
            canvas.drawRect(w * 0.05f, h * 0.05f, w * 0.95f, h * 0.95f, line)
            val cx = w / 2; val cy = h / 2; val s = 8 * dp
            canvas.drawLine(cx - s, cy, cx + s, cy, line)
            canvas.drawLine(cx, cy - s, cx, cy + s, line)
        }
        if (mode == 3) {
            val frameH = w / 2.39f
            if (frameH < h) {
                val m = (h - frameH) / 2
                canvas.drawRect(0f, 0f, w, m, shade)
                canvas.drawRect(0f, h - m, w, h, shade)
            }
        }
    }
}

/** Overexposure warning drawn as a checker pattern over blown-out areas. */
class ZebraView @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : View(c, a) {
    private var cols = 0
    private var rows = 0
    private var hot: BooleanArray? = null
    private val paint = Paint().apply { color = 0x99FFFFFF.toInt() }

    fun setData(cols: Int, rows: Int, hot: BooleanArray?) {
        this.cols = cols; this.rows = rows; this.hot = hot
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val h = hot ?: return
        if (cols == 0 || rows == 0) return
        val cw = width.toFloat() / cols
        val ch = height.toFloat() / rows
        for (r in 0 until rows) for (c in 0 until cols) {
            if (h[r * cols + c] && (r + c) % 2 == 0) {
                canvas.drawRect(c * cw, r * ch, (c + 1) * cw, (r + 1) * ch, paint)
            }
        }
    }
}

/** Luma histogram (64 bins). */
class HistogramView @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : View(c, a) {
    private var bins = FloatArray(64)
    private val bar = Paint().apply { color = 0xCCFFFFFF.toInt() }
    private val bg = Paint().apply { color = 0x66000000 }

    fun setBins(src: IntArray) {
        val mx = (src.maxOrNull() ?: 1).coerceAtLeast(1).toFloat()
        bins = FloatArray(src.size) { sqrt(src[it] / mx) }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bg)
        val bw = width.toFloat() / bins.size
        for (i in bins.indices) {
            val h = bins[i] * height
            canvas.drawRect(i * bw, height - h, (i + 1) * bw - 0.5f, height.toFloat(), bar)
        }
    }
}

/** Horizon level: turns green when the phone is within 1 degree of level. */
class LevelView @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : View(c, a) {
    var tilt = 0f
        set(v) { field = v; invalidate() }

    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2.5f * dp }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val half = width * 0.09f
        paint.color = if (abs(tilt) < 1f) 0xFF3DDC84.toInt() else 0xCCFFFFFF.toInt()
        canvas.save()
        canvas.rotate(tilt, cx, cy)
        canvas.drawLine(cx - half, cy, cx - half * 0.3f, cy, paint)
        canvas.drawLine(cx + half * 0.3f, cy, cx + half, cy, paint)
        canvas.restore()
    }
}
