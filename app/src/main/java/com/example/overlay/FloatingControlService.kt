package com.example.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.VirtualCamPreferences
import com.example.data.VirtualCamRuntimeCache
import com.example.ipc.VirtualCamContract
import com.example.model.ColorTintMode
import com.example.model.MediaSourceType
import com.example.model.RotationMode
import com.example.model.VirtualCamConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class FloatingControlService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val holdHandler = Handler(Looper.getMainLooper())
    private val prefs by lazy { VirtualCamPreferences(applicationContext) }
    private var collectJob: Job? = null
    private var saveJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotifiedLiveness: Boolean? = null

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null

    private var miniBubbleView: View? = null
    private var expandedPanelView: View? = null

    // Video Slots (V1 / V2 / V3)
    private var slot1BtnView: TextView? = null
    private var slot2BtnView: TextView? = null
    private var slot3BtnView: TextView? = null

    // Transform buttons
    private var rotBtnView: TextView? = null
    private var mirrorBtnView: TextView? = null
    private var flipBtnView: TextView? = null
    private var livenessBtnView: TextView? = null
    private var micBtnView: TextView? = null

    // Position & Zoom
    private var posLabelView: TextView? = null
    private var zoomLabelView: TextView? = null
    private var zoomResetBtnView: TextView? = null

    // Independent Width (ScaleX) & Height (ScaleY)
    private var scaleWResetBtnView: TextView? = null
    private var scaleHResetBtnView: TextView? = null

    // Color Reflection (RGB)
    private var tintIntensityLabelView: TextView? = null
    private val tintBtnViews = LinkedHashMap<ColorTintMode, TextView>()

    private var isExpanded = false

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("WakelockTimeout")
    override fun onCreate() {
        super.onCreate()
        isBridgeAliveFlow.value = true
        com.example.ipc.LocalMediaBridgeServer.ensureStarted(this)
        createNotificationChannel()
        val initialLiveness = VirtualCamRuntimeCache.latest.livenessEnabled
        lastNotifiedLiveness = initialLiveness
        startForegroundWithType(buildNotification(initialLiveness))

        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PhantomCam:BridgeLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        }

        collectJob = serviceScope.launch {
            prefs.configFlow.collect { cfg ->
                if (saveJob?.isActive == true) return@collect
                VirtualCamRuntimeCache.update(cfg)
                updateOverlayVisuals(cfg)
                if (lastNotifiedLiveness != cfg.livenessEnabled) {
                    lastNotifiedLiveness = cfg.livenessEnabled
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIF_ID, buildNotification(cfg.livenessEnabled))
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        com.example.ipc.LocalMediaBridgeServer.ensureStarted(this)
        when (intent?.action) {
            VirtualCamContract.ACTION_OVERLAY_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            VirtualCamContract.ACTION_HIDE_BUBBLE -> {
                detachFloatingBubble()
            }
            VirtualCamContract.ACTION_SHOW_BUBBLE -> {
                if (Settings.canDrawOverlays(this)) {
                    attachFloatingBubble()
                }
            }
            VirtualCamContract.ACTION_START_BRIDGE -> {
                val showBubble = intent.getBooleanExtra(VirtualCamContract.EXTRA_SHOW_BUBBLE, false)
                if (showBubble && Settings.canDrawOverlays(this)) {
                    attachFloatingBubble()
                }
            }
            else -> {
                val showBubble = intent?.getBooleanExtra(VirtualCamContract.EXTRA_SHOW_BUBBLE, true) ?: false
                if (showBubble && Settings.canDrawOverlays(this)) {
                    attachFloatingBubble()
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isBridgeAliveFlow.value = false
        holdHandler.removeCallbacksAndMessages(null)
        saveJob?.cancel()
        detachFloatingBubble()
        collectJob?.cancel()
        serviceScope.cancel()
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
        super.onDestroy()
    }

    private fun detachFloatingBubble() {
        holdHandler.removeCallbacksAndMessages(null)
        overlayView?.let { runCatching { windowManager?.removeView(it) } }
        overlayView = null
        overlayParams = null
        miniBubbleView = null
        expandedPanelView = null
        slot1BtnView = null
        slot2BtnView = null
        slot3BtnView = null
        rotBtnView = null
        mirrorBtnView = null
        flipBtnView = null
        livenessBtnView = null
        micBtnView = null
        posLabelView = null
        zoomLabelView = null
        zoomResetBtnView = null
        scaleWResetBtnView = null
        scaleHResetBtnView = null
        tintIntensityLabelView = null
        tintBtnViews.clear()
        isExpanded = false
        isRunningFlow.value = false
    }

    private fun startForegroundWithType(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachFloatingBubble() {
        if (overlayView != null) {
            isRunningFlow.value = true
            return
        }
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val density = resources.displayMetrics.density
        val minTouch = (42 * density).toInt()
        val compactTouch = (36 * density).toInt()
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (savedOverlayX >= 0) savedOverlayX else (24 * density).toInt()
            y = if (savedOverlayY >= 0) savedOverlayY else (140 * density).toInt()
        }
        overlayParams = params

        val rootContainer = object : LinearLayout(this) {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f
            private var isDragging = false

            private fun recordDown(ev: MotionEvent) {
                initialX = params.x
                initialY = params.y
                initialTouchX = ev.rawX
                initialTouchY = ev.rawY
                isDragging = false
            }

            private fun moveOverlay(ev: MotionEvent) {
                val dx = (ev.rawX - initialTouchX).toInt()
                val dy = (ev.rawY - initialTouchY).toInt()
                val (screenW, screenH) = getScreenBounds(wm)
                val maxX = (screenW - width).coerceAtLeast(0)
                val maxY = (screenH - height).coerceAtLeast(0)
                params.x = (initialX + dx).coerceIn(0, maxX)
                params.y = (initialY + dy).coerceIn(0, maxY)
                savedOverlayX = params.x
                savedOverlayY = params.y
                runCatching { wm.updateViewLayout(this, params) }
            }

            override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        recordDown(ev)
                        return false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = abs(ev.rawX - initialTouchX)
                        val dy = abs(ev.rawY - initialTouchY)
                        if (dx > touchSlop || dy > touchSlop) {
                            isDragging = true
                            holdHandler.removeCallbacksAndMessages(null)
                            return true
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        isDragging = false
                    }
                }
                return super.onInterceptTouchEvent(ev)
            }

            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        recordDown(ev)
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!isDragging) {
                            val dx = abs(ev.rawX - initialTouchX)
                            val dy = abs(ev.rawY - initialTouchY)
                            if (dx > touchSlop || dy > touchSlop) {
                                isDragging = true
                            }
                        }
                        if (isDragging) {
                            moveOverlay(ev)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        isDragging = false
                        return true
                    }
                }
                return super.onTouchEvent(ev)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
        }

        // 1. Compact circular mini floating button
        val miniBubble = TextView(this).apply {
            text = "PC"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FF22D3EE"))
            gravity = Gravity.CENTER
            width = (46 * density).toInt()
            height = (46 * density).toInt()
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#EB0B1220"))
                setStroke((2f * density).toInt(), Color.parseColor("#FF22D3EE"))
            }
            elevation = 12 * density
            contentDescription = "Open Phantom Cam quick controls"
            setOnClickListener { setExpanded(true, wm) }
        }
        miniBubbleView = miniBubble

        // 2. Expanded compact panel
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding((9 * density).toInt(), (6 * density).toInt(), (9 * density).toInt(), (8 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F00B1220"))
                cornerRadius = 18 * density
                setStroke((1.5f * density).toInt(), Color.parseColor("#FF22D3EE"))
            }
            elevation = 14 * density
        }
        expandedPanelView = panel

        // Header Row
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((4 * density).toInt(), 0, 0, (4 * density).toInt())
        }
        val titleTxt = TextView(this).apply {
            text = "⋮⋮ Phantom Cam"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFE2E8F0"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val collapseBtn = makeHeaderIconButton("−", compactTouch, density) {
            setExpanded(false, wm)
        }
        val closeBtn = makeHeaderIconButton("✕", compactTouch, density) {
            if (VirtualCamRuntimeCache.latest.enabled) {
                detachFloatingBubble()
            } else {
                stopSelf()
            }
        }
        headerRow.addView(titleTxt)
        headerRow.addView(collapseBtn)
        headerRow.addView(closeBtn)

        // Row 1: Video Slots (V1 / V2 / V3)
        val slotRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (2 * density).toInt(), 0, (5 * density).toInt())
        }
        slot1BtnView = makeChipButton("▶ V1", density, compactTouch) { switchVideoSlot(1) }
        slot2BtnView = makeChipButton("▶ V2", density, compactTouch) { switchVideoSlot(2) }
        slot3BtnView = makeChipButton("▶ V3", density, compactTouch) { switchVideoSlot(3) }
        slotRow.addView(slot1BtnView)
        slotRow.addView(slot2BtnView)
        slotRow.addView(slot3BtnView)

        // Row 2: Transform (Rotate, Mirror, Flip, Liveness, Virtual Mic)
        val transformRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, (5 * density).toInt())
        }
        val rotBtn = makeChipButton("↻ 0°", density, compactTouch) {
            updatePrefs { cfg ->
                val nextMode = when (cfg.rotationMode) {
                    RotationMode.AUTO, RotationMode.DEG_0 -> RotationMode.DEG_90
                    RotationMode.DEG_90 -> RotationMode.DEG_180
                    RotationMode.DEG_180 -> RotationMode.DEG_270
                    RotationMode.DEG_270 -> RotationMode.DEG_0
                }
                cfg.copy(rotationMode = nextMode)
            }
        }.also { rotBtnView = it }

        val mirrorBtn = makeChipButton("⇄ Mir", density, compactTouch) {
            updatePrefs { cfg -> cfg.copy(mirrorHorizontal = !cfg.mirrorHorizontal) }
        }.also { mirrorBtnView = it }

        val flipBtn = makeChipButton("⇅ Flp", density, compactTouch) {
            updatePrefs { cfg -> cfg.copy(flipVertical = !cfg.flipVertical) }
        }.also { flipBtnView = it }

        val livenessBtn = makeChipButton("〰 Live", density, compactTouch) {
            updatePrefs { cfg -> cfg.copy(livenessEnabled = !cfg.livenessEnabled) }
        }.also { livenessBtnView = it }

        val micBtn = makeChipButton("🎙 Mic", density, compactTouch) {
            updatePrefs { cfg -> cfg.copy(audioEnabled = !cfg.audioEnabled) }
        }.also { micBtnView = it }

        transformRow.addView(rotBtn)
        transformRow.addView(mirrorBtn)
        transformRow.addView(flipBtn)
        transformRow.addView(livenessBtn)
        transformRow.addView(micBtn)

        // Row 3: Fine Position D-Pad
        val posLabel = TextView(this).apply {
            text = "Move: 0%, 0%"
            textSize = 10f
            setTextColor(Color.parseColor("#FF94A3B8"))
            gravity = Gravity.CENTER
            setPadding(0, (1 * density).toInt(), 0, (3 * density).toInt())
        }.also { posLabelView = it }

        val dpadRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        dpadRow.addView(makeNudgeButton("◀", density, minTouch, dx = -NUDGE_TAP_STEP, dy = 0f))
        dpadRow.addView(makeNudgeButton("▲", density, minTouch, dx = 0f, dy = NUDGE_TAP_STEP))
        dpadRow.addView(
            makeChipButton("●", density, minTouch) {
                updatePrefs { cfg -> cfg.copy(panOffsetX = 0f, panOffsetY = 0f) }
            }
        )
        dpadRow.addView(makeNudgeButton("▼", density, minTouch, dx = 0f, dy = -NUDGE_TAP_STEP))
        dpadRow.addView(makeNudgeButton("▶", density, minTouch, dx = NUDGE_TAP_STEP, dy = 0f))

        // Row 4: Zoom
        val zoomLabel = TextView(this).apply {
            text = "Zoom: 1.00x"
            textSize = 10f
            setTextColor(Color.parseColor("#FF94A3B8"))
            gravity = Gravity.CENTER
            setPadding(0, (5 * density).toInt(), 0, (3 * density).toInt())
        }.also { zoomLabelView = it }

        val zoomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        zoomRow.addView(makeRepeatableButton("− Out", density, compactTouch) { zoomBy(-ZOOM_TAP_STEP) })
        zoomRow.addView(
            makeChipButton("1.00x", density, compactTouch) {
                updatePrefs { cfg -> cfg.copy(zoomLevel = 1.0f) }
            }.also { zoomResetBtnView = it }
        )
        zoomRow.addView(makeRepeatableButton("+ In", density, compactTouch) { zoomBy(ZOOM_TAP_STEP) })

        // Row 5: Independent Width (W) & Height (H)
        val whRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (5 * density).toInt(), 0, (2 * density).toInt())
        }
        whRow.addView(makeRepeatableButton("W−", density, compactTouch) { scaleAxisBy(dx = -SCALE_STEP, dy = 0f) })
        whRow.addView(
            makeChipButton("W 1.0", density, compactTouch) {
                updatePrefs { cfg -> cfg.copy(scaleX = 1.0f) }
            }.also { scaleWResetBtnView = it }
        )
        whRow.addView(makeRepeatableButton("W+", density, compactTouch) { scaleAxisBy(dx = SCALE_STEP, dy = 0f) })

        val whRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (3 * density).toInt(), 0, (2 * density).toInt())
        }
        whRow2.addView(makeRepeatableButton("H−", density, compactTouch) { scaleAxisBy(dx = 0f, dy = -SCALE_STEP) })
        whRow2.addView(
            makeChipButton("H 1.0", density, compactTouch) {
                updatePrefs { cfg -> cfg.copy(scaleY = 1.0f) }
            }.also { scaleHResetBtnView = it }
        )
        whRow2.addView(makeRepeatableButton("H+", density, compactTouch) { scaleAxisBy(dx = 0f, dy = SCALE_STEP) })

        // Row 6: Color Reflection (RGB Flash) + Intensity
        val tintLabel = TextView(this).apply {
            text = "Color Light: Off (35%)"
            textSize = 10f
            setTextColor(Color.parseColor("#FF94A3B8"))
            gravity = Gravity.CENTER
            setPadding(0, (5 * density).toInt(), 0, (3 * density).toInt())
        }.also { tintIntensityLabelView = it }

        val tintRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val tintItems = listOf(
            ColorTintMode.NONE to "Off",
            ColorTintMode.RED to "R",
            ColorTintMode.GREEN to "G",
            ColorTintMode.BLUE to "B",
            ColorTintMode.YELLOW to "Y",
            ColorTintMode.WHITE to "W"
        )
        tintItems.forEach { (mode, shortLabel) ->
            val btn = makeChipButton(shortLabel, density, compactTouch) {
                updatePrefs { cfg -> cfg.copy(colorTintMode = mode) }
            }
            tintBtnViews[mode] = btn
            tintRow.addView(btn)
        }

        val tintStrengthRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (4 * density).toInt(), 0, 0)
        }
        tintStrengthRow.addView(makeRepeatableButton("Light −", density, compactTouch) { tintIntensityBy(-0.05f) })
        tintStrengthRow.addView(makeRepeatableButton("Light +", density, compactTouch) { tintIntensityBy(0.05f) })

        panel.addView(headerRow)
        panel.addView(slotRow)
        panel.addView(transformRow)
        panel.addView(posLabel)
        panel.addView(dpadRow)
        panel.addView(zoomLabel)
        panel.addView(zoomRow)
        panel.addView(whRow)
        panel.addView(whRow2)
        panel.addView(tintLabel)
        panel.addView(tintRow)
        panel.addView(tintStrengthRow)

        rootContainer.addView(miniBubble)
        rootContainer.addView(panel)

        overlayView = rootContainer
        runCatching {
            wm.addView(rootContainer, params)
            isRunningFlow.value = true
            updateOverlayVisuals(VirtualCamRuntimeCache.latest)
        }.onFailure {
            overlayView = null
            isRunningFlow.value = false
        }
    }

    private fun switchVideoSlot(slot: Int) {
        updatePrefs { cfg ->
            val slotPath = cfg.pathForSlot(slot)
            val slotName = cfg.nameForSlot(slot)
            if (slotPath.isNotBlank()) {
                cfg.copy(
                    sourceType = MediaSourceType.VIDEO,
                    activeVideoSlot = slot,
                    mediaPath = slotPath,
                    mediaDisplayName = slotName
                )
            } else {
                cfg.copy(activeVideoSlot = slot)
            }
        }
    }

    private fun setExpanded(expand: Boolean, wm: WindowManager) {
        isExpanded = expand
        miniBubbleView?.visibility = if (expand) View.GONE else View.VISIBLE
        expandedPanelView?.visibility = if (expand) View.VISIBLE else View.GONE
        val container = overlayView ?: return
        val params = overlayParams ?: return
        container.post {
            val (screenW, screenH) = getScreenBounds(wm)
            val maxX = (screenW - container.width).coerceAtLeast(0)
            val maxY = (screenH - container.height).coerceAtLeast(0)
            params.x = params.x.coerceIn(0, maxX)
            params.y = params.y.coerceIn(0, maxY)
            savedOverlayX = params.x
            savedOverlayY = params.y
            runCatching { wm.updateViewLayout(container, params) }
        }
    }

    private fun getScreenBounds(wm: WindowManager): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun makeHeaderIconButton(
        symbol: String,
        minTouch: Int,
        density: Float,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = symbol
            textSize = 14f
            setTextColor(Color.parseColor("#FF94A3B8"))
            gravity = Gravity.CENTER
            minWidth = minTouch
            minHeight = minTouch
            setPadding((6 * density).toInt(), 0, (6 * density).toInt(), 0)
            setOnClickListener { onClick() }
        }
    }

    private fun makeChipButton(
        label: String,
        density: Float,
        minTouch: Int,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFE2E8F0"))
            gravity = Gravity.CENTER
            minWidth = minTouch
            minHeight = minTouch
            setPadding((5 * density).toInt(), 0, (5 * density).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (3 * density).toInt()
            }
            background = chipBg(active = false, density = density)
            setOnClickListener { onClick() }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeNudgeButton(
        symbol: String,
        density: Float,
        minTouch: Int,
        dx: Float,
        dy: Float
    ): TextView {
        return makeRepeatableButton(symbol, density, minTouch) {
            nudgeBy(dx, dy)
        }.apply { textSize = 13f }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeRepeatableButton(
        label: String,
        density: Float,
        minTouch: Int,
        action: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FF22D3EE"))
            gravity = Gravity.CENTER
            minWidth = minTouch
            minHeight = minTouch
            setPadding((8 * density).toInt(), 0, (8 * density).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (4 * density).toInt()
            }
            background = chipBg(active = false, density = density)

            val repeatRunnable = object : Runnable {
                override fun run() {
                    action()
                    holdHandler.postDelayed(this, NUDGE_REPEAT_MS)
                }
            }

            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        action()
                        holdHandler.removeCallbacks(repeatRunnable)
                        holdHandler.postDelayed(repeatRunnable, NUDGE_INITIAL_DELAY_MS)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        holdHandler.removeCallbacks(repeatRunnable)
                        true
                    }
                    else -> false
                }
            }
        }
    }

    private fun nudgeBy(dx: Float, dy: Float) {
        updatePrefs { cfg ->
            val nx = (cfg.panOffsetX + dx).coerceIn(-MAX_PAN_OFFSET, MAX_PAN_OFFSET)
            val ny = (cfg.panOffsetY + dy).coerceIn(-MAX_PAN_OFFSET, MAX_PAN_OFFSET)
            cfg.copy(panOffsetX = nx, panOffsetY = ny)
        }
    }

    private fun zoomBy(delta: Float) {
        updatePrefs { cfg ->
            val next = (cfg.zoomLevel + delta).coerceIn(MIN_ZOOM, MAX_ZOOM)
            val rounded = (next * 100f).roundToInt() / 100f
            cfg.copy(zoomLevel = rounded)
        }
    }

    private fun scaleAxisBy(dx: Float, dy: Float) {
        updatePrefs { cfg ->
            val nx = ((cfg.scaleX + dx).coerceIn(0.4f, 2.5f) * 100f).roundToInt() / 100f
            val ny = ((cfg.scaleY + dy).coerceIn(0.4f, 2.5f) * 100f).roundToInt() / 100f
            cfg.copy(scaleX = nx, scaleY = ny)
        }
    }

    private fun tintIntensityBy(delta: Float) {
        updatePrefs { cfg ->
            val next = ((cfg.colorTintIntensity + delta).coerceIn(0.05f, 0.85f) * 100f).roundToInt() / 100f
            cfg.copy(colorTintIntensity = next)
        }
    }

    private fun updatePrefs(transform: (VirtualCamConfig) -> VirtualCamConfig) {
        val current = VirtualCamRuntimeCache.latest
        val updated = transform(current).let { next ->
            next.copy(configVersion = maxOf(current.configVersion + 1L, next.configVersion))
        }
        VirtualCamRuntimeCache.update(updated)
        updateOverlayVisuals(updated)

        if (lastNotifiedLiveness != updated.livenessEnabled) {
            lastNotifiedLiveness = updated.livenessEnabled
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(updated.livenessEnabled))
        }

        saveJob?.cancel()
        saveJob = serviceScope.launch(Dispatchers.IO) {
            delay(150L)
            runCatching {
                prefs.update { updated }
            }
        }
    }

    private fun chipBg(active: Boolean, density: Float, activeColorHex: String = "#FF06D6A0"): GradientDrawable {
        return GradientDrawable().apply {
            cornerRadius = 10 * density
            if (active) {
                val strokeColor = Color.parseColor(activeColorHex)
                val fillColor = Color.argb(65, Color.red(strokeColor), Color.green(strokeColor), Color.blue(strokeColor))
                setColor(fillColor)
                setStroke((1.2f * density).toInt(), strokeColor)
            } else {
                setColor(Color.parseColor("#FF162033"))
                setStroke((1f * density).toInt(), Color.parseColor("#FF334155"))
            }
        }
    }

    private fun updateOverlayVisuals(cfg: VirtualCamConfig) {
        val density = resources.displayMetrics.density

        // Video Slots
        listOf(1 to slot1BtnView, 2 to slot2BtnView, 3 to slot3BtnView).forEach { (slot, view) ->
            val isActive = cfg.activeVideoSlot == slot && cfg.sourceType == MediaSourceType.VIDEO
            val hasFile = cfg.pathForSlot(slot).isNotBlank()
            view?.apply {
                text = if (hasFile) "▶ V$slot" else "V$slot"
                setTextColor(
                    when {
                        isActive -> Color.parseColor("#FF06D6A0")
                        hasFile -> Color.parseColor("#FFE2E8F0")
                        else -> Color.parseColor("#FF64748B")
                    }
                )
                background = chipBg(isActive, density)
            }
        }

        // Transform
        val rotDeg = cfg.effectiveRotationDegrees()
        rotBtnView?.apply {
            text = "↻ ${rotDeg}°"
            val active = rotDeg != 0
            setTextColor(if (active) Color.parseColor("#FF06D6A0") else Color.parseColor("#FFE2E8F0"))
            background = chipBg(active, density)
        }
        mirrorBtnView?.apply {
            setTextColor(if (cfg.mirrorHorizontal) Color.parseColor("#FF06D6A0") else Color.parseColor("#FFE2E8F0"))
            background = chipBg(cfg.mirrorHorizontal, density)
        }
        flipBtnView?.apply {
            setTextColor(if (cfg.flipVertical) Color.parseColor("#FF06D6A0") else Color.parseColor("#FFE2E8F0"))
            background = chipBg(cfg.flipVertical, density)
        }
        livenessBtnView?.apply {
            setTextColor(if (cfg.livenessEnabled) Color.parseColor("#FF06D6A0") else Color.parseColor("#FFE2E8F0"))
            background = chipBg(cfg.livenessEnabled, density)
        }
        micBtnView?.apply {
            text = if (cfg.audioEnabled) "🎙 ON" else "🎙 Mic"
            setTextColor(if (cfg.audioEnabled) Color.parseColor("#FF06D6A0") else Color.parseColor("#FFE2E8F0"))
            background = chipBg(cfg.audioEnabled, density)
        }

        // Position & Zoom
        posLabelView?.text = "Move: ${(cfg.panOffsetX * 100).toInt()}%, ${(cfg.panOffsetY * 100).toInt()}%"
        val zoomFormatted = String.format(Locale.US, "%.2fx", cfg.zoomLevel.coerceIn(MIN_ZOOM, MAX_ZOOM))
        val zoomActive = abs(cfg.zoomLevel - 1.0f) > 0.01f
        zoomLabelView?.text = "Zoom: $zoomFormatted"
        zoomResetBtnView?.apply {
            text = zoomFormatted
            setTextColor(if (zoomActive) Color.parseColor("#FF06D6A0") else Color.parseColor("#FFE2E8F0"))
            background = chipBg(zoomActive, density)
        }

        // Scale X / Y
        val wActive = abs(cfg.scaleX - 1.0f) > 0.01f
        scaleWResetBtnView?.apply {
            text = String.format(Locale.US, "W %.2f", cfg.scaleX)
            setTextColor(if (wActive) Color.parseColor("#FF06D6A0") else Color.parseColor("#FFE2E8F0"))
            background = chipBg(wActive, density)
        }
        val hActive = abs(cfg.scaleY - 1.0f) > 0.01f
        scaleHResetBtnView?.apply {
            text = String.format(Locale.US, "H %.2f", cfg.scaleY)
            setTextColor(if (hActive) Color.parseColor("#FF06D6A0") else Color.parseColor("#FFE2E8F0"))
            background = chipBg(hActive, density)
        }

        // Color Tint
        val pct = (cfg.colorTintIntensity * 100).roundToInt()
        tintIntensityLabelView?.text = "Color Light: ${cfg.colorTintMode.label} ($pct%)"
        tintBtnViews.forEach { (mode, btn) ->
            val active = cfg.colorTintMode == mode
            val hex = when (mode) {
                ColorTintMode.RED -> "#FFFF4D4D"
                ColorTintMode.GREEN -> "#FF22C55E"
                ColorTintMode.BLUE -> "#FF3B82F6"
                ColorTintMode.YELLOW -> "#FFEAB308"
                ColorTintMode.WHITE -> "#FFFFFFFF"
                ColorTintMode.NONE -> "#FF06D6A0"
            }
            btn.setTextColor(if (active) Color.parseColor(hex) else Color.parseColor("#FFE2E8F0"))
            btn.background = chipBg(active, density, hex)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(livenessOn: Boolean): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getBroadcast(
            this,
            2,
            Intent(this, OverlayActionReceiver::class.java).setAction(VirtualCamContract.ACTION_OVERLAY_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val statusText = if (livenessOn) {
            "Virtual Camera + Liveness Active"
        } else {
            "Virtual Camera Engine Ready"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(statusText)
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .addAction(0, getString(R.string.notif_stop_action), stopIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "minati_vcam_overlay"
        private const val NOTIF_ID = 4041
        private const val NUDGE_TAP_STEP = 0.012f
        private const val NUDGE_INITIAL_DELAY_MS = 260L
        private const val NUDGE_REPEAT_MS = 120L
        private const val MAX_PAN_OFFSET = 0.45f
        private const val ZOOM_TAP_STEP = 0.05f
        private const val SCALE_STEP = 0.04f
        private const val MIN_ZOOM = 0.5f
        private const val MAX_ZOOM = 3.0f

        @Volatile
        private var savedOverlayX = -1
        @Volatile
        private var savedOverlayY = -1
        private val isRunningFlow = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = isRunningFlow.asStateFlow()
        private val isBridgeAliveFlow = MutableStateFlow(false)
        val isBridgeAlive: StateFlow<Boolean> = isBridgeAliveFlow.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, FloatingControlService::class.java).apply {
                action = VirtualCamContract.ACTION_SHOW_BUBBLE
                putExtra(VirtualCamContract.EXTRA_SHOW_BUBBLE, true)
            }
            startForegroundSafe(context, intent)
        }

        fun startBridge(context: Context) {
            if (isBridgeAliveFlow.value) return
            val intent = Intent(context, FloatingControlService::class.java).apply {
                action = VirtualCamContract.ACTION_START_BRIDGE
                putExtra(VirtualCamContract.EXTRA_SHOW_BUBBLE, false)
            }
            startForegroundSafe(context, intent)
        }

        fun hideBubble(context: Context) {
            if (!isBridgeAliveFlow.value) return
            runCatching {
                context.startService(
                    Intent(context, FloatingControlService::class.java)
                        .setAction(VirtualCamContract.ACTION_HIDE_BUBBLE)
                )
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingControlService::class.java))
        }

        private fun startForegroundSafe(context: Context, intent: Intent) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }
    }
}
