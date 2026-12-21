package com.example.frameline

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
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
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.Face
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.display.DisplayManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.ImageReader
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
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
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
    private lateinit var faceView: FaceBoxView
    private lateinit var levelView: LevelView
    private lateinit var histView: HistogramView
    private lateinit var meterView: AudioMeterView
    private lateinit var focusRing: View
    private lateinit var btnRec: View
    private lateinit var btnPhoto: TextView
    private lateinit var tvTimecode: TextView
    private lateinit var tvStorage: TextView
    private lateinit var tvBattery: TextView
    private lateinit var chipLens: TextView
    private lateinit var chipRes: TextView
    private lateinit var chipFps: TextView
    private lateinit var chipTorch: TextView
    private lateinit var chipGear: TextView
    private lateinit var chipPortrait: TextView
    private lateinit var chipLock: TextView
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
    private lateinit var settingsSheet: View
    private lateinit var setMic: TextView
    private lateinit var setFace: TextView
    private lateinit var setMeter: TextView
    private lateinit var setFlip: TextView
    private lateinit var setClose: TextView
    private lateinit var setBlur: SeekBar

    // ---- camera plumbing
    private val cameraManager by lazy { getSystemService(Context.CAMERA_SERVICE) as CameraManager }
    private val sensorManager by lazy { getSystemService(Context.SENSOR_SERVICE) as SensorManager }
    private val audioManager by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private var cameraIds: List<String> = emptyList()
    private var cameraIndex = 0
    private var chars: CameraCharacteristics? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var builder: CaptureRequest.Builder? = null
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private val ui = Handler(Looper.getMainLooper())
    private val reqLock = Any()

    // ---- capabilities of the current camera
    private var previewSize = Size(1280, 720)
    private var videoSizes: List<Size> = emptyList()
    private var resIndex = 0
    private var photoSize = Size(1920, 1080)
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
    private var flashAvailable = false
    private var faceModes: IntArray = IntArray(0)
    private var maxAfRegions = 0
    private var maxAeRegions = 0
    private var aeLockAvail = false
    private var awbLockAvail = false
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
    private var faceTrack = true
    private var showMeter = true
    private var torchOn = false
    private var portraitOn = false
    private var lockOn = false
    private var blurStrength = 60
    private var flipPortrait = false
    private var micIndex = 0
    private var micDevices: List<AudioDeviceInfo> = emptyList()

    // ---- face / lock state
    @Volatile private var latestNorm: List<RectF> = emptyList()
    private var lockCx = 0.5f
    private var lockCy = 0.5f
    private var lockRx = 0.2f
    private var lastFaceUi = 0L
    private var lastFaceAf = 0L
    private var tapAfAt = 0L

    // ---- portrait (GL) pipeline and stills
    private var renderer: PortraitRenderer? = null
    @Volatile private var glActive = false
    private var jpegReader: ImageReader? = null

    // ---- recording
    private var recorder: MediaRecorder? = null
    @Volatile private var recording = false
    private var recordStart = 0L
    private var pfd: ParcelFileDescriptor? = null
    private var outUri: Uri? = null

    // ---- sound meter
    @Volatile private var meterRun = false
    private var meterThread: Thread? = null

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
        audioManager.registerAudioDeviceCallback(audioCb, ui)
        refreshMics()
        if (!hasPermissions()) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 1)
        } else {
            if (texture.isAvailable) openCamera()
            startMeter()
        }
        ui.post(analysisRunnable)
        ui.post(housekeepingRunnable)
    }

    override fun onPause() {
        ui.removeCallbacks(analysisRunnable)
        ui.removeCallbacks(housekeepingRunnable)
        ui.removeCallbacks(timecodeRunnable)
        ui.removeCallbacks(recMeterRunnable)
        stopMeter()
        if (recording) stopRecording(restartPreview = false)
        closeCamera()
        stopBackground()
        sensorManager.unregisterListener(this)
        (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(displayListener)
        try { audioManager.unregisterAudioDeviceCallback(audioCb) } catch (_: Exception) {}
        super.onPause()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        if (hasPermissions() && texture.isAvailable) openCamera()
        else if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            toast("Camera permission is required")
        startMeter()
    }

    private fun hasPermissions() =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) {
            renderer?.rotation = windowManager.defaultDisplay.rotation
            configureTransform()
        }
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
        faceView = findViewById(R.id.faceView)
        levelView = findViewById(R.id.levelView)
        histView = findViewById(R.id.histView)
        meterView = findViewById(R.id.meterView)
        focusRing = findViewById(R.id.focusRing)
        btnRec = findViewById(R.id.btnRec)
        btnPhoto = findViewById(R.id.btnPhoto)
        tvTimecode = findViewById(R.id.tvTimecode)
        tvStorage = findViewById(R.id.tvStorage)
        tvBattery = findViewById(R.id.tvBattery)
        chipLens = findViewById(R.id.chipLens)
        chipRes = findViewById(R.id.chipRes)
        chipFps = findViewById(R.id.chipFps)
        chipTorch = findViewById(R.id.chipTorch)
        chipGear = findViewById(R.id.chipGear)
        chipPortrait = findViewById(R.id.chipPortrait)
        chipLock = findViewById(R.id.chipLock)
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
        settingsSheet = findViewById(R.id.settingsSheet)
        setMic = findViewById(R.id.setMic)
        setFace = findViewById(R.id.setFace)
        setMeter = findViewById(R.id.setMeter)
        setFlip = findViewById(R.id.setFlip)
        setClose = findViewById(R.id.setClose)
        setBlur = findViewById(R.id.setBlur)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupClicks() {
        btnRec.setOnClickListener { if (recording) stopRecording(true) else startRecording() }
        btnPhoto.setOnClickListener { takePhoto() }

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
        chipTorch.setOnClickListener {
            if (!flashAvailable) return@setOnClickListener toast("This camera has no flash/torch")
            torchOn = !torchOn
            updateRepeating(); refreshHud()
        }
        chipGear.setOnClickListener {
            settingsSheet.visibility = if (settingsSheet.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            refreshHud()
        }
        chipPortrait.setOnClickListener { togglePortrait() }
        chipLock.setOnClickListener { toggleLock() }

        chipZebra.setOnClickListener {
            showZebra = !showZebra
            if (!showZebra) zebraView.setData(0, 0, null)
            refreshHud()
        }
        chipGuides.setOnClickListener {
            guidesView.mode = (guidesView.mode + 1) % 4
            refreshHud()
        }

        // settings sheet
        setClose.setOnClickListener { settingsSheet.visibility = View.GONE }
        settingsSheet.setOnClickListener { settingsSheet.visibility = View.GONE }
        setMic.setOnClickListener {
            if (recording) return@setOnClickListener toast("Stop recording first")
            micIndex = (micIndex + 1) % (micDevices.size + 1)
            refreshHud()
            restartMeter()
        }
        setFace.setOnClickListener {
            faceTrack = !faceTrack
            if (!faceTrack) { latestNorm = emptyList(); faceView.setFaces(emptyList(), -1) }
            else if (faceModes.none { it != CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF })
                toast("This camera doesn't report faces")
            updateRepeating(); refreshHud()
        }
        setMeter.setOnClickListener {
            showMeter = !showMeter
            meterView.visibility = if (showMeter) View.VISIBLE else View.INVISIBLE
            if (showMeter) startMeter() else stopMeter()
            refreshHud()
        }
        setFlip.setOnClickListener {
            flipPortrait = !flipPortrait
            renderer?.flip = flipPortrait
            refreshHud()
        }
        setBlur.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                blurStrength = p
                renderer?.blur = blurAmount()
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })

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

    private fun blurAmount() = 0.004f + blurStrength / 100f * 0.028f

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

    private fun onOff(b: Boolean) = if (b) "ON" else "OFF"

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
        chipZebra.text = "ZEBRA " + onOff(showZebra)
        chipGuides.text = "GUIDES ${guidesView.label()}"
        chipTorch.text = "🔦 " + onOff(torchOn)
        chipPortrait.text = "PORTRAIT " + onOff(portraitOn)
        chipLock.text = "LOCK " + onOff(lockOn)
        setFace.text = "FACE TRACKING " + onOff(faceTrack)
        setMeter.text = "SOUND METER " + onOff(showMeter)
        setFlip.text = "FLIP PORTRAIT VIEW " + onOff(flipPortrait)
        setMic.text = "MIC: " + micName()

        val panelOn = panelRow.visibility == View.VISIBLE
        fun mark(v: TextView, on: Boolean) =
            v.setBackgroundResource(if (on) R.drawable.chip_bg_active else R.drawable.chip_bg)
        mark(chipEv, panelOn && active == Control.EV); mark(chipIso, panelOn && active == Control.ISO)
        mark(chipShutter, panelOn && active == Control.SHUTTER); mark(chipWb, panelOn && active == Control.WB)
        mark(chipFocus, panelOn && active == Control.FOCUS)
        mark(chipTorch, torchOn); mark(chipPortrait, portraitOn); mark(chipLock, lockOn)
        mark(chipGear, settingsSheet.visibility == View.VISIBLE)
    }

    private fun lensLabel(c: CameraCharacteristics?): String {
        if (c == null) return "--"
        val front = c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        val f = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        val ss = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val eq = if (f != null && ss != null) (f * 43.27f / hypot(ss.width, ss.height)).roundToInt() else null
        return (if (front) "FRONT" else "BACK") + (eq?.let { " ${it}mm" } ?: "")
    }

    private fun toast(s: String) = runOnUiThread { Toast.makeText(this, s, Toast.LENGTH_SHORT).show() }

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

        // Still photos: biggest 16:9 up to about 12 MP (keeps memory sane on budget phones)
        val jp = map.getOutputSizes(ImageFormat.JPEG)?.toList() ?: emptyList()
        val limit = 12_600_000L
        fun area(s: Size) = s.width.toLong() * s.height
        photoSize = jp.filter { area(it) <= limit && it.width * 9 == it.height * 16 }.maxByOrNull { area(it) }
            ?: jp.filter { area(it) <= limit }.maxByOrNull { area(it) }
                    ?: jp.minByOrNull { area(it) } ?: Size(1920, 1080)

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

        // Flash, faces, regions, locks
        flashAvailable = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        faceModes = c.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES) ?: IntArray(0)
        maxAfRegions = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
        maxAeRegions = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        aeLockAvail = c.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true
        awbLockAvail = c.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true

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
        torchOn = false; lockOn = false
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
                    toast("Camera error $error")
                }
            }, bgHandler)
        } catch (e: Exception) {
            toast("Could not open camera: ${e.message}")
        }
    }

    private fun closeSession() {
        try { session?.stopRepeating() } catch (_: Exception) {}
        try { session?.close() } catch (_: Exception) {}
        session = null
    }

    private fun closeCamera() {
        closeSession()
        try { device?.close() } catch (_: Exception) {}
        device = null; builder = null
        if (glActive) { try { Thread.sleep(150) } catch (_: InterruptedException) {} }
        stopGl()
        try { jpegReader?.close() } catch (_: Exception) {}
        jpegReader = null
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
    }

    private fun stopGl() {
        try { renderer?.release() } catch (_: Exception) {}
        renderer = null
        glActive = false
    }

    /** Starts the GL pipeline if needed. Returns false if it can't run on this phone. */
    private fun startGlIfNeeded(st: SurfaceTexture): Boolean {
        if (glActive && renderer != null) return true
        return try {
            val r = PortraitRenderer(previewSize.width, previewSize.height)
            r.flip = flipPortrait
            r.blur = blurAmount()
            @Suppress("DEPRECATION")
            val rot = windowManager.defaultDisplay.rotation
            try {
                r.start(st, previewSize.width, previewSize.height, rot)
            } catch (t: Throwable) {
                try { r.release() } catch (_: Throwable) {}
                throw t
            }
            renderer = r
            glActive = true
            r.setLock(lockOn, lockCx, lockCy, lockRx)
            ui.post { configureTransform() }
            true
        } catch (t: Throwable) {
            renderer = null
            glActive = false
            false
        }
    }

    private fun ensureJpegReader() {
        if (jpegReader != null) return
        val r = ImageReader.newInstance(photoSize.width, photoSize.height, ImageFormat.JPEG, 2)
        r.setOnImageAvailableListener({ reader ->
            val img = reader.acquireLatestImage()
            if (img != null) {
                try {
                    val buf = img.planes[0].buffer
                    val bytes = ByteArray(buf.remaining())
                    buf.get(bytes)
                    savePhoto { it.write(bytes) }
                } finally { img.close() }
            }
        }, bgHandler)
        jpegReader = r
    }

    private fun startSession(withRecorder: Boolean) {
        val d = device ?: return
        val st = texture.surfaceTexture ?: return
        val targets = mutableListOf<Surface>()

        if (portraitOn && !withRecorder) {
            if (!startGlIfNeeded(st)) {
                portraitOn = false
                toast("Background blur isn't available on this phone")
                runOnUiThread { refreshHud() }
            }
        }

        if (portraitOn && glActive) {
            targets.add(renderer!!.inputSurface)
        } else {
            if (glActive) stopGl()
            st.setDefaultBufferSize(previewSize.width, previewSize.height)
            targets.add(Surface(st))
            if (withRecorder) targets.add(recorder!!.surface)
            else { ensureJpegReader(); targets.add(jpegReader!!.surface) }
        }
        runOnUiThread { configureTransform() }

        try {
            @Suppress("DEPRECATION")
            d.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (device == null) return
                    session = s
                    try {
                        val b = d.createCaptureRequest(
                            if (withRecorder) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW)
                        targets.forEach { b.addTarget(it) }
                        synchronized(reqLock) {
                            builder = b
                            applySettings(b)
                            s.setRepeatingRequest(b.build(), faceCallback, bgHandler)
                        }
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
                        toast("Session failed: ${e.message}")
                        if (withRecorder) runOnUiThread { abortRecording() }
                    }
                }
                override fun onConfigureFailed(s: CameraCaptureSession) {
                    toast("Camera configuration failed")
                    if (withRecorder) runOnUiThread { abortRecording() }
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
            if (lockOn && aeLockAvail) b.set(CaptureRequest.CONTROL_AE_LOCK, true)
        }

        b.set(CaptureRequest.CONTROL_AWB_MODE, wbModes.getOrElse(wbIndex) { CaptureRequest.CONTROL_AWB_MODE_AUTO })
        if (lockOn && awbLockAvail) b.set(CaptureRequest.CONTROL_AWB_LOCK, true)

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
                if (maxAfRegions > 0) b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(it))
                if (maxAeRegions > 0) b.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(it))
            }
        }

        b.set(CaptureRequest.FLASH_MODE,
            if (torchOn && flashAvailable) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)

        if (faceTrack && faceModes.contains(CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE))
            b.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE)
    }

    private fun updateRepeating() {
        synchronized(reqLock) {
            val b = builder ?: return
            try {
                applySettings(b)
                session?.setRepeatingRequest(b.build(), faceCallback, bgHandler)
            } catch (_: Exception) {}
        }
    }

    // ---- sensor <-> view coordinate helpers

    @Suppress("DEPRECATION")
    private fun needsInvert(): Boolean {
        val so = chars?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val rot = windowManager.defaultDisplay.rotation
        return (so == 270) != (rot == Surface.ROTATION_270)
    }

    private fun toView(b: Rect, arr: Rect): RectF {
        var l = (b.left - arr.left).toFloat() / arr.width()
        var t = (b.top - arr.top).toFloat() / arr.height()
        var r = (b.right - arr.left).toFloat() / arr.width()
        var bt = (b.bottom - arr.top).toFloat() / arr.height()
        if (needsInvert()) {
            val nl = 1 - r; val nr = 1 - l; val nt = 1 - bt; val nb = 1 - t
            l = nl; r = nr; t = nt; bt = nb
        }
        return RectF(l.coerceIn(0f, 1f), t.coerceIn(0f, 1f), r.coerceIn(0f, 1f), bt.coerceIn(0f, 1f))
    }

    // ---- face tracking

    private val faceCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            if (!faceTrack) return
            val faces = result.get(CaptureResult.STATISTICS_FACES) ?: return
            handleFaces(faces)
        }
    }

    private fun handleFaces(faces: Array<Face>) {
        val arr = chars?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        val good = faces.filter { it.score >= 50 }
            .sortedByDescending { it.bounds.width() * it.bounds.height() }
        val norm = good.map { toView(it.bounds, arr) }
        latestNorm = norm

        var lockedIdx = -1
        if (lockOn && norm.isNotEmpty()) {
            var best = -1
            var bd = Float.MAX_VALUE
            for ((i, r) in norm.withIndex()) {
                val dx = r.centerX() - lockCx
                val dy = r.centerY() - lockCy
                val dd = dx * dx + dy * dy
                if (dd < bd) { bd = dd; best = i }
            }
            if (best >= 0 && bd < 0.09f) {
                lockedIdx = best
                val r = norm[best]
                lockCx += (r.centerX() - lockCx) * 0.5f
                lockCy += (r.centerY() - lockCy) * 0.5f
                lockRx += (max(r.width() * 2.4f, 0.08f) - lockRx) * 0.3f
                renderer?.setLock(true, lockCx, lockCy, lockRx)
            }
        }

        val now = SystemClock.uptimeMillis()
        if (!manualFocus && maxAfRegions > 0 && good.isNotEmpty()
            && now - tapAfAt > 4000 && now - lastFaceAf > 500) {
            val target = if (lockOn && lockedIdx >= 0) good[lockedIdx] else good[0]
            lastFaceAf = now
            afRegion = MeteringRectangle(target.bounds, MeteringRectangle.METERING_WEIGHT_MAX - 1)
            updateRepeating()
        }

        if (now - lastFaceUi > 80) {
            lastFaceUi = now
            ui.post { faceView.setFaces(norm, lockedIdx) }
        }
    }

    // ---- lock

    private fun toggleLock() {
        if (!lockOn) {
            val n = latestNorm
            if (faceTrack && n.isNotEmpty()) {
                val r = n[0]
                lockCx = r.centerX(); lockCy = r.centerY(); lockRx = max(r.width() * 2.4f, 0.08f)
            } else {
                lockCx = 0.5f; lockCy = 0.5f; lockRx = 0.22f
                toast("No face found: locked to the centre")
            }
            lockOn = true
        } else {
            lockOn = false
        }
        renderer?.setLock(lockOn, lockCx, lockCy, lockRx)
        updateRepeating(); refreshHud()
    }

    // ---- portrait toggle

    private fun togglePortrait() {
        if (recording) return toast("Stop recording first")
        portraitOn = !portraitOn
        refreshHud()
        bgHandler?.post {
            closeSession()
            // Closing a session is asynchronous: give the camera time to let go of the preview
            // surface before OpenGL (or the camera itself) connects to it again.
            try { Thread.sleep(300) } catch (_: InterruptedException) {}
            if (!portraitOn) stopGl()
            startSession(false)
        }
    }

    @Suppress("DEPRECATION")
    private fun tapToFocus(x: Float, y: Float, w: Int, h: Int) {
        val c = chars ?: return
        var nx = (x / w).coerceIn(0f, 1f)
        var ny = (y / h).coerceIn(0f, 1f)
        if (needsInvert()) { nx = 1 - nx; ny = 1 - ny }
        val arr = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        val half = (min(arr.width(), arr.height()) * 0.06f).toInt()
        val cx = (nx * arr.width()).toInt(); val cy = (ny * arr.height()).toInt()
        val l = (cx - half).coerceIn(0, arr.width() - 1)
        val t = (cy - half).coerceIn(0, arr.height() - 1)
        afRegion = MeteringRectangle(l, t, min(half * 2, arr.width() - l), min(half * 2, arr.height() - t),
            MeteringRectangle.METERING_WEIGHT_MAX - 1)
        manualFocus = false
        tapAfAt = SystemClock.uptimeMillis()
        synchronized(reqLock) {
            val b = builder
            if (b != null) {
                try {
                    applySettings(b)
                    b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                    session?.capture(b.build(), null, bgHandler)
                    b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
                    session?.setRepeatingRequest(b.build(), faceCallback, bgHandler)
                } catch (_: Exception) {}
            }
        }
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
        if (glActive) { texture.setTransform(Matrix()); return }
        val rotation = windowManager.defaultDisplay.rotation
        val m = Matrix()
        val viewRect = android.graphics.RectF(0f, 0f, w, h)
        val bufferRect = android.graphics.RectF(0f, 0f, previewSize.height.toFloat(), previewSize.width.toFloat())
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
    // Photos
    // =====================================================================

    @Suppress("DEPRECATION")
    private fun orientationHint(): Int {
        val c = chars ?: return 0
        val sensorOrientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val deg = when (windowManager.defaultDisplay.rotation) {
            Surface.ROTATION_0 -> 0; Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; else -> 270
        }
        val front = c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        return if (front) (sensorOrientation + deg) % 360 else (sensorOrientation - deg + 360) % 360
    }

    private fun takePhoto() {
        val d = device ?: return
        previewBox.alpha = 0.3f
        ui.postDelayed({ previewBox.alpha = 1f }, 90)

        if (glActive) {
            renderer?.takeSnapshot { bmp ->
                if (bmp != null) bgHandler?.post { savePhoto { os -> bmp.compress(Bitmap.CompressFormat.JPEG, 95, os) } }
            }
            return
        }
        val s = session
        if (recording || s == null || jpegReader == null) {
            // Grab the current preview frame instead (lower resolution, but works while recording)
            val bmp = texture.bitmap ?: return
            bgHandler?.post { savePhoto { os -> bmp.compress(Bitmap.CompressFormat.JPEG, 95, os) } }
            return
        }
        try {
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            b.addTarget(jpegReader!!.surface)
            applySettings(b)
            b.set(CaptureRequest.JPEG_ORIENTATION, orientationHint())
            b.set(CaptureRequest.JPEG_QUALITY, 95.toByte())
            s.capture(b.build(), null, bgHandler)
        } catch (e: Exception) {
            toast("Photo failed: ${e.message}")
        }
    }

    private fun savePhoto(write: (OutputStream) -> Unit) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "FRL_$stamp.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Frameline")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return
        try {
            contentResolver.openOutputStream(uri)?.use { write(it) }
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            contentResolver.update(uri, done, null, null)
            toast("Photo saved to Pictures/Frameline")
        } catch (e: Exception) {
            try { contentResolver.delete(uri, null, null) } catch (_: Exception) {}
            toast("Could not save photo")
        }
    }

    // =====================================================================
    // Recording
    // =====================================================================

    private fun currentBitrate(): Int {
        val h = videoSizes.getOrNull(resIndex)?.height ?: 1080
        val base = when { h >= 2160 -> 50_000_000; h >= 1080 -> 20_000_000; else -> 10_000_000 }
        return if (fpsOptions[fpsIndex] > 30) (base * 1.5).toInt() else base
    }

    private fun prepareRecorder() {
        val size = videoSizes[resIndex]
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
        @Suppress("DEPRECATION")
        val r = MediaRecorder()
        if (audio) {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            effectiveMic()?.let { r.setPreferredDevice(it) }
        }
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
        // The blur pipeline already outputs upright frames; the direct path needs the hint.
        r.setOrientationHint(if (glActive) 0 else orientationHint())
        r.prepare()
        recorder = r
    }

    private fun startRecording() {
        if (device == null) return
        stopMeter()
        try { prepareRecorder() } catch (e: Exception) {
            toast("Recorder setup failed: ${e.message}")
            discardOutput(); startMeter(); return
        }
        if (glActive && renderer != null) {
            try {
                recorder!!.start()
            } catch (e: Exception) {
                toast("Recorder failed: ${e.message}")
                abortRecording(); return
            }
            val sz = videoSizes[resIndex]
            renderer!!.setRecorderSurface(recorder!!.surface, sz.width, sz.height)
            recording = true
            recordStart = SystemClock.elapsedRealtime()
            onRecordingStarted()
        } else {
            closeSession()
            startSession(true)
        }
    }

    private fun onRecordingStarted() {
        btnRec.setBackgroundResource(R.drawable.record_active)
        tvTimecode.setTextColor(0xFFE5484D.toInt())
        ui.post(timecodeRunnable)
        ui.post(recMeterRunnable)
    }

    private fun stopRecording(restartPreview: Boolean) {
        val r = recorder ?: return
        recording = false
        ui.removeCallbacks(timecodeRunnable)
        ui.removeCallbacks(recMeterRunnable)
        var ok = true
        if (glActive) {
            renderer?.clearRecorderSurface()
            try { r.stop() } catch (_: RuntimeException) { ok = false }
        } else {
            try { session?.stopRepeating(); session?.abortCaptures() } catch (_: Exception) {}
            closeSession()
            try { r.stop() } catch (_: RuntimeException) { ok = false }
        }
        try { r.reset(); r.release() } catch (_: Exception) {}
        recorder = null
        if (ok) finalizeOutput() else { discardOutput(); toast("Clip too short, discarded") }
        btnRec.setBackgroundResource(R.drawable.record_idle)
        tvTimecode.setTextColor(0xFFFFFFFF.toInt())
        tvTimecode.text = "00:00:00:00"
        if (restartPreview) {
            if (!glActive) startSession(false)
            startMeter()
        }
    }

    private fun abortRecording() {
        recording = false
        ui.removeCallbacks(timecodeRunnable)
        ui.removeCallbacks(recMeterRunnable)
        if (glActive) renderer?.clearRecorderSurface()
        try { recorder?.reset(); recorder?.release() } catch (_: Exception) {}
        recorder = null
        discardOutput()
        btnRec.setBackgroundResource(R.drawable.record_idle)
        tvTimecode.setTextColor(0xFFFFFFFF.toInt())
        if (!glActive) { closeSession(); startSession(false) }
        startMeter()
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
    // Microphones (phone, 3.5mm headset mic, USB-C) and the sound meter
    // =====================================================================

    private fun isExternalMic(d: AudioDeviceInfo) =
        d.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                d.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                d.type == AudioDeviceInfo.TYPE_USB_HEADSET

    private fun micLabel(d: AudioDeviceInfo): String {
        val base = when (d.type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Phone mic"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "3.5mm mic"
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB-C mic"
            else -> "Mic"
        }
        val name = d.productName?.toString()?.trim().orEmpty()
        return if (name.isNotEmpty() && d.type != AudioDeviceInfo.TYPE_BUILTIN_MIC) "$base ($name)" else base
    }

    private fun micName(): String {
        if (micIndex == 0) {
            val ext = effectiveMic()
            return if (ext != null) "AUTO > ${micLabel(ext)}" else "AUTO"
        }
        return micDevices.getOrNull(micIndex - 1)?.let { micLabel(it) } ?: "AUTO"
    }

    /** AUTO prefers a plugged-in USB mic, then a 3.5mm mic, otherwise lets Android choose. */
    private fun effectiveMic(): AudioDeviceInfo? {
        if (micIndex > 0) return micDevices.getOrNull(micIndex - 1)
        return micDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
            ?: micDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }
    }

    private fun refreshMics() {
        val ok = setOf(
            AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET)
        micDevices = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).filter { it.type in ok }
        if (micIndex > micDevices.size) micIndex = 0
        refreshHud()
    }

    private val audioCb = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            refreshMics()
            addedDevices.firstOrNull { isExternalMic(it) }?.let { toast("Mic connected: ${micLabel(it)}") }
            restartMeter()
        }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            refreshMics()
            if (removedDevices.any { isExternalMic(it) }) toast("External mic disconnected")
            restartMeter()
        }
    }

    private fun levelOf(peak: Int): Float {
        if (peak <= 0) return 0f
        return ((20.0 * log10(peak / 32768.0) + 60.0) / 60.0).toFloat().coerceIn(0f, 1f)
    }

    private fun restartMeter() { stopMeter(); startMeter() }

    private fun startMeter() {
        if (!showMeter || recording || meterThread != null) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        meterRun = true
        val dev = effectiveMic()
        meterThread = Thread {
            var ar: AudioRecord? = null
            try {
                val rate = 44100
                val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                ar = AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, max(minBuf, 4096) * 2)
                if (ar.state != AudioRecord.STATE_INITIALIZED) return@Thread
                if (dev != null) ar.setPreferredDevice(dev)
                ar.startRecording()
                val buf = ShortArray(1024)
                while (meterRun) {
                    val n = ar.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    var peak = 0
                    for (i in 0 until n) { val a = abs(buf[i].toInt()); if (a > peak) peak = a }
                    val lv = levelOf(peak)
                    ui.post { meterView.push(lv) }
                }
            } catch (_: Exception) {
            } finally {
                try { ar?.stop() } catch (_: Exception) {}
                try { ar?.release() } catch (_: Exception) {}
            }
        }.also { it.start() }
    }

    private fun stopMeter() {
        meterRun = false
        try { meterThread?.join(600) } catch (_: Exception) {}
        meterThread = null
    }

    /** While recording, the level comes from the recorder itself (the mic can't be shared). */
    private val recMeterRunnable = object : Runnable {
        override fun run() {
            if (!recording) return
            val amp = try { recorder?.maxAmplitude ?: 0 } catch (_: Exception) { 0 }
            if (showMeter) meterView.push(levelOf(amp))
            ui.postDelayed(this, 50)
        }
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
