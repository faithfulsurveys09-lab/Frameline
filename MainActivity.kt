package com.example.frameline

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.display.DisplayManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

class MainActivity : Activity(), SensorEventListener {

    enum class Control { EV, ISO, SHUTTER, WB, FOCUS }

    // ---- views
    private lateinit var previewBox: View
    private lateinit var texture: AutoFitTextureView
    private lateinit var zebraView: ZebraView
    private lateinit var guidesView: GuidesView
    private lateinit var levelView: LevelView
    private lateinit var histView: HistogramView
    private lateinit var focusRing: View
    private lateinit var btnRec: View
    private lateinit var tvTimecode: TextView
    private lateinit var tvStorage: TextView
    private lateinit var tvBattery: TextView
    private lateinit var chipLens: TextView
    private lateinit var chipRes: TextView
    private lateinit var chipFps: TextView
    private lateinit var chipZebra: TextView
    private lateinit var chipGuides: TextView
    private lateinit var chipEv: TextView
    private lateinit var chipIso: TextView
    private lateinit var chipShutter: TextView
    private lateinit var chipWb: TextView
    private lateinit var chipFocus: TextView
    private lateinit var panelRow: View
    private lateinit var panelLabel: TextView
    private lateinit var panelAuto: TextView
    private lateinit var seek: SeekBar

    // ---- camera plumbing
    private val cameraManager by lazy { getSystemService(Context.CAMERA_SERVICE) as CameraManager }
    private val sensorManager by lazy { getSystemService(Context.SENSOR_SERVICE) as SensorManager }
    private var cameraIds: List<String> = emptyList()
    private var cameraIndex = 0
    private var chars: CameraCharacteristics? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var builder: CaptureRequest.Builder? = null
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private val ui = Handler(Looper.getMainLooper())

    // ---- capabilities of the current camera
    private var previewSize = Size(1280, 720)
    private var videoSizes: List<Size> = emptyList()
    private var resIndex = 0
    private var fpsOptions: List<Int> = listOf(30)
    private var fpsIndex = 0
    private var fpsRanges: Array<Range<Int>> = emptyArray()
    private var hasManualSensor = false
    private var isoMin = 100
    private var isoMax = 100
    private var expMin = 0L
    private var expMax = 0L
    private var minFocus = 0f
    private var evMin = 0
    private var evMax = 0
    private var evStep = 0f
    private var wbModes: List<Int> = listOf(CaptureRequest.CONTROL_AWB_MODE_AUTO)
    private var wbLabels: List<String> = listOf("AUTO")
    private var shutterList: List<Int> = listOf(60)

    // ---- user settings
    private var manualExposure = false
    private var iso = 200
    private var shutterIndex = 0
    private var ev = 0
    private var wbIndex = 0
    private var manualFocus = false
    private var focusDiopter = 0f
    private var afRegion: MeteringRectangle? = null
    private var active = Control.EV
    private var showZebra = false

    // ---- recording
    private var recorder: MediaRecorder? = null
    @Volatile private var recording = false
    private var recordStart = 0L
    private var pfd: ParcelFileDescriptor? = null
    private var outUri: Uri? = null

    // ---- analysis (histogram / zebra)
    private val aw = 96
    private val ah = 54
    private val analysisBmp: Bitmap = Bitmap.createBitmap(aw, ah, Bitmap.Config.ARGB_8888)
    private val px = IntArray(aw * ah)

    // =====================================================================
    // Lifecycle
    // =====================================================================

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        setContentView(R.layout.activity_main)
        bindViews()
        setupClicks()
        discoverCameras()

        texture.surfaceTextureListener = object : TextureView_Listener() {
            override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) {
                if (hasPermissions()) openCamera()
            }
            override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) = configureTransform()
        }
        texture.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> configureTransform() }
    }

    override fun onResume() {
        super.onResume()
        startBackground()
        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
            .registerDisplayListener(displayListener, ui)
        if (!hasPermissions()) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 1)
        } else if (texture.isAvailable) {
            openCamera()
        }
        ui.post(analysisRunnable)
        ui.post(housekeepingRunnable)
    }

    override fun onPause() {
        ui.removeCallbacks(analysisRunnable)
        ui.removeCallbacks(housekeepingRunnable)
        ui.removeCallbacks(timecodeRunnable)
        if (recording) stopRecording(restartPreview = false)
        closeCamera()
        stopBackground()
        sensorManager.unregisterListener(this)
        (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(displayListener)
        super.onPause()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        if (hasPermissions() && texture.isAvailable) openCamera()
        else if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            toast("Camera permission is required")
    }

    private fun hasPermissions() =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) { configureTransform() }
    }

    private fun startBackground() {
        bgThread = HandlerThread("camera-bg").also { it.start() }
        bgHandler = Handler(bgThread!!.looper)
    }

    private fun stopBackground() {
        bgThread?.quitSafely()
        try { bgThread?.join() } catch (_: InterruptedException) {}
        bgThread = null; bgHandler = null
    }

    // =====================================================================
    // UI wiring
    // =====================================================================

    private fun bindViews() {
        previewBox = findViewById(R.id.previewBox)
        texture = findViewById(R.id.texture)
        zebraView = findViewById(R.id.zebraView)
        guidesView = findViewById(R.id.guidesView)
        levelView = findViewById(R.id.levelView)
        histView = findViewById(R.id.histView)
        focusRing = findViewById(R.id.focusRing)
        btnRec = findViewById(R.id.btnRec)
        tvTimecode = findViewById(R.id.tvTimecode)
        tvStorage = findViewById(R.id.tvStorage)
        tvBattery = findViewById(R.id.tvBattery)
        chipLens = findViewById(R.id.chipLens)
        chipRes = findViewById(R.id.chipRes)
        chipFps = findViewById(R.id.chipFps)
        chipZebra = findViewById(R.id.chipZebra)
        chipGuides = findViewById(R.id.chipGuides)
        chipEv = findViewById(R.id.chipEv)
        chipIso = findViewById(R.id.chipIso)
        chipShutter = findViewById(R.id.chipShutter)
        chipWb = findViewById(R.id.chipWb)
        chipFocus = findViewById(R.id.chipFocus)
        panelRow = findViewById(R.id.panelRow)
        panelLabel = findViewById(R.id.panelLabel)
        panelAuto = findViewById(R.id.panelAuto)
        seek = findViewById(R.id.seek)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupClicks() {
        btnRec.setOnClickListener { if (recording) stopRecording(true) else startRecording() }

        chipLens.setOnClickListener {
            if (recording) return@setOnClickListener toast("Stop recording first")
            if (cameraIds.size > 1) {
                closeCamera()
                cameraIndex = (cameraIndex + 1) % cameraIds.size
                openCamera()
            }
        }
        chipRes.setOnClickListener {
            if (recording) return@setOnClickListener toast("Stop recording first")
            if (videoSizes.isNotEmpty()) resIndex = (resIndex + 1) % videoSizes.size
            refreshHud()
        }
        chipFps.setOnClickListener {
            if (recording) return@setOnClickListener toast("Stop recording first")
            fpsIndex = (fpsIndex + 1) % fpsOptions.size
            rebuildShutterList()
            updateRepeating(); refreshHud()
        }
        chipZebra.setOnClickListener {
            showZebra = !showZebra
            if (!showZebra) zebraView.setData(0, 0, null)
            refreshHud()
        }
        chipGuides.setOnClickListener {
            guidesView.mode = (guidesView.mode + 1) % 4
            refreshHud()
        }

        chipEv.setOnClickListener { showPanel(Control.EV) }
        chipIso.setOnClickListener { manualOrToast(Control.ISO) }
        chipShutter.setOnClickListener { manualOrToast(Control.SHUTTER) }
        chipWb.setOnClickListener { showPanel(Control.WB) }
        chipFocus.setOnClickListener {
            if (minFocus <= 0f) toast("Fixed-focus lens: no manual focus on this camera")
            else showPanel(Control.FOCUS)
        }

        panelAuto.setOnClickListener {
            when (active) {
                Control.ISO, Control.SHUTTER -> manualExposure = !manualExposure
                Control.FOCUS -> manualFocus = !manualFocus
                else -> {}
            }
            updateRepeating(); refreshHud(); configurePanel(active)
        }

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                when (active) {
                    Control.EV -> ev = evMin + p
                    Control.ISO -> { iso = progressToIso(p); manualExposure = true }
                    Control.SHUTTER -> { shutterIndex = p; manualExposure = true }
                    Control.WB -> wbIndex = p
                    Control.FOCUS -> { focusDiopter = minFocus * p / 100f; manualFocus = true }
                }
                updateRepeating(); refreshHud(); refreshPanelLabel()
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })

        texture.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_UP) tapToFocus(e.x, e.y, v.width, v.height)
            true
        }
    }

    private fun manualOrToast(c: Control) {
        if (!hasManualSensor) {
            toast("This camera doesn't expose manual ISO/shutter. Use EV instead.")
            showPanel(Control.EV)
        } else showPanel(c)
    }

    private fun showPanel(c: Control) {
        if (panelRow.visibility == View.VISIBLE && active == c) {
            panelRow.visibility = View.GONE
        } else {
            panelRow.visibility = View.VISIBLE
            configurePanel(c)
        }
        refreshHud()
    }

    private fun configurePanel(c: Control) {
        active = c
        panelAuto.visibility = if (c == Control.ISO || c == Control.SHUTTER || c == Control.FOCUS) View.VISIBLE else View.GONE
        when (c) {
            Control.EV -> { seek.max = max(1, evMax - evMin); seek.progress = ev - evMin }
            Control.ISO -> { seek.max = 100; seek.progress = isoToProgress(iso) }
            Control.SHUTTER -> { seek.max = max(1, shutterList.size - 1); seek.progress = shutterIndex }
            Control.WB -> { seek.max = max(1, wbModes.size - 1); seek.progress = wbIndex }
            Control.FOCUS -> { seek.max = 100; seek.progress = if (minFocus > 0) (focusDiopter / minFocus * 100).roundToInt() else 0 }
        }
        refreshPanelLabel()
    }

    private fun refreshPanelLabel() {
        panelLabel.text = when (active) {
            Control.EV -> "EV %+.1f".format(ev * evStep)
            Control.ISO -> "ISO ${if (manualExposure) iso.toString() else "AUTO"}"
            Control.SHUTTER -> shutterText()
            Control.WB -> "WB ${wbLabels[wbIndex]}"
            Control.FOCUS -> if (manualFocus) focusText() else "AF"
        }
        val manual = if (active == Control.FOCUS) manualFocus else manualExposure
        panelAuto.text = if (manual) "MANUAL" else "AUTO"
    }

    private fun shutterDenom() = shutterList.getOrElse(shutterIndex) { 60 }
    private fun shutterText(): String {
        if (!manualExposure) return "SHUTTER AUTO"
        val d = shutterDenom()
        val angle = (360f * fpsOptions[fpsIndex] / d).roundToInt()
        return "1/$d  ${angle}°"
    }
    private fun focusText(): String =
        if (focusDiopter <= 0.01f) "MF ∞" else "MF %.2fm".format(1f / focusDiopter)

    private fun refreshHud() {
        val c = chars
        chipLens.text = lensLabel(c)
        chipRes.text = videoSizes.getOrNull(resIndex)?.let { if (it.height >= 2160) "4K" else "${it.height}p" } ?: "--"
        chipFps.text = "${fpsOptions[fpsIndex]} fps"
        chipEv.text = "EV %+.1f".format(ev * evStep)
        chipIso.text = "ISO " + if (manualExposure) iso.toString() else "AUTO"
        chipShutter.text = if (manualExposure) shutterText() else "SHUTTER AUTO"
        chipWb.text = "WB ${wbLabels.getOrElse(wbIndex) { "AUTO" }}"
        chipFocus.text = if (manualFocus) focusText() else "FOCUS AF"
        chipZebra.text = if (showZebra) "ZEBRA ON" else "ZEBRA OFF"
        chipGuides.text = "GUIDES ${guidesView.label()}"

        val panelOn = panelRow.visibility == View.VISIBLE
        fun mark(v: TextView, ctl: Control) =
            v.setBackgroundResource(if (panelOn && active == ctl) R.drawable.chip_bg_active else R.drawable.chip_bg)
        mark(chipEv, Control.EV); mark(chipIso, Control.ISO); mark(chipShutter, Control.SHUTTER)
        mark(chipWb, Control.WB); mark(chipFocus, Control.FOCUS)
    }

    private fun lensLabel(c: CameraCharacteristics?): String {
        if (c == null) return "--"
        val front = c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        val f = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        val ss = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val eq = if (f != null && ss != null) (f * 43.27f / hypot(ss.width, ss.height)).roundToInt() else null
        return (if (front) "FRONT" else "BACK") + (eq?.let { " ${it}mm" } ?: "")
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // =====================================================================
    // Camera discovery / capabilities
    // =====================================================================

    private fun discoverCameras() {
        val back = mutableListOf<String>()
        val front = mutableListOf<String>()
        for (id in cameraManager.cameraIdList) {
            val c = cameraManager.getCameraCharacteristics(id)
            val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: continue
            if (!caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE)) continue
            val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: continue
            if (map.getOutputSizes(MediaRecorder::class.java).isNullOrEmpty()) continue
            when (c.get(CameraCharacteristics.LENS_FACING)) {
                CameraCharacteristics.LENS_FACING_BACK -> back.add(id)
                CameraCharacteristics.LENS_FACING_FRONT -> front.add(id)
            }
        }
        cameraIds = back + front
    }

    private fun loadCharacteristics() {
        val c = cameraManager.getCameraCharacteristics(cameraIds[cameraIndex])
        chars = c
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!

        // Recording sizes: 16:9 only, 720p / 1080p / 2160p
        val all = map.getOutputSizes(MediaRecorder::class.java).toList()
        var sizes = all.filter { it.width * 9 == it.height * 16 && it.height in setOf(720, 1080, 2160) }
            .sortedBy { it.height }
        if (sizes.isEmpty()) sizes = listOf(all.filter { it.width <= 1920 }.maxByOrNull { it.width * it.height } ?: all.first())
        videoSizes = sizes
        resIndex = sizes.indexOfFirst { it.height == 1080 }.let { if (it >= 0) it else sizes.size - 1 }

        // Preview: cheap 16:9 size so the A05 stays smooth
        val prev = map.getOutputSizes(SurfaceTexture::class.java).toList()
        previewSize = prev.filter { it.width * 9 == it.height * 16 && it.width <= 1280 }
            .maxByOrNull { it.width } ?: prev.filter { it.width <= 1280 }.maxByOrNull { it.width * it.height }
                    ?: prev.minByOrNull { it.width * it.height }!!

        // Frame rates
        fpsRanges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: arrayOf(Range(15, 30))
        val opts = listOf(24, 25, 30, 60).filter { f -> fpsRanges.any { it.upper == f } }
        fpsOptions = if (opts.isEmpty()) listOf(30) else opts
        fpsIndex = fpsOptions.indexOf(30).let { if (it >= 0) it else 0 }

        // Manual capabilities
        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        hasManualSensor = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
        c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { isoMin = it.lower; isoMax = it.upper }
        c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let { expMin = it.lower; expMax = it.upper }
        minFocus = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)?.let { evMin = it.lower; evMax = it.upper }
        evStep = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f

        // White balance presets the camera actually supports
        val avail = c.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) ?: intArrayOf(CaptureRequest.CONTROL_AWB_MODE_AUTO)
        val cand = listOf(
            CaptureRequest.CONTROL_AWB_MODE_AUTO to "AUTO",
            CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT to "3200K",
            CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT to "4000K",
            CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT to "5600K",
            CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT to "6500K",
            CaptureRequest.CONTROL_AWB_MODE_SHADE to "7500K"
        ).filter { avail.contains(it.first) }
        wbModes = cand.map { it.first }.ifEmpty { listOf(CaptureRequest.CONTROL_AWB_MODE_AUTO) }
        wbLabels = cand.map { it.second }.ifEmpty { listOf("AUTO") }

        // Reset per-camera state
        manualExposure = false; manualFocus = false; ev = 0; wbIndex = 0; afRegion = null
        iso = 200.coerceIn(isoMin, max(isoMin, isoMax))
        focusDiopter = 0f
        rebuildShutterList()
        if (panelRow.visibility == View.VISIBLE) configurePanel(active)
    }

    private fun rebuildShutterList() {
        val fps = fpsOptions[fpsIndex]
        val prev = shutterList.getOrNull(shutterIndex)
        val cands = listOf(24, 25, 30, 48, 50, 60, 96, 100, 120, 125, 250, 500, 1000, 2000, 4000)
        var list = cands.filter { it >= fps && (1_000_000_000L / it) in expMin..expMax }
        if (list.isEmpty()) list = listOf(fps * 2)
        shutterList = list
        val target = if (manualExposure && prev != null) prev else fps * 2
        shutterIndex = list.indices.minByOrNull { abs(list[it] - target) } ?: 0
    }

    private fun isoToProgress(v: Int): Int {
        if (isoMax <= isoMin) return 0
        return (ln(v.toFloat() / isoMin) / ln(isoMax.toFloat() / isoMin) * 100).roundToInt().coerceIn(0, 100)
    }

    private fun progressToIso(p: Int): Int {
        if (isoMax <= isoMin) return isoMin
        return (isoMin * (isoMax.toFloat() / isoMin).pow(p / 100f)).roundToInt().coerceIn(isoMin, isoMax)
    }

    // =====================================================================
    // Camera open / session
    // =====================================================================

    @SuppressLint("MissingPermission")
    private fun openCamera() {
        if (cameraIds.isEmpty()) { toast("No usable camera found"); return }
        if (device != null) return
        try {
            loadCharacteristics()
            texture.setAspectRatio(previewSize.width, previewSize.height)
            refreshHud()
            cameraManager.openCamera(cameraIds[cameraIndex], object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) { device = d; startSession(false) }
                override fun onDisconnected(d: CameraDevice) { d.close(); device = null }
                override fun onError(d: CameraDevice, error: Int) {
                    d.close(); device = null
                    ui.post { toast("Camera error $error") }
                }
            }, bgHandler)
        } catch (e: Exception) {
            toast("Could not open camera: ${e.message}")
        }
    }

    private fun closeCamera() {
        try { session?.close() } catch (_: Exception) {}
        try { device?.close() } catch (_: Exception) {}
        session = null; device = null; builder = null
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
    }

    @Suppress("DEPRECATION")
    private fun startSession(withRecorder: Boolean) {
        val d = device ?: return
        val st = texture.surfaceTexture ?: return
        st.setDefaultBufferSize(previewSize.width, previewSize.height)
        val targets = mutableListOf(Surface(st))
        if (withRecorder) targets.add(recorder!!.surface)
        try {
            d.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (device == null) return
                    session = s
                    try {
                        val b = d.createCaptureRequest(
                            if (withRecorder) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW)
                        targets.forEach { b.addTarget(it) }
                        builder = b
                        applySettings(b)
                        s.setRepeatingRequest(b.build(), null, bgHandler)
                        ui.post { configureTransform() }
                        if (withRecorder) runOnUiThread {
                            try {
                                recorder?.start()
                                recording = true
                                recordStart = SystemClock.elapsedRealtime()
                                onRecordingStarted()
                            } catch (e: Exception) {
                                toast("Recorder failed: ${e.message}")
                                abortRecording()
                            }
                        }
                    } catch (e: Exception) {
                        ui.post { toast("Session failed: ${e.message}"); if (withRecorder) abortRecording() }
                    }
                }
                override fun onConfigureFailed(s: CameraCaptureSession) {
                    ui.post { toast("Camera configuration failed"); if (withRecorder) abortRecording() }
                }
            }, bgHandler)
        } catch (e: Exception) {
            toast("Session error: ${e.message}")
        }
    }

    private fun applySettings(b: CaptureRequest.Builder) {
        val c = chars ?: return
        val fps = fpsOptions[fpsIndex]
        val range = fpsRanges.filter { it.upper == fps }.maxByOrNull { it.lower }
        if (range != null) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)

        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)

        if (manualExposure && hasManualSensor) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, 1_000_000_000L / shutterDenom())
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, 1_000_000_000L / fps)
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, ev)
        }

        b.set(CaptureRequest.CONTROL_AWB_MODE, wbModes.getOrElse(wbIndex) { CaptureRequest.CONTROL_AWB_MODE_AUTO })

        if (manualFocus && minFocus > 0f) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusDiopter)
        } else {
            val modes = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
            when {
                modes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) ->
                    b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                modes.contains(CaptureRequest.CONTROL_AF_MODE_AUTO) ->
                    b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            }
            afRegion?.let {
                if ((c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0) > 0)
                    b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(it))
            }
        }
    }

    private fun updateRepeating() {
        val b = builder ?: return
        try {
            applySettings(b)
            session?.setRepeatingRequest(b.build(), null, bgHandler)
        } catch (_: Exception) {}
    }

    private fun tapToFocus(x: Float, y: Float, w: Int, h: Int) {
        val c = chars ?: return
        val b = builder ?: return
        val rot = windowManager.defaultDisplay.rotation
        var nx = (x / w).coerceIn(0f, 1f)
        var ny = (y / h).coerceIn(0f, 1f)
        if (rot == Surface.ROTATION_270) { nx = 1 - nx; ny = 1 - ny }
        val arr = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        val half = (min(arr.width(), arr.height()) * 0.06f).toInt()
        val cx = (nx * arr.width()).toInt(); val cy = (ny * arr.height()).toInt()
        val l = (cx - half).coerceIn(0, arr.width() - 1)
        val t = (cy - half).coerceIn(0, arr.height() - 1)
        afRegion = MeteringRectangle(l, t, min(half * 2, arr.width() - l), min(half * 2, arr.height() - t),
            MeteringRectangle.METERING_WEIGHT_MAX - 1)
        manualFocus = false
        try {
            applySettings(b)
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
            session?.capture(b.build(), null, bgHandler)
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            session?.setRepeatingRequest(b.build(), null, bgHandler)
        } catch (_: Exception) {}
        // focus ring
        val ringSize = focusRing.layoutParams.width
        focusRing.translationX = x - ringSize / 2f
        focusRing.translationY = y - ringSize / 2f
        (focusRing.layoutParams as android.widget.FrameLayout.LayoutParams).gravity =
            android.view.Gravity.TOP or android.view.Gravity.START
        focusRing.visibility = View.VISIBLE
        ui.removeCallbacks(hideRing)
        ui.postDelayed(hideRing, 900)
        refreshHud()
    }

    private val hideRing = Runnable { focusRing.visibility = View.GONE }

    @Suppress("DEPRECATION")
    private fun configureTransform() {
        val w = texture.width.toFloat(); val h = texture.height.toFloat()
        if (w == 0f || h == 0f) return
        val rotation = windowManager.defaultDisplay.rotation
        val m = Matrix()
        val viewRect = RectF(0f, 0f, w, h)
        val bufferRect = RectF(0f, 0f, previewSize.height.toFloat(), previewSize.width.toFloat())
        val cx = viewRect.centerX(); val cy = viewRect.centerY()
        if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
            bufferRect.offset(cx - bufferRect.centerX(), cy - bufferRect.centerY())
            m.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
            val scale = max(h / previewSize.height, w / previewSize.width)
            m.postScale(scale, scale, cx, cy)
            m.postRotate(90f * (rotation - 2), cx, cy)
        } else if (rotation == Surface.ROTATION_180) {
            m.postRotate(180f, cx, cy)
        }
        texture.setTransform(m)
    }

    // =====================================================================
    // Recording
    // =====================================================================

    private fun currentBitrate(): Int {
        val h = videoSizes.getOrNull(resIndex)?.height ?: 1080
        val base = when { h >= 2160 -> 50_000_000; h >= 1080 -> 20_000_000; else -> 10_000_000 }
        return if (fpsOptions[fpsIndex] > 30) (base * 1.5).toInt() else base
    }

    @Suppress("DEPRECATION")
    private fun prepareRecorder() {
        val size = videoSizes[resIndex]
        val c = chars!!
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "FRL_$stamp.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Frameline")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Cannot create output file")
        outUri = uri
        pfd = contentResolver.openFileDescriptor(uri, "w")

        val audio = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val r = MediaRecorder()
        if (audio) r.setAudioSource(MediaRecorder.AudioSource.MIC)
        r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setOutputFile(pfd!!.fileDescriptor)
        r.setVideoEncodingBitRate(currentBitrate())
        r.setVideoFrameRate(fpsOptions[fpsIndex])
        r.setVideoSize(size.width, size.height)
        r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        if (audio) {
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(128_000)
            r.setAudioSamplingRate(48_000)
        }
        val sensorOrientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val deg = when (windowManager.defaultDisplay.rotation) {
            Surface.ROTATION_0 -> 0; Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; else -> 270
        }
        val front = c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        r.setOrientationHint(if (front) (sensorOrientation + deg) % 360 else (sensorOrientation - deg + 360) % 360)
        r.prepare()
        recorder = r
    }

    private fun startRecording() {
        if (device == null) return
        try { prepareRecorder() } catch (e: Exception) {
            toast("Recorder setup failed: ${e.message}")
            discardOutput(); return
        }
        try { session?.close() } catch (_: Exception) {}
        session = null
        startSession(true)
    }

    private fun onRecordingStarted() {
        btnRec.setBackgroundResource(R.drawable.record_active)
        tvTimecode.setTextColor(0xFFE5484D.toInt())
        ui.post(timecodeRunnable)
    }

    private fun stopRecording(restartPreview: Boolean) {
        val r = recorder ?: return
        recording = false
        ui.removeCallbacks(timecodeRunnable)
        try { session?.stopRepeating(); session?.abortCaptures() } catch (_: Exception) {}
        try { session?.close() } catch (_: Exception) {}
        session = null
        var ok = true
        try { r.stop() } catch (_: RuntimeException) { ok = false }
        try { r.reset(); r.release() } catch (_: Exception) {}
        recorder = null
        if (ok) finalizeOutput() else { discardOutput(); toast("Clip too short, discarded") }
        btnRec.setBackgroundResource(R.drawable.record_idle)
        tvTimecode.setTextColor(0xFFFFFFFF.toInt())
        tvTimecode.text = "00:00:00:00"
        if (restartPreview) startSession(false)
    }

    private fun abortRecording() {
        recording = false
        ui.removeCallbacks(timecodeRunnable)
        try { recorder?.reset(); recorder?.release() } catch (_: Exception) {}
        recorder = null
        discardOutput()
        btnRec.setBackgroundResource(R.drawable.record_idle)
        tvTimecode.setTextColor(0xFFFFFFFF.toInt())
        try { session?.close() } catch (_: Exception) {}
        session = null
        startSession(false)
    }

    private fun finalizeOutput() {
        val uri = outUri ?: return
        try { pfd?.close() } catch (_: Exception) {}
        pfd = null
        val v = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
        contentResolver.update(uri, v, null, null)
        outUri = null
        toast("Saved to Movies/Frameline")
    }

    private fun discardOutput() {
        try { pfd?.close() } catch (_: Exception) {}
        pfd = null
        outUri?.let { try { contentResolver.delete(it, null, null) } catch (_: Exception) {} }
        outUri = null
    }

    // =====================================================================
    // Periodic work: timecode, histogram/zebra, storage/battery
    // =====================================================================

    private val timecodeRunnable = object : Runnable {
        override fun run() {
            if (!recording) return
            val ms = SystemClock.elapsedRealtime() - recordStart
            val fps = fpsOptions[fpsIndex]
            val s = ms / 1000
            val frames = ((ms % 1000) * fps / 1000).toInt()
            tvTimecode.text = "%02d:%02d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60, frames)
            ui.postDelayed(this, 33)
        }
    }

    private val analysisRunnable = object : Runnable {
        override fun run() {
            if (texture.isAvailable && device != null && texture.width > 0) analyze()
            ui.postDelayed(this, 250)
        }
    }

    private fun analyze() {
        try { texture.getBitmap(analysisBmp) } catch (_: Exception) { return }
        analysisBmp.getPixels(px, 0, aw, 0, 0, aw, ah)
        val bins = IntArray(64)
        val hot = BooleanArray(px.size)
        for (i in px.indices) {
            val p = px[i]
            val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
            val y = (r * 54 + g * 183 + b * 19) shr 8
            bins[y shr 2]++
            if (showZebra && y >= 242) hot[i] = true
        }
        histView.setBins(bins)
        zebraView.setData(aw, ah, if (showZebra) hot else null)
    }

    private val housekeepingRunnable = object : Runnable {
        override fun run() {
            try {
                val free = StatFs(Environment.getExternalStorageDirectory().path).availableBytes
                val mins = free * 8 / currentBitrate() / 60
                tvStorage.text = "%.1f GB · %d min".format(free / 1e9, mins)
                val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                tvBattery.text = "${bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%"
            } catch (_: Exception) {}
            ui.postDelayed(this, 3000)
        }
    }

    // =====================================================================
    // Level sensor
    // =====================================================================

    @Suppress("DEPRECATION")
    override fun onSensorChanged(e: SensorEvent) {
        val ax = e.values[0]; val ay = e.values[1]
        val tilt = Math.toDegrees(atan2(ay.toDouble(), abs(ax).toDouble())).toFloat()
        levelView.tilt = if (windowManager.defaultDisplay.rotation == Surface.ROTATION_270) -tilt else tilt
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
}

/** Small adapter so we only override the callbacks we need. */
abstract class TextureView_Listener : android.view.TextureView.SurfaceTextureListener {
    override fun onSurfaceTextureDestroyed(s: SurfaceTexture) = true
    override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}
}
