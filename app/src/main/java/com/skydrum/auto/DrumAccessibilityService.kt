package com.skydrum.auto

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

class DrumAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: DrumAccessibilityService? = null
            private set
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var windowManager: WindowManager

    private var barView: View? = null
    private var barLp: WindowManager.LayoutParams? = null
    private var btnPlayOverlay: TextView? = null
    private var btnCalibOverlay: TextView? = null

    private val padViews = arrayOfNulls<TextView>(DrumPresets.PADS)
    private val padLps = arrayOfNulls<WindowManager.LayoutParams>(DrumPresets.PADS)
    private var padPoints: MutableList<PadPoint> = mutableListOf()

    private var overlayVisible = false
    private var isCalibrating = false
    private var isLandscape = true

    private val playbackListener = object : DrumPlaybackController.Listener {
        override fun onPlayStateChanged(playing: Boolean, paused: Boolean) {
            updatePlayButton(playing, paused)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        padPoints = loadOrDefaultPads(isLandscape).toMutableList()
        instance = this
        DrumPlaybackController.addListener(playbackListener)
        DrumPlaybackController.notifyServiceChanged(true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Không cần xử lý sự kiện UI hệ thống
    }

    override fun onInterrupt() {
        DrumPlaybackController.stop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val newLand = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (newLand == isLandscape) return
        if (overlayVisible) {
            captureAndSaveAllPads(isLandscape)
            saveCurrentBarPos(isLandscape)
        }
        isLandscape = newLand
        padPoints = loadOrDefaultPads(isLandscape).toMutableList()
        if (overlayVisible) {
            repositionOverlayForOrientation()
        }
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        DrumPlaybackController.stop()
        DrumPlaybackController.removeListener(playbackListener)
        hideOverlay()
        if (instance === this) {
            instance = null
        }
        DrumPlaybackController.notifyServiceChanged(false)
    }

    fun isOverlayShown(): Boolean = overlayVisible

    fun toggleOverlay() {
        mainHandler.post {
            if (overlayVisible) hideOverlay() else showOverlay()
        }
    }

    fun showOverlay() {
        mainHandler.post {
            if (overlayVisible) return@post
            isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            padPoints = loadOrDefaultPads(isLandscape).toMutableList()
            createPadMarkers()
            createControlBar()
            overlayVisible = true
            isCalibrating = false
            applyCalibratingVisuals()
            updatePlayButton(DrumPlaybackController.isPlaying, DrumPlaybackController.isPaused)
            mainHandler.postDelayed({
                if (overlayVisible) captureAndSaveAllPads(isLandscape, saveToPrefs = false)
            }, 150L)
        }
    }

    fun hideOverlay() {
        mainHandler.post {
            DrumPlaybackController.stop()
            barView?.let {
                try {
                    windowManager.removeView(it)
                } catch (_: Exception) {
                }
            }
            barView = null
            barLp = null
            btnPlayOverlay = null
            btnCalibOverlay = null

            for (i in 0 until DrumPresets.PADS) {
                padViews[i]?.let {
                    try {
                        windowManager.removeView(it)
                    } catch (_: Exception) {
                    }
                }
                padViews[i] = null
                padLps[i] = null
            }
            overlayVisible = false
            isCalibrating = false
        }
    }

    fun ensureLockedBeforePlay() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (!overlayVisible) {
                showOverlay()
            } else if (isCalibrating) {
                captureAndSaveAllPads(isLandscape, saveToPrefs = true)
                isCalibrating = false
                applyCalibratingVisuals()
            }
            return
        }
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                if (overlayVisible && isCalibrating) {
                    captureAndSaveAllPads(isLandscape, saveToPrefs = true)
                    isCalibrating = false
                    applyCalibratingVisuals()
                }
            } finally {
                latch.countDown()
            }
        }
        try {
            latch.await(300L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
        }
    }

    fun tapPads(pads: List<Int>, durationMs: Long) {
        if (pads.isEmpty()) return
        val pts = padPoints
        if (pts.size < DrumPresets.PADS) return

        val (screenW, screenH) = getScreenSize()
        val maxStrokes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            GestureDescription.getMaxStrokeCount().coerceAtLeast(1)
        } else {
            8
        }
        val dur = durationMs.coerceIn(18L, 150L)
        val builder = GestureDescription.Builder()
        var added = 0

        for (padIdx in pads) {
            if (added >= maxStrokes) break
            if (padIdx !in 0 until DrumPresets.PADS) continue
            val pt = pts[padIdx]
            val x = pt.tapX.coerceIn(1f, (screenW - 2).coerceAtLeast(1).toFloat())
            val y = pt.tapY.coerceIn(1f, (screenH - 2).coerceAtLeast(1).toFloat())
            val path = Path().apply { moveTo(x, y) }
            builder.addStroke(GestureDescription.StrokeDescription(path, 0L, dur))
            added++
        }

        if (added > 0) {
            try {
                dispatchGesture(builder.build(), null, null)
            } catch (_: Exception) {
            }
        }
    }

    private fun createControlBar() {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = roundedBg(Color.parseColor("#CC0F172A"), Color.parseColor("#38BDF8"), dp(1), dp(24).toFloat())
        }

        val handle = TextView(this).apply {
            text = "⠿"
            textSize = 18f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(dp(6), dp(2), dp(8), dp(2))
        }

        val btnPlay = makeBarBtn("▶", "#16A34A")
        val btnStop = makeBarBtn("■", "#DC2626")
        val btnCalib = makeBarBtn("⌖", "#0EA5E9")
        val btnClose = makeBarBtn("✕", "#475569")

        btnPlay.setOnClickListener { DrumPlaybackController.togglePlayPause(this) }
        btnStop.setOnClickListener { DrumPlaybackController.stop() }
        btnCalib.setOnClickListener {
            if (isCalibrating) {
                captureAndSaveAllPads(isLandscape, saveToPrefs = true)
                isCalibrating = false
                applyCalibratingVisuals()
                Toast.makeText(this, "Đã khóa & lưu vị trí 8 mặt trống", Toast.LENGTH_SHORT).show()
            } else {
                DrumPlaybackController.stop()
                isCalibrating = true
                applyCalibratingVisuals()
                Toast.makeText(this, "Kéo 8 chấm 1–8 vào tâm trống, bấm ⌖ để khóa", Toast.LENGTH_SHORT).show()
            }
        }
        btnClose.setOnClickListener { hideOverlay() }

        bar.addView(handle)
        bar.addView(btnPlay, barBtnLp())
        bar.addView(btnStop, barBtnLp())
        bar.addView(btnCalib, barBtnLp())
        bar.addView(btnClose, barBtnLp())

        val (initX, initY) = AppPrefs.loadBarPos(this, isLandscape) ?: (dp(20) to dp(36))
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initX
            y = initY
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        handle.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var downRawX = 0f
            private var downRawY = 0f

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = lp.x
                        startY = lp.y
                        downRawX = event.rawX
                        downRawY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val (sw, sh) = getScreenSize()
                        lp.x = (startX + (event.rawX - downRawX).roundToInt()).coerceIn(0, (sw - bar.width).coerceAtLeast(0))
                        lp.y = (startY + (event.rawY - downRawY).roundToInt()).coerceIn(0, (sh - bar.height).coerceAtLeast(0))
                        try {
                            windowManager.updateViewLayout(bar, lp)
                        } catch (_: Exception) {
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        saveCurrentBarPos(isLandscape)
                        return true
                    }
                }
                return false
            }
        })

        windowManager.addView(bar, lp)
        barView = bar
        barLp = lp
        btnPlayOverlay = btnPlay
        btnCalibOverlay = btnCalib
    }

    private fun createPadMarkers() {
        val size = padSizePx()
        for (i in 0 until DrumPresets.PADS) {
            val pt = padPoints[i]
            val tv = TextView(this).apply {
                text = "${i + 1}"
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
            }

            val lp = WindowManager.LayoutParams(
                size,
                size,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = pt.paramX
                y = pt.paramY
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            tv.setOnTouchListener(object : View.OnTouchListener {
                private var startX = 0
                private var startY = 0
                private var downRawX = 0f
                private var downRawY = 0f

                override fun onTouch(v: View, event: MotionEvent): Boolean {
                    if (!isCalibrating) return false
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            startX = lp.x
                            startY = lp.y
                            downRawX = event.rawX
                            downRawY = event.rawY
                            return true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val (sw, sh) = getScreenSize()
                            lp.x = (startX + (event.rawX - downRawX).roundToInt()).coerceIn(0, (sw - size).coerceAtLeast(0))
                            lp.y = (startY + (event.rawY - downRawY).roundToInt()).coerceIn(0, (sh - size).coerceAtLeast(0))
                            try {
                                windowManager.updateViewLayout(v, lp)
                            } catch (_: Exception) {
                            }
                            return true
                        }
                        MotionEvent.ACTION_UP -> {
                            updateSinglePadPoint(i, v, lp)
                            return true
                        }
                    }
                    return false
                }
            })

            windowManager.addView(tv, lp)
            padViews[i] = tv
            padLps[i] = lp
        }
    }

    private fun applyCalibratingVisuals() {
        val size = padSizePx()
        for (i in 0 until DrumPresets.PADS) {
            val v = padViews[i] ?: continue
            val lp = padLps[i] ?: continue
            if (isCalibrating) {
                lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                v.alpha = 0.92f
                v.background = roundedBg(Color.parseColor("#B3D97706"), Color.parseColor("#FEF08A"), dp(2), size / 2f)
            } else {
                lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                v.alpha = 0.35f
                v.background = roundedBg(Color.parseColor("#660EA5E9"), Color.parseColor("#BAE6FD"), dp(1), size / 2f)
            }
            try {
                windowManager.updateViewLayout(v, lp)
            } catch (_: Exception) {
            }
        }
        btnCalibOverlay?.background = roundedBg(
            Color.parseColor(if (isCalibrating) "#D97706" else "#0EA5E9"),
            Color.TRANSPARENT,
            0,
            dp(16).toFloat()
        )
    }

    private fun repositionOverlayForOrientation() {
        val (bx, by) = AppPrefs.loadBarPos(this, isLandscape) ?: (dp(20) to dp(36))
        barView?.let { v ->
            barLp?.let { lp ->
                lp.x = bx
                lp.y = by
                try {
                    windowManager.updateViewLayout(v, lp)
                } catch (_: Exception) {
                }
            }
        }
        for (i in 0 until DrumPresets.PADS) {
            val v = padViews[i] ?: continue
            val lp = padLps[i] ?: continue
            lp.x = padPoints[i].paramX
            lp.y = padPoints[i].paramY
            try {
                windowManager.updateViewLayout(v, lp)
            } catch (_: Exception) {
            }
        }
        mainHandler.postDelayed({
            if (overlayVisible) captureAndSaveAllPads(isLandscape, saveToPrefs = false)
        }, 150L)
    }

    private fun updateSinglePadPoint(idx: Int, v: View, lp: WindowManager.LayoutParams) {
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        val cx = if (v.width > 0) loc[0] + v.width / 2f else lp.x + padSizePx() / 2f
        val cy = if (v.height > 0) loc[1] + v.height / 2f else lp.y + padSizePx() / 2f
        padPoints[idx] = PadPoint(cx, cy, lp.x, lp.y)
    }

    private fun captureAndSaveAllPads(land: Boolean, saveToPrefs: Boolean = true) {
        val updated = ArrayList<PadPoint>(DrumPresets.PADS)
        val size = padSizePx()
        for (i in 0 until DrumPresets.PADS) {
            val v = padViews[i]
            val lp = padLps[i]
            if (v != null && lp != null) {
                val loc = IntArray(2)
                v.getLocationOnScreen(loc)
                val cx = if (v.width > 0) loc[0] + v.width / 2f else lp.x + size / 2f
                val cy = if (v.height > 0) loc[1] + v.height / 2f else lp.y + size / 2f
                updated.add(PadPoint(cx, cy, lp.x, lp.y))
            } else if (i < padPoints.size) {
                updated.add(padPoints[i])
            }
        }
        if (updated.size == DrumPresets.PADS) {
            padPoints = updated
            if (saveToPrefs) {
                AppPrefs.savePads(this, land, updated)
            }
        }
    }

    private fun saveCurrentBarPos(land: Boolean) {
        barLp?.let { AppPrefs.saveBarPos(this, land, it.x, it.y) }
    }

    private fun loadOrDefaultPads(land: Boolean): List<PadPoint> {
        AppPrefs.loadPads(this, land)?.let { return it }
        val (sw, sh) = getScreenSize()
        val size = padSizePx()
        val colGap = if (land) (sw * 0.14f).roundToInt() else (sw * 0.21f).roundToInt()
        val rowGap = if (land) (sh * 0.22f).roundToInt() else (sh * 0.11f).roundToInt()
        val startX = (sw - colGap * 3 - size) / 2
        val startY = if (land) (sh * 0.36f).roundToInt() else (sh * 0.48f).roundToInt()

        return List(DrumPresets.PADS) { idx ->
            val r = idx / 4
            val c = idx % 4
            val px = (startX + c * colGap).coerceAtLeast(0)
            val py = (startY + r * rowGap).coerceAtLeast(0)
            PadPoint(px + size / 2f, py + size / 2f, px, py)
        }
    }

    private fun updatePlayButton(playing: Boolean, paused: Boolean) {
        val btn = btnPlayOverlay ?: return
        when {
            !playing -> {
                btn.text = "▶"
                btn.background = roundedBg(Color.parseColor("#16A34A"), Color.TRANSPARENT, 0, dp(16).toFloat())
            }
            paused -> {
                btn.text = "▶"
                btn.background = roundedBg(Color.parseColor("#EAB308"), Color.TRANSPARENT, 0, dp(16).toFloat())
            }
            else -> {
                btn.text = "⏸"
                btn.background = roundedBg(Color.parseColor("#0EA5E9"), Color.TRANSPARENT, 0, dp(16).toFloat())
            }
        }
    }

    private fun makeBarBtn(label: String, colorHex: String): TextView {
        return TextView(this).apply {
            text = label
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = roundedBg(Color.parseColor(colorHex), Color.TRANSPARENT, 0, dp(16).toFloat())
        }
    }

    private fun barBtnLp(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(dp(34), dp(34)).apply {
            marginStart = dp(6)
        }
    }

    private fun roundedBg(fill: Int, stroke: Int, strokePx: Int, radiusPx: Float): GradientDrawable {
        return GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radiusPx
            if (strokePx > 0) setStroke(strokePx, stroke)
        }
    }

    private fun getScreenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = windowManager.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun padSizePx(): Int = dp(46)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}