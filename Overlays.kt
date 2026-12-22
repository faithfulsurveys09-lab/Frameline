package com.example.frameline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.AttributeSet
import android.util.Log
import android.view.Surface
import android.view.View
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.SegmentationMask
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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

/** Boxes around detected faces (coordinates are 0..1, top-left origin). The locked face is amber. */
class FaceBoxView @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : View(c, a) {
    private var boxes: List<RectF> = emptyList()
    private var lockedIdx = -1
    private val dp = resources.displayMetrics.density
    private val normal = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0xFF35D0BA.toInt(); strokeWidth = 2f * dp
    }
    private val locked = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0xFFFFC107.toInt(); strokeWidth = 3f * dp
    }

    fun setFaces(b: List<RectF>, lockedIndex: Int) {
        boxes = b; lockedIdx = lockedIndex
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        for ((i, r) in boxes.withIndex()) {
            canvas.drawRoundRect(r.left * w, r.top * h, r.right * w, r.bottom * h, 6 * dp, 6 * dp,
                if (i == lockedIdx) locked else normal)
        }
    }
}

/** Scrolling sound-level bars (newest on the right). Values are 0..1. */
class AudioMeterView @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : View(c, a) {
    private val hist = FloatArray(32)
    private val bg = Paint().apply { color = 0x66000000 }
    private val ok = Paint().apply { color = 0xFF3DDC84.toInt() }
    private val warm = Paint().apply { color = 0xFFFFC107.toInt() }
    private val hot = Paint().apply { color = 0xFFE5484D.toInt() }

    fun push(v: Float) {
        System.arraycopy(hist, 1, hist, 0, hist.size - 1)
        hist[hist.size - 1] = v.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, bg)
        val bw = w / hist.size
        for (i in hist.indices) {
            val v = hist[i]
            val p = when { v > 0.92f -> hot; v > 0.75f -> warm; else -> ok }
            val bh = v * h
            canvas.drawRect(i * bw + 1f, h - bh, (i + 1) * bw - 1f, h, p)
        }
    }
}

/**
 * Background-blur ("portrait") pipeline.
 *
 * Camera -> OpenGL (external texture) -> shader that blurs everything except the person
 * (mask comes from ML Kit selfie segmentation) -> preview surface and, while recording, the
 * MediaRecorder surface. Also supports grabbing a still from the processed frame.
 *
 * Output is always "upright for the current landscape orientation", so the recorder needs
 * no orientation hint when this pipeline is used.
 */
class PortraitRenderer(private val camW: Int, private val camH: Int) {

    private val thread = HandlerThread("portrait-gl").apply { start() }
    private val handler = Handler(thread.looper)

    // EGL
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var previewSurf: EGLSurface = EGL14.EGL_NO_SURFACE
    private var recSurf: EGLSurface = EGL14.EGL_NO_SURFACE
    private var recW = 0
    private var recH = 0
    private var outW = 0
    private var outH = 0

    // GL objects
    private var program = 0
    private var aPos = 0
    private var aUv = 0
    private var uTexMatrix = 0
    private var uCam = 0
    private var uMask = 0
    private var uBlur = 0
    private var uHasMask = 0
    private var uAspect = 0
    private var uLock = 0
    private var camTexId = 0
    private var maskTex = 0
    private var fbo = 0
    private var fboTex = 0

    private var camST: SurfaceTexture? = null
    private var camSurface: Surface? = null
    val inputSurface: Surface get() = camSurface!!

    private val stMatrix = FloatArray(16)
    private val mvp = FloatArray(16)
    private val tmpA = FloatArray(16)
    private val tmpB = FloatArray(16)

    private val posBuf: FloatBuffer = floatBuf(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val uvBuf: FloatBuffer = floatBuf(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))

    // Segmentation
    private val segW = 256
    private val segH = 144
    private val segBuf: ByteBuffer = ByteBuffer.allocateDirect(segW * segH * 4).order(ByteOrder.nativeOrder())
    private val segBmp: Bitmap = Bitmap.createBitmap(segW, segH, Bitmap.Config.ARGB_8888)
    private var segmenter: Segmenter? = null
    @Volatile private var segBusy = false
    private var lastSegMs = 0L
    private class MaskData(val bytes: ByteArray, val w: Int, val h: Int)
    @Volatile private var maskData: MaskData? = null
    @Volatile private var maskDirty = false
    private var hasMask = false

    // Controls (set from the UI thread)
    @Volatile var blur = 0.015f
    @Volatile var flip = false
    @Volatile var rotation = Surface.ROTATION_90
    @Volatile private var lockOn = false
    @Volatile private var lockCx = 0.5f
    @Volatile private var lockCy = 0.5f
    @Volatile private var lockRx = 0.2f
    @Volatile private var snapshotCb: ((Bitmap?) -> Unit)? = null
    @Volatile private var released = false

    private fun floatBuf(a: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(a); position(0)
        }

    fun setLock(on: Boolean, cx: Float, cy: Float, rx: Float) {
        lockOn = on; lockCx = cx; lockCy = cy; lockRx = rx
    }

    fun takeSnapshot(cb: (Bitmap?) -> Unit) { snapshotCb = cb }

    /** Blocks until GL is ready. Returns the Surface the camera must render into. */
    fun start(preview: SurfaceTexture, outW: Int, outH: Int, rotation: Int): Surface {
        this.rotation = rotation
        var err: Throwable? = null
        val latch = CountDownLatch(1)
        handler.post {
            try { initGl(preview, outW, outH) } catch (t: Throwable) { err = t }
            latch.countDown()
        }
        if (!latch.await(4, TimeUnit.SECONDS)) throw IllegalStateException("GL init timed out")
        err?.let { throw it }
        return inputSurface
    }

    fun setRecorderSurface(s: Surface, w: Int, h: Int) {
        val latch = CountDownLatch(1)
        handler.post {
            try {
                destroyRecSurface()
                recSurf = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, s, intArrayOf(EGL14.EGL_NONE), 0)
                recW = w; recH = h
            } catch (t: Throwable) { Log.e(TAG, "rec surface", t) }
            latch.countDown()
        }
        latch.await(2, TimeUnit.SECONDS)
    }

    /** Blocks until the recorder surface is detached (safe to stop the MediaRecorder afterwards). */
    fun clearRecorderSurface() {
        val latch = CountDownLatch(1)
        handler.post { destroyRecSurface(); latch.countDown() }
        latch.await(2, TimeUnit.SECONDS)
    }

    private fun destroyRecSurface() {
        if (recSurf != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(eglDisplay, previewSurf, previewSurf, eglContext)
            EGL14.eglDestroySurface(eglDisplay, recSurf)
            recSurf = EGL14.EGL_NO_SURFACE
        }
    }

    fun release() {
        val latch = CountDownLatch(1)
        handler.post {
            released = true
            try { segmenter?.close() } catch (_: Throwable) {}
            try { camST?.setOnFrameAvailableListener(null) } catch (_: Throwable) {}
            try { camSurface?.release() } catch (_: Throwable) {}
            try { camST?.release() } catch (_: Throwable) {}
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (recSurf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, recSurf)
                if (previewSurf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, previewSurf)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglReleaseThread()
            }
            recSurf = EGL14.EGL_NO_SURFACE; previewSurf = EGL14.EGL_NO_SURFACE
            latch.countDown()
        }
        latch.await(2, TimeUnit.SECONDS)
        thread.quitSafely()
    }

    // ------------------------------------------------------------------ GL setup

    private fun initGl(preview: SurfaceTexture, w: Int, h: Int) {
        outW = w; outH = h
        preview.setDefaultBufferSize(w, h)

        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)) throw RuntimeException("eglInitialize failed")
        val attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGLExt.EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, attrs, 0, cfgs, 0, 1, n, 0)
        eglConfig = cfgs[0] ?: throw RuntimeException("No EGL config")
        eglContext = EGL14.eglCreateContext(
            eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        previewSurf = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, preview, intArrayOf(EGL14.EGL_NONE), 0)
        if (!EGL14.eglMakeCurrent(eglDisplay, previewSurf, previewSurf, eglContext))
            throw RuntimeException("eglMakeCurrent failed")

        program = buildProgram(VERTEX, FRAGMENT)
        aPos = GLES20.glGetAttribLocation(program, "aPos")
        aUv = GLES20.glGetAttribLocation(program, "aUv")
        uTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix")
        uCam = GLES20.glGetUniformLocation(program, "uCam")
        uMask = GLES20.glGetUniformLocation(program, "uMask")
        uBlur = GLES20.glGetUniformLocation(program, "uBlur")
        uHasMask = GLES20.glGetUniformLocation(program, "uHasMask")
        uAspect = GLES20.glGetUniformLocation(program, "uAspect")
        uLock = GLES20.glGetUniformLocation(program, "uLock")

        val t = IntArray(3)
        GLES20.glGenTextures(3, t, 0)
        camTexId = t[0]; maskTex = t[1]; fboTex = t[2]

        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTexId)
        texParams(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex)
        texParams(GLES20.GL_TEXTURE_2D)

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex)
        texParams(GLES20.GL_TEXTURE_2D)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, segW, segH, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        val f = IntArray(1)
        GLES20.glGenFramebuffers(1, f, 0)
        fbo = f[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D, fboTex, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)

        val st = SurfaceTexture(camTexId)
        st.setDefaultBufferSize(camW, camH)
        st.setOnFrameAvailableListener({ drawFrame() }, handler)
        camST = st
        camSurface = Surface(st)

        val opts = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.STREAM_MODE)
            .enableRawSizeMask()
            .build()
        segmenter = Segmentation.getClient(opts)
    }

    private fun texParams(target: Int) {
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun buildProgram(vs: String, fs: String): Int {
        val v = compile(GLES20.GL_VERTEX_SHADER, vs)
        val f = compile(GLES20.GL_FRAGMENT_SHADER, fs)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, v); GLES20.glAttachShader(p, f)
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("Link failed: " + GLES20.glGetProgramInfoLog(p))
        return p
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("Shader failed: " + GLES20.glGetShaderInfoLog(s))
        return s
    }

    // ------------------------------------------------------------------ drawing

    private fun computeMatrix() {
        // Rotate the "natural upright" image into landscape for the current display rotation.
        val rot = tmpA
        android.opengl.Matrix.setIdentityM(rot, 0)
        when (rotation) {
            Surface.ROTATION_90 -> { rot[0] = 0f; rot[1] = -1f; rot[4] = 1f; rot[5] = 0f; rot[12] = 0f; rot[13] = 1f }
            Surface.ROTATION_270 -> { rot[0] = 0f; rot[1] = 1f; rot[4] = -1f; rot[5] = 0f; rot[12] = 1f; rot[13] = 0f }
            Surface.ROTATION_180 -> { rot[0] = -1f; rot[5] = -1f; rot[12] = 1f; rot[13] = 1f }
        }
        val full = tmpB
        if (flip) {
            val r180 = FloatArray(16)
            android.opengl.Matrix.setIdentityM(r180, 0)
            r180[0] = -1f; r180[5] = -1f; r180[12] = 1f; r180[13] = 1f
            android.opengl.Matrix.multiplyMM(full, 0, rot, 0, r180, 0)
        } else {
            System.arraycopy(rot, 0, full, 0, 16)
        }
        android.opengl.Matrix.multiplyMM(mvp, 0, stMatrix, 0, full, 0)
    }

    private fun drawQuad(blurAmount: Float) {
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTexId)
        GLES20.glUniform1i(uCam, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex)
        GLES20.glUniform1i(uMask, 1)
        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, mvp, 0)
        GLES20.glUniform1f(uBlur, blurAmount)
        GLES20.glUniform1f(uHasMask, if (hasMask) 1f else 0f)
        GLES20.glUniform2f(uAspect, 1f, camW.toFloat() / camH.toFloat())
        GLES20.glUniform4f(uLock, lockCx, lockCy, lockRx, if (lockOn) 1f else 0f)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, posBuf)
        GLES20.glEnableVertexAttribArray(aUv)
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 0, uvBuf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aUv)
    }

    private fun drawFrame() {
        if (released) return
        val st = camST ?: return
        try {
            EGL14.eglMakeCurrent(eglDisplay, previewSurf, previewSurf, eglContext)
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)
            val ts = st.timestamp
            computeMatrix()
            uploadMaskIfNeeded()

            GLES20.glViewport(0, 0, outW, outH)
            drawQuad(blur)

            val cb = snapshotCb
            if (cb != null) {
                snapshotCb = null
                cb(readOutput(outW, outH))
            }
            EGL14.eglSwapBuffers(eglDisplay, previewSurf)

            if (recSurf != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(eglDisplay, recSurf, recSurf, eglContext)
                GLES20.glViewport(0, 0, recW, recH)
                drawQuad(blur)
                EGLExt.eglPresentationTimeANDROID(eglDisplay, recSurf, ts)
                EGL14.eglSwapBuffers(eglDisplay, recSurf)
                EGL14.eglMakeCurrent(eglDisplay, previewSurf, previewSurf, eglContext)
            }
            maybeSegment()
        } catch (t: Throwable) {
            Log.e(TAG, "drawFrame", t)
        }
    }

    private fun uploadMaskIfNeeded() {
        val m = maskData ?: return
        if (!maskDirty) return
        maskDirty = false
        val buf = ByteBuffer.allocateDirect(m.bytes.size)
        buf.put(m.bytes); buf.position(0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, m.w, m.h, 0,
            GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, buf)
        hasMask = true
    }

    private fun flipped(src: Bitmap): Bitmap {
        val mtx = android.graphics.Matrix()
        mtx.postScale(1f, -1f)
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, mtx, false)
    }

    private fun readOutput(w: Int, h: Int): Bitmap? {
        return try {
            val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            buf.rewind()
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(buf)
            flipped(bmp)
        } catch (t: Throwable) { null }
    }

    private fun maybeSegment() {
        val seg = segmenter ?: return
        val now = SystemClock.uptimeMillis()
        if (segBusy || now - lastSegMs < 100) return
        lastSegMs = now

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glViewport(0, 0, segW, segH)
        drawQuad(0f)
        segBuf.rewind()
        GLES20.glReadPixels(0, 0, segW, segH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, segBuf)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        segBuf.rewind()
        segBmp.copyPixelsFromBuffer(segBuf)
        val upright = flipped(segBmp)

        segBusy = true
        seg.process(InputImage.fromBitmap(upright, 0))
            .addOnSuccessListener { m -> handleMask(m) }
            .addOnFailureListener { segBusy = false }
    }

    private fun handleMask(m: SegmentationMask) {
        try {
            val w = m.width
            val h = m.height
            val buf = m.buffer
            buf.rewind()
            val bytes = ByteArray(w * h)
            for (i in 0 until w * h) {
                val v = buf.getFloat().coerceIn(0f, 1f)
                bytes[i] = (v * 255f).toInt().toByte()
            }
            maskData = MaskData(bytes, w, h)
            maskDirty = true
        } catch (t: Throwable) {
            Log.e(TAG, "mask", t)
        } finally {
            segBusy = false
        }
    }

    companion object {
        private const val TAG = "PortraitRenderer"

        private const val VERTEX = """
            uniform mat4 uTexMatrix;
            attribute vec4 aPos;
            attribute vec2 aUv;
            varying vec2 vUv;
            varying vec2 vTex;
            void main() {
                gl_Position = aPos;
                vUv = aUv;
                vTex = (uTexMatrix * vec4(aUv, 0.0, 1.0)).xy;
            }
        """

        private const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            varying vec2 vUv;
            varying vec2 vTex;
            uniform samplerExternalOES uCam;
            uniform sampler2D uMask;
            uniform float uBlur;
            uniform float uHasMask;
            uniform vec2 uAspect;
            uniform vec4 uLock;
            void main() {
                vec3 sharp = texture2D(uCam, vTex).rgb;
                if (uBlur <= 0.0 || uHasMask < 0.5) {
                    gl_FragColor = vec4(sharp, 1.0);
                    return;
                }
                vec3 acc = sharp;
                float wsum = 1.0;
                for (int i = 0; i < 16; i++) {
                    float fi = float(i);
                    float ang = fi * 2.39996;
                    float rad = sqrt((fi + 1.0) / 16.0);
                    vec2 off = vec2(cos(ang), sin(ang)) * rad * uBlur * uAspect;
                    acc += texture2D(uCam, vTex + off).rgb;
                    wsum += 1.0;
                }
                vec3 blurred = acc / wsum;
                vec2 muv = vec2(vUv.x, 1.0 - vUv.y);
                float m = texture2D(uMask, muv).r;
                m = smoothstep(0.35, 0.65, m);
                if (uLock.w > 0.5) {
                    float d = abs(muv.x - uLock.x) / max(uLock.z, 0.01);
                    m *= 1.0 - smoothstep(1.0, 1.6, d);
                }
                gl_FragColor = vec4(mix(blurred, sharp, m), 1.0);
            }
        """
    }
}
