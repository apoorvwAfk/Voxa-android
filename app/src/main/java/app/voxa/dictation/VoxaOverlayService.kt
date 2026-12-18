package app.voxa.dictation

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

class VoxaOverlayService : Service(), VoxaEngine.Listener {
    companion object {
        private const val CHANNEL_ID = "voxa_overlay_channel"
        private const val NOTIF_ID = 1001
        private const val ACTION_REFRESH_MODE = "app.voxa.dictation.REFRESH_OVERLAY"
        private const val ACTION_STOP_SERVICE = "app.voxa.dictation.STOP_OVERLAY"

        // Exact proportional glow/shadow margin baked into the raytraced 3D glass PNGs
        private const val GLOW_SCALE = 1.18f
        private const val TUCKED_VISIBLE_FRACTION = 0.44f
        private const val EDGE_PULL_THRESHOLD_DP = 38f
        private const val QUICK_PULL_MAX_MS = 320L
        private const val QUICK_PULL_MIN_VEL_DP = 550f
        private const val EDGE_TAB_LONG_PRESS_MS = 350L

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, VoxaOverlayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun refreshMode(context: Context) {
            if (!isRunning) return
            val intent = Intent(context, VoxaOverlayService::class.java).apply {
                action = ACTION_REFRESH_MODE
            }
            context.startService(intent)
        }

        fun stop(context: Context) {
            VoxaStore.updateConfig(context) { it.overlay = false }
            context.stopService(Intent(context, VoxaOverlayService::class.java))
        }
    }

    private lateinit var windowManager: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootView: VoxaOverlayView? = null
    private var params: WindowManager.LayoutParams? = null
    private var pillView: VoxaOverlayView? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var morphView: VoxaOverlayView? = null
    private var morphParams: WindowManager.LayoutParams? = null
    private var activeAnimator: ValueAnimator? = null
    private var bounceAnimator: ValueAnimator? = null

    private var cfg: VoxaConfig = VoxaConfig()
    private var uiState: UiState = UiState.IDLE_BALL
    private var screenW = 1080
    private var screenH = 2400
    private var density = 2.75f

    // Saved positions (center coordinates in screen px)
    private var ballCenterX = 0f
    private var ballCenterY = 0f
    private var ballTucked = false
    private var edgeSide = "right" // "right" | "left"
    private var gestureExclusionEnabled = false
    private var wakeWordManager: VoxaWakeWordManager? = null

    // Preloaded 3D raytraced glass bitmaps
    private lateinit var bmpIdleBall: Bitmap
    private lateinit var bmpStopBall: Bitmap
    private lateinit var bmpPolishingBall: Bitmap
    private lateinit var bmpEdgeTab: Bitmap

    enum class RenderMode {
        BALL,
        EDGE_TAB,
        MORPH_FROM_BALL,
        MORPH_FROM_EDGE_TAB,
        RECORDING_PILL,
        POLISHING_PILL
    }

    private enum class UiState {
        HIDDEN,
        IDLE_BALL,
        IDLE_EDGE_TAB,
        MORPHING_TO_PILL,
        RECORDING_PILL,
        POLISHING_PILL,
        MORPHING_TO_IDLE
    }

    private val busyTicker = object : Runnable {
        override fun run() {
            if (VoxaEngine.phase == "busy" || uiState == UiState.POLISHING_PILL) {
                pillView?.tickBusy()
                mainHandler.postDelayed(this, 33L)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        VoxaEngine.init(this)
        VoxaEngine.addListener(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        bmpIdleBall = decodeBitmapSafe(R.drawable.ic_voxa_floating)
        bmpStopBall = decodeBitmapSafe(R.drawable.ic_voxa_stop_ball)
        bmpPolishingBall = decodeBitmapSafe(R.drawable.ic_voxa_polishing_ball)
        bmpEdgeTab = decodeBitmapSafe(R.drawable.ic_voxa_edge_tab)

        updateDisplayMetrics()
        reloadConfig()
        startAsForeground()
        wakeWordManager = VoxaWakeWordManager(this) {
            triggerHapticTick(strong = true)
            triggerDictationWithZeroLag(startFromEdgeTab = (cfg.overlayMode == "edge_tab"))
        }
        wakeWordManager?.configure(cfg.wakeWordEnabled, cfg.wake, cfg.wakeSmartTextFieldOnly)
        attachOverlay()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SERVICE) {
            VoxaStore.updateConfig(this) { it.overlay = false }
            wakeWordManager?.stop()
            VoxaEngine.cancelDictation()
            detachOverlay()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            stopSelf()
            return START_NOT_STICKY
        }
        updateDisplayMetrics()
        if (intent?.action == ACTION_REFRESH_MODE) {
            reloadConfig()
            if (VoxaEngine.phase == "idle") {
                cancelAnimations()
                applyIdleState()
            } else {
                applyActivePillImmediate()
            }
        } else if (rootView == null) {
            attachOverlay()
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateDisplayMetrics()
        syncMorphWindowBounds()
        rootView?.invalidate()
        if (VoxaEngine.phase == "idle") {
            applyIdleState()
        } else {
            applyActivePillImmediate()
        }
    }

    private fun syncMorphWindowBounds() {
        val mv = morphView ?: return
        val mlp = morphParams ?: return
        if (mlp.width != screenW || mlp.height != screenH) {
            mlp.width = screenW
            mlp.height = screenH
            mlp.x = 0
            mlp.y = 0
            try {
                windowManager.updateViewLayout(mv, mlp)
            } catch (_: Exception) {
            }
        }
    }

    override fun onDestroy() {
        isRunning = false
        cancelAnimations()
        mainHandler.removeCallbacks(busyTicker)
        VoxaEngine.removeListener(this)
        wakeWordManager?.stop()
        wakeWordManager = null
        detachOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun decodeBitmapSafe(resId: Int): Bitmap {
        BitmapFactory.decodeResource(resources, resId)?.let { return it }
        val d = ContextCompat.getDrawable(this, resId)
        val w = (d?.intrinsicWidth ?: 0).coerceAtLeast(128)
        val h = (d?.intrinsicHeight ?: 0).coerceAtLeast(128)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        if (d != null) {
            val c = Canvas(bmp)
            d.setBounds(0, 0, w, h)
            d.draw(c)
        }
        return bmp
    }


    private fun updateDisplayMetrics() {
        density = resources.displayMetrics.density
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            screenW = bounds.width()
            screenH = bounds.height()
        } else {
            val dm = resources.displayMetrics
            screenW = dm.widthPixels
            screenH = dm.heightPixels
        }
    }

    private fun reloadConfig() {
        cfg = VoxaStore.load(this).cfg
        edgeSide = if (cfg.edgeSide == "left") "left" else "right"
        ballTucked = cfg.ballTucked
        val ballBitmapPx = getBallWindowSizePx()
        val half = ballBitmapPx / 2f
        val visibleR = getBallVisibleDiameterPx() / 2f
        ballCenterY = (screenH * cfg.ballAnchorYFraction).coerceIn(visibleR + 48 * density, screenH - visibleR - 72 * density)
        ballCenterX = if (ballTucked) {
            tuckedCenterX(edgeSide)
        } else {
            (screenW * cfg.ballAnchorXFraction).coerceIn(half, screenW - half)
        }
        wakeWordManager?.configure(cfg.wakeWordEnabled, cfg.wake, cfg.wakeSmartTextFieldOnly)
    }

    private fun getBallVisibleDiameterPx(): Float = cfg.ballSizeDp.coerceIn(44, 72) * density
    private fun getBallWindowSizePx(): Int = (getBallVisibleDiameterPx() * GLOW_SCALE).roundToInt()

    // Sleek Samsung Edge handle proportions: noticeably taller than the ball, safely under Android's 200dp exclusion cap
    private fun getEdgeTabVisualWidthPx(): Int = (26f * density).roundToInt()
    private fun getEdgeTabVisualHeightPx(): Int =
        (cfg.ballSizeDp.coerceIn(44, 72) * 1.85f).coerceIn(114f, 138f).let { (it * density).roundToInt() }

    // Extra inward room inside the Edge Tab window so pull/long-press peek never clips
    private fun getEdgeTabExtraInwardPx(): Int = (18f * density).roundToInt()
    private fun getEdgeTabVerticalBufferPx(): Int = (12f * density).roundToInt()
    private fun getEdgeTabWindowWidthPx(): Int = getEdgeTabVisualWidthPx() + getEdgeTabExtraInwardPx()
    private fun getEdgeTabWindowHeightPx(): Int = getEdgeTabVisualHeightPx() + getEdgeTabVerticalBufferPx() * 2

    private fun getPillWidthPx(): Int = min((screenW * 0.68f).roundToInt(), (248f * density).roundToInt())
    private fun getPillHeightPx(): Int = (60f * density).roundToInt()
    private fun getPillShadowPadPx(): Int = (14f * density).roundToInt()
    private fun getPillBottomOffsetPx(): Int = (76f * density).roundToInt()

    private fun getPillCenterX(): Float = screenW / 2f
    private fun getPillCenterY(): Float = screenH - getPillBottomOffsetPx() - (getPillHeightPx() + getPillShadowPadPx() * 2) / 2f

    private fun tuckedCenterX(side: String): Float {
        val visibleD = getBallVisibleDiameterPx()
        val peek = visibleD * TUCKED_VISIBLE_FRACTION
        return if (side == "left") {
            peek - visibleD / 2f
        } else {
            screenW - peek + visibleD / 2f
        }
    }

    private fun canDrawOverlay(): Boolean =
        Settings.canDrawOverlays(this) || VoxaAccessibilityService.instance != null

    private fun chooseWindowType(): Int {
        return when {
            Settings.canDrawOverlays(this) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ->
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            VoxaAccessibilityService.instance != null ->
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ->
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else ->
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun isDarkMode(): Boolean {
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return night == Configuration.UI_MODE_NIGHT_YES
    }

    private fun triggerHapticTick(strong: Boolean = false) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val effect = if (strong) VibrationEffect.EFFECT_HEAVY_CLICK else VibrationEffect.EFFECT_CLICK
                vibrator.vibrate(VibrationEffect.createPredefined(effect))
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(if (strong) 28L else 16L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(if (strong) 28L else 16L)
            }
        } catch (_: Exception) {
        }
    }

    private fun startAsForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Voxa Floating Assistant",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Voxa is ready")
            .setContentText(
                when (cfg.overlayMode) {
                    "edge_tab" -> "Pull the edge tab to dictate anywhere"
                    "hidden" -> "Use Quick Settings or Alt + V to dictate"
                    else -> "Tap or flick the floating glass orb to dictate"
                }
            )
            .setContentIntent(openIntent)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Stop",
                PendingIntent.getService(
                    this,
                    1,
                    Intent(this, VoxaOverlayService::class.java).apply { action = ACTION_STOP_SERVICE },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun attachOverlay() {
        if (!canDrawOverlay()) return
        detachOverlay()
        updateDisplayMetrics()

        val wType = chooseWindowType()
        val view = VoxaOverlayView(this)
        val lp = WindowManager.LayoutParams(
            getBallWindowSizePx(),
            getBallWindowSizePx(),
            wType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val pad = getPillShadowPadPx()
        val pw = getPillWidthPx() + pad * 2
        val ph = getPillHeightPx() + pad * 2
        val pView = VoxaOverlayView(this).apply {
            visibility = View.GONE
        }
        val pLp = WindowManager.LayoutParams(
            pw,
            ph,
            wType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = ((screenW - pw) / 2f).roundToInt()
            y = screenH - getPillBottomOffsetPx() - ph
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val mView = VoxaOverlayView(this).apply {
            visibility = View.INVISIBLE
        }
        val mLp = WindowManager.LayoutParams(
            screenW,
            screenH,
            wType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        rootView = view
        params = lp
        pillView = pView
        pillParams = pLp
        morphView = mView
        morphParams = mLp
        view.setOnTouchListener(overlayTouchListener)
        pView.setOnTouchListener { _, ev ->
            when (uiState) {
                UiState.RECORDING_PILL -> handleRecordingPillTouchExternal(ev)
                UiState.POLISHING_PILL -> true
                else -> false
            }
        }

        try {
            windowManager.addView(view, lp)
            windowManager.addView(pView, pLp)
            windowManager.addView(mView, mLp)
        } catch (_: Exception) {
            detachOverlay()
            return
        }

        if (VoxaEngine.phase == "idle") {
            applyIdleState()
        } else {
            applyActivePillImmediate()
        }
    }

    private fun handleRecordingPillTouchExternal(ev: MotionEvent): Boolean {
        if (ev.actionMasked != MotionEvent.ACTION_UP) return true
        val pad = getPillShadowPadPx()
        val pillH = getPillHeightPx()
        val pillW = getPillWidthPx()
        val x = ev.x - pad
        if (x <= pillH * 0.92f) {
            triggerHapticTick()
            VoxaEngine.cancelDictation()
            return true
        }
        if (x >= pillW - pillH * 1.12f) {
            triggerHapticTick()
            VoxaEngine.toggleDictation(this)
            return true
        }
        return true
    }

    private fun detachOverlay() {
        rootView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        pillView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        morphView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        rootView = null
        params = null
        pillView = null
        pillParams = null
        morphView = null
        morphParams = null
    }

    private fun cancelAnimations() {
        activeAnimator?.cancel()
        activeAnimator = null
        bounceAnimator?.cancel()
        bounceAnimator = null
    }

    private fun applyGestureExclusion(enabled: Boolean) {
        gestureExclusionEnabled = enabled
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val v = rootView ?: return
        val lp = params ?: return
        val w = if (v.width > 0) v.width else lp.width
        val h = if (v.height > 0) v.height else lp.height
        if (enabled && w > 0 && h > 0) {
            v.systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
        } else {
            v.systemGestureExclusionRects = emptyList()
        }
    }

    private fun updateWindowRect(cx: Float, cy: Float, w: Int, h: Int) {
        val v = rootView ?: return
        val lp = params ?: return
        lp.gravity = Gravity.TOP or Gravity.START
        lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        lp.width = w
        lp.height = h
        lp.x = (cx - w / 2f).roundToInt()
        lp.y = (cy - h / 2f).roundToInt()
        try {
            windowManager.updateViewLayout(v, lp)
        } catch (_: Exception) {
        }
    }

    private fun updateEdgeTabWindow(tabCy: Float) {
        val v = rootView ?: return
        val lp = params ?: return
        val winW = getEdgeTabWindowWidthPx()
        val winH = getEdgeTabWindowHeightPx()
        lp.gravity = Gravity.TOP or Gravity.START
        lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        lp.width = winW
        lp.height = winH
        lp.x = if (edgeSide == "left") 0 else (screenW - winW)
        lp.y = (tabCy - winH / 2f).roundToInt()
        try {
            windowManager.updateViewLayout(v, lp)
        } catch (_: Exception) {
        }
    }

    private fun updatePillWindow(w: Int, h: Int) {
        val pv = pillView ?: return
        val pLp = pillParams ?: return
        updateDisplayMetrics()
        pLp.gravity = Gravity.TOP or Gravity.START
        pLp.flags = pLp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        pLp.width = w
        pLp.height = h
        pLp.x = ((screenW - w) / 2f).roundToInt()
        pLp.y = screenH - getPillBottomOffsetPx() - h
        try {
            windowManager.updateViewLayout(pv, pLp)
        } catch (_: Exception) {
        }
    }

    private fun clampedEdgeTabY(y: Float): Float {
        val halfH = getEdgeTabWindowHeightPx() / 2f
        return y.coerceIn(halfH + 44f * density, screenH - halfH - 68f * density)
    }

    private fun applyIdleState() {
        val v = rootView ?: return
        val pv = pillView
        val mv = morphView
        cancelAnimations()
        mainHandler.removeCallbacks(busyTicker)
        updateDisplayMetrics()

        pv?.animate()?.cancel()
        pv?.visibility = View.GONE
        pv?.alpha = 1f
        pv?.translationY = 0f

        mv?.visibility = View.INVISIBLE

        v.animate().cancel()
        v.scaleX = 1f
        v.scaleY = 1f
        v.alpha = 1f

        when (cfg.overlayMode) {
            "hidden" -> {
                uiState = UiState.HIDDEN
                v.visibility = View.GONE
                applyGestureExclusion(false)
            }
            "edge_tab" -> {
                uiState = UiState.IDLE_EDGE_TAB
                v.visibility = View.VISIBLE
                ballCenterY = clampedEdgeTabY(ballCenterY)
                v.setEdgeTabState(edgeSide, pullPx = 0f, moveMode = false)
                updateEdgeTabWindow(ballCenterY)
                applyGestureExclusion(true)
            }
            else -> {
                uiState = UiState.IDLE_BALL
                v.visibility = View.VISIBLE
                val bw = getBallWindowSizePx()
                v.setRenderMode(RenderMode.BALL, 0f, edgeSide, 0f)
                updateWindowRect(ballCenterX, ballCenterY, bw, bw)
                applyGestureExclusion(ballTucked)
            }
        }
    }

    private fun applyActivePillImmediate() {
        val v = rootView
        val pv = pillView ?: return
        val mv = morphView
        v?.animate()?.cancel()
        v?.visibility = View.GONE
        pv.animate().cancel()
        pv.alpha = 1f
        pv.translationY = 0f
        val pad = getPillShadowPadPx()
        val pw = getPillWidthPx() + pad * 2
        val ph = getPillHeightPx() + pad * 2
        val mode = if (VoxaEngine.phase == "busy") {
            RenderMode.POLISHING_PILL
        } else {
            RenderMode.RECORDING_PILL
        }
        uiState = if (VoxaEngine.phase == "busy") UiState.POLISHING_PILL else UiState.RECORDING_PILL
        updatePillWindow(pw, ph)
        pv.setRenderMode(mode, 1f, edgeSide, 0f)
        pv.visibility = View.VISIBLE
        pv.post { mv?.visibility = View.INVISIBLE }
        applyGestureExclusion(false)
        if (VoxaEngine.phase == "busy") {
            mainHandler.removeCallbacks(busyTicker)
            mainHandler.post(busyTicker)
        }
    }

    private fun computeExactPillCenter(): Pair<Float, Float> {
        val pad = getPillShadowPadPx()
        val pw = getPillWidthPx() + pad * 2
        val ph = getPillHeightPx() + pad * 2
        val px = ((screenW - pw) / 2f).roundToInt()
        val py = screenH - getPillBottomOffsetPx() - ph
        return (px + pw / 2f) to (py + ph / 2f)
    }

    /**
     * 3-Window Zero-Resize Continuous Morph:
     * - morphView is ALWAYS screenW x screenH (never resized -> zero One UI top-left flash).
     * - Edge Tab: visibly releases the 3D glass ball from inside the Edge Tab as the tab retracts,
     *   glides the freed orb smoothly down to the exact pill anchor, then unfurls the frosted pill.
     * - Floating Ball: glides smoothly from its exact (ballCenterX, ballCenterY) down to the pill
     *   anchor and unfurls into the frosted pill.
     * - Pixel-exact 0px handoff to the fixed-size pillView on animation end.
     */
    private fun triggerDictationWithZeroLag(startFromEdgeTab: Boolean) {
        triggerHapticTick()
        if (VoxaEngine.phase == "idle") {
            animateToRecordingPill(startFromEdgeTab = startFromEdgeTab)
            // Let the ball release & first frames animate at full 60/120fps before binding SpeechRecognizer
            val delayMs = if (cfg.engine == "android") 220L else 16L
            mainHandler.postDelayed({
                if (VoxaEngine.phase == "idle") {
                    VoxaEngine.toggleDictation(this)
                }
            }, delayMs)
        } else {
            VoxaEngine.toggleDictation(this)
        }
    }

    private fun animateToRecordingPill(startFromEdgeTab: Boolean) {
        val idleV = rootView
        val pv = pillView ?: return
        val mv = morphView ?: return
        cancelAnimations()
        applyGestureExclusion(false)
        updateDisplayMetrics()
        syncMorphWindowBounds()

        // Pre-position pillView silently while hidden so handoff at end has zero layout lag
        val pad = getPillShadowPadPx()
        val pw = getPillWidthPx() + pad * 2
        val ph = getPillHeightPx() + pad * 2
        pv.visibility = View.GONE
        updatePillWindow(pw, ph)

        val (targetPillCx, targetPillCy) = computeExactPillCenter()
        val startX = if (startFromEdgeTab) {
            if (edgeSide == "left") getEdgeTabVisualWidthPx() / 2f else screenW - getEdgeTabVisualWidthPx() / 2f
        } else {
            ballCenterX
        }
        val startY = if (startFromEdgeTab) clampedEdgeTabY(ballCenterY) else ballCenterY
        val morphMode = if (startFromEdgeTab) RenderMode.MORPH_FROM_EDGE_TAB else RenderMode.MORPH_FROM_BALL

        uiState = UiState.MORPHING_TO_PILL
        mv.setMorphGeometry(startX, startY, targetPillCx, targetPillCy)
        mv.setRenderMode(morphMode, 0f, edgeSide, 0f)
        mv.visibility = View.VISIBLE
        mv.post { idleV?.visibility = View.GONE }

        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (startFromEdgeTab) 520L else 430L
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener { va ->
                val t = va.animatedValue as Float
                mv.setRenderMode(morphMode, t, edgeSide, 0f)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (VoxaEngine.phase == "rec" || VoxaEngine.phase == "busy") {
                        applyActivePillImmediate()
                    } else if (uiState == UiState.MORPHING_TO_PILL) {
                        applyIdleState()
                    }
                }
            })
        }
        activeAnimator = anim
        mv.postOnAnimation {
            if (activeAnimator === anim) anim.start()
        }
    }

    private fun animateBackToIdle() {
        val pv = pillView
        val mv = morphView ?: run {
            applyIdleState()
            return
        }
        cancelAnimations()
        mainHandler.removeCallbacks(busyTicker)

        if (cfg.overlayMode == "hidden") {
            pv?.animate()?.alpha(0f)?.setDuration(180L)?.withEndAction {
                pv.alpha = 1f
                applyIdleState()
            }?.start()
            return
        }

        updateDisplayMetrics()
        syncMorphWindowBounds()
        val isEdge = cfg.overlayMode == "edge_tab"
        val restX = if (isEdge) {
            if (edgeSide == "left") getEdgeTabVisualWidthPx() / 2f else screenW - getEdgeTabVisualWidthPx() / 2f
        } else {
            ballCenterX
        }
        val restY = if (isEdge) clampedEdgeTabY(ballCenterY) else ballCenterY
        val (pillCx, pillCy) = computeExactPillCenter()
        val morphMode = if (isEdge) RenderMode.MORPH_FROM_EDGE_TAB else RenderMode.MORPH_FROM_BALL

        uiState = UiState.MORPHING_TO_IDLE
        mv.setMorphGeometry(restX, restY, pillCx, pillCy)
        mv.setRenderMode(morphMode, 1f, edgeSide, 0f)
        mv.visibility = View.VISIBLE
        mv.post { pv?.visibility = View.GONE }

        val anim = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = if (isEdge) 420L else 350L
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener { va ->
                val t = va.animatedValue as Float
                mv.setRenderMode(morphMode, t, edgeSide, 0f)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (VoxaEngine.phase == "idle") {
                        applyIdleState()
                    }
                }
            })
        }
        activeAnimator = anim
        mv.postOnAnimation {
            if (activeAnimator === anim) anim.start()
        }
    }

    private fun animateBallTuckOrSnap(targetX: Float, targetY: Float, tucked: Boolean, newSide: String, isFling: Boolean) {
        cancelAnimations()
        val startX = ballCenterX
        val startY = ballCenterY
        val bw = getBallWindowSizePx()
        edgeSide = newSide
        ballTucked = tucked

        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (isFling) 190L else 240L
            interpolator = DecelerateInterpolator(if (isFling) 2.5f else 1.8f)
            addUpdateListener { va ->
                val t = va.animatedValue as Float
                ballCenterX = startX + (targetX - startX) * t
                ballCenterY = startY + (targetY - startY) * t
                updateWindowRect(ballCenterX, ballCenterY, bw, bw)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    ballCenterX = targetX
                    ballCenterY = targetY
                    applyGestureExclusion(ballTucked)
                    saveBallPosition()
                }
            })
        }
        activeAnimator = anim
        anim.start()
    }

    private fun saveBallPosition() {
        val xFrac = (ballCenterX / max(screenW, 1)).coerceIn(0f, 1f)
        val yFrac = (ballCenterY / max(screenH, 1)).coerceIn(0.12f, 0.88f)
        cfg.edgeSide = edgeSide
        cfg.ballTucked = ballTucked
        cfg.ballAnchorYFraction = yFrac
        if (!ballTucked) {
            cfg.ballAnchorXFraction = xFrac
        }
        VoxaStore.updateConfig(this) {
            it.edgeSide = edgeSide
            it.ballTucked = ballTucked
            it.ballAnchorYFraction = yFrac
            if (!ballTucked) it.ballAnchorXFraction = xFrac
        }
    }

    private fun playEdgeTabBounceHint() {
        val v = rootView ?: return
        bounceAnimator?.cancel()
        val maxPull = 14f * density
        bounceAnimator = ValueAnimator.ofFloat(0f, 1f, 0f).apply {
            duration = 250L
            interpolator = OvershootInterpolator(1.2f)
            addUpdateListener { va ->
                val f = va.animatedValue as Float
                v.setEdgeTabState(edgeSide, pullPx = f * maxPull, moveMode = false)
            }
        }
        bounceAnimator?.start()
    }

    override fun onPhaseChanged(phase: String, statusText: String, liveText: String?) {
        wakeWordManager?.onEnginePhaseChanged(phase)
        val v = rootView ?: return
        when (phase) {
            "rec" -> {
                if (uiState == UiState.IDLE_BALL || uiState == UiState.IDLE_EDGE_TAB || uiState == UiState.HIDDEN) {
                    animateToRecordingPill(startFromEdgeTab = (uiState == UiState.IDLE_EDGE_TAB))
                } else if (uiState == UiState.POLISHING_PILL) {
                    uiState = UiState.RECORDING_PILL
                    pillView?.setRenderMode(RenderMode.RECORDING_PILL, 1f, edgeSide, 0f)
                }
            }
            "busy" -> {
                mainHandler.removeCallbacks(busyTicker)
                mainHandler.post(busyTicker)
                if (uiState == UiState.RECORDING_PILL || uiState == UiState.MORPHING_TO_PILL) {
                    cancelAnimations()
                    uiState = UiState.POLISHING_PILL
                    pillView?.alpha = 1f
                    pillView?.translationY = 0f
                    pillView?.visibility = View.VISIBLE
                    pillView?.setRenderMode(RenderMode.POLISHING_PILL, 1f, edgeSide, 0f)
                } else if (uiState == UiState.HIDDEN || uiState == UiState.IDLE_BALL || uiState == UiState.IDLE_EDGE_TAB) {
                    applyActivePillImmediate()
                }
            }
            "idle" -> {
                if (uiState != UiState.IDLE_BALL && uiState != UiState.IDLE_EDGE_TAB && uiState != UiState.HIDDEN && uiState != UiState.MORPHING_TO_IDLE) {
                    animateBackToIdle()
                }
            }
        }
    }

    override fun onAmplitude(level: Float) {
        pillView?.pushLevel(level)
        if (uiState == UiState.MORPHING_TO_PILL) {
            morphView?.pushLevel(level)
        }
    }

    // ---------------------------------------------------------
    // UNIFIED TOUCH CONTROLLER
    // - Tucked Ball: quick pull+release -> dictate; slow drag/hold -> reposition; tap -> pop out
    // - Untucked Ball: tap -> dictate from current (x,y); drag/fling -> reposition/tuck
    // - Edge Tab: long-press (350ms) -> Move mode (vertical slide + flip left/right permanently docked);
    //             quick pull+release -> dictate; tap -> bounce hint (or dictate in tap mode)
    // - Pill: left × -> Cancel; right 3D Stop ball -> Stop
    // ---------------------------------------------------------
    private val overlayTouchListener = object : View.OnTouchListener {
        private var startRawX = 0f
        private var startRawY = 0f
        private var startCenterX = 0f
        private var startCenterY = 0f
        private var downTimeMs = 0L
        private var dragging = false
        private var velocityTracker: VelocityTracker? = null

        private fun addScreenMovement(vt: VelocityTracker?, ev: MotionEvent) {
            if (vt == null) return
            val screenEv = MotionEvent.obtain(ev)
            screenEv.setLocation(ev.rawX, ev.rawY)
            vt.addMovement(screenEv)
            screenEv.recycle()
        }

        // Ball tucked gesture state: 0 = undecided, 1 = free/reposition drag, 2 = quick-pull candidate
        private var tuckedGestureMode = 0

        // Edge Tab long-press Move mode
        private var edgeMoveMode = false
        private var edgeLongPressCancelled = false
        private val edgeLongPressRunnable = Runnable {
            if (uiState == UiState.IDLE_EDGE_TAB && !edgeLongPressCancelled) {
                edgeMoveMode = true
                triggerHapticTick(strong = true)
                rootView?.setEdgeTabState(edgeSide, pullPx = 10f * density, moveMode = true)
            }
        }

        override fun onTouch(v: View, ev: MotionEvent): Boolean {
            return when (uiState) {
                UiState.IDLE_BALL -> handleBallTouch(ev)
                UiState.IDLE_EDGE_TAB -> handleEdgeTabTouch(ev)
                UiState.RECORDING_PILL -> handleRecordingPillTouch(ev)
                UiState.POLISHING_PILL -> true
                else -> false
            }
        }

        private fun handleBallTouch(ev: MotionEvent): Boolean {
            val slop = 10f * density
            val pullThresholdPx = EDGE_PULL_THRESHOLD_DP * density
            val minY = getBallVisibleDiameterPx() / 2f + 42f * density
            val maxY = screenH - getBallVisibleDiameterPx() / 2f - 64f * density
            val bw = getBallWindowSizePx()

            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    updateDisplayMetrics()
                    cancelAnimations()
                    startRawX = ev.rawX
                    startRawY = ev.rawY
                    startCenterX = ballCenterX
                    startCenterY = ballCenterY
                    downTimeMs = SystemClock.uptimeMillis()
                    dragging = false
                    tuckedGestureMode = 0
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain().also { addScreenMovement(it, ev) }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    addScreenMovement(velocityTracker, ev)
                    val dx = ev.rawX - startRawX
                    val dy = ev.rawY - startRawY
                    val elapsed = SystemClock.uptimeMillis() - downTimeMs

                    if (ballTucked) {
                        if (tuckedGestureMode == 0 && (abs(dx) > slop || abs(dy) > slop)) {
                            dragging = true
                            val inwardDelta = if (edgeSide == "right") -dx else dx
                            // Only treat as quick-pull candidate if moving mostly inward and within quick window
                            tuckedGestureMode = if (inwardDelta > abs(dy) * 1.15f && elapsed < QUICK_PULL_MAX_MS) 2 else 1
                        }
                        if (tuckedGestureMode == 2 && elapsed >= QUICK_PULL_MAX_MS) {
                            // User held / dragged slowly -> seamlessly promote to free reposition drag!
                            tuckedGestureMode = 1
                        }
                        if (tuckedGestureMode == 1) {
                            ballCenterX = startCenterX + dx
                            ballCenterY = (startCenterY + dy).coerceIn(minY, maxY)
                            updateWindowRect(ballCenterX, ballCenterY, bw, bw)
                        } else if (tuckedGestureMode == 2) {
                            // Visual tug preview while pulling quickly inward (does NOT fire until finger lifts!)
                            val inwardDelta = (if (edgeSide == "right") -dx else dx).coerceAtLeast(0f)
                            val visualPull = min(inwardDelta * 0.65f, pullThresholdPx * 0.95f)
                            ballCenterX = if (edgeSide == "right") startCenterX - visualPull else startCenterX + visualPull
                            updateWindowRect(ballCenterX, startCenterY, bw, bw)
                        }
                        return true
                    }

                    // Untucked floating ball: free drag anywhere without triggering dictation
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                    }
                    if (dragging) {
                        ballCenterX = startCenterX + dx
                        ballCenterY = (startCenterY + dy).coerceIn(minY, maxY)
                        updateWindowRect(ballCenterX, ballCenterY, bw, bw)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    addScreenMovement(velocityTracker, ev)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vx = velocityTracker?.xVelocity ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null

                    val dx = ev.rawX - startRawX
                    val elapsed = SystemClock.uptimeMillis() - downTimeMs

                    if (ballTucked) {
                        if (!dragging) {
                            // Quick tap on tucked ball -> pop out fully visible
                            triggerHapticTick()
                            val visibleD = getBallVisibleDiameterPx()
                            val untuckedX = if (edgeSide == "left") {
                                visibleD / 2f + 16f * density
                            } else {
                                screenW - visibleD / 2f - 16f * density
                            }
                            animateBallTuckOrSnap(untuckedX, ballCenterY, tucked = false, newSide = edgeSide, isFling = false)
                        } else if (tuckedGestureMode == 2) {
                            val inwardDelta = (if (edgeSide == "right") -dx else dx).coerceAtLeast(0f)
                            val inwardVel = if (edgeSide == "right") -vx else vx
                            val isQuickPull = (elapsed <= QUICK_PULL_MAX_MS) || (inwardVel >= QUICK_PULL_MIN_VEL_DP * density)
                            if (inwardDelta >= pullThresholdPx && isQuickPull && ev.actionMasked == MotionEvent.ACTION_UP) {
                                // Quick pull + finger lift -> trigger dictation! Keep resting anchor tucked at edge.
                                ballCenterX = tuckedCenterX(edgeSide)
                                triggerDictationWithZeroLag(startFromEdgeTab = false)
                            } else {
                                // Cancelled / pulled too lightly -> snap gently back to tucked edge
                                animateBallTuckOrSnap(tuckedCenterX(edgeSide), startCenterY, tucked = true, newSide = edgeSide, isFling = false)
                            }
                        } else {
                            // Finished slow/free reposition drag from tucked state -> drop or tuck to nearest edge
                            finishBallDrop(vx, dx)
                        }
                        dragging = false
                        tuckedGestureMode = 0
                        return true
                    }

                    // Untucked floating ball release
                    if (!dragging) {
                        // Crisp tap -> dictate directly from current (ballCenterX, ballCenterY)!
                        triggerDictationWithZeroLag(startFromEdgeTab = false)
                    } else {
                        finishBallDrop(vx, dx)
                    }
                    dragging = false
                    tuckedGestureMode = 0
                    return true
                }
            }
            return false
        }

        private fun finishBallDrop(vx: Float, dx: Float) {
            updateDisplayMetrics()
            val visibleD = getBallVisibleDiameterPx()
            val edgeSnapMargin = visibleD * 0.85f
            val flingThreshold = 850f * density
            val minFlingDist = 24f * density
            val flingLeft = vx < -flingThreshold && dx < -minFlingDist
            val flingRight = vx > flingThreshold && dx > minFlingDist
            val nearLeft = ballCenterX < edgeSnapMargin
            val nearRight = ballCenterX > screenW - edgeSnapMargin

            when {
                flingLeft || nearLeft -> {
                    animateBallTuckOrSnap(tuckedCenterX("left"), ballCenterY, tucked = true, newSide = "left", isFling = flingLeft)
                }
                flingRight || nearRight -> {
                    animateBallTuckOrSnap(tuckedCenterX("right"), ballCenterY, tucked = true, newSide = "right", isFling = flingRight)
                }
                else -> {
                    val clampedX = ballCenterX.coerceIn(visibleD / 2f + 12f * density, screenW - visibleD / 2f - 12f * density)
                    val newSide = if (clampedX < screenW / 2f) "left" else "right"
                    animateBallTuckOrSnap(clampedX, ballCenterY, tucked = false, newSide = newSide, isFling = false)
                }
            }
        }

        private fun handleEdgeTabTouch(ev: MotionEvent): Boolean {
            val view = rootView ?: return false
            val pullThresholdPx = EDGE_PULL_THRESHOLD_DP * density
            val slop = 10f * density

            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    updateDisplayMetrics()
                    bounceAnimator?.cancel()
                    mainHandler.removeCallbacks(edgeLongPressRunnable)
                    startRawX = ev.rawX
                    startRawY = ev.rawY
                    startCenterY = ballCenterY
                    downTimeMs = SystemClock.uptimeMillis()
                    edgeMoveMode = false
                    edgeLongPressCancelled = false
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain().also { addScreenMovement(it, ev) }
                    mainHandler.postDelayed(edgeLongPressRunnable, EDGE_TAB_LONG_PRESS_MS)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    addScreenMovement(velocityTracker, ev)
                    val dx = ev.rawX - startRawX
                    val dy = ev.rawY - startRawY

                    if (!edgeMoveMode) {
                        if (abs(dx) > slop || abs(dy) > slop) {
                            edgeLongPressCancelled = true
                            mainHandler.removeCallbacks(edgeLongPressRunnable)
                        }
                        if (cfg.edgeTabGesture == "pull") {
                            val inwardDelta = if (edgeSide == "right") {
                                (-dx).coerceAtLeast(0f)
                            } else {
                                dx.coerceAtLeast(0f)
                            }
                            val visualPull = min(inwardDelta * 0.42f, getEdgeTabExtraInwardPx().toFloat())
                            view.setEdgeTabState(edgeSide, pullPx = visualPull, moveMode = false)
                        }
                        return true
                    }

                    // Move Mode active: stay permanently docked to the side!
                    // Track vertical Y smoothly and flip left <-> right when crossing center (45%..55% hysteresis).
                    val newY = clampedEdgeTabY(startCenterY + dy)
                    ballCenterY = newY
                    val targetSide = when {
                        ev.rawX < screenW * 0.45f -> "left"
                        ev.rawX > screenW * 0.55f -> "right"
                        else -> edgeSide
                    }
                    if (targetSide != edgeSide) {
                        edgeSide = targetSide
                        triggerHapticTick()
                    }
                    view.setEdgeTabState(edgeSide, pullPx = 10f * density, moveMode = true)
                    updateEdgeTabWindow(ballCenterY)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(edgeLongPressRunnable)
                    addScreenMovement(velocityTracker, ev)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vx = velocityTracker?.xVelocity ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null

                    if (edgeMoveMode) {
                        edgeMoveMode = false
                        view.setEdgeTabState(edgeSide, pullPx = 0f, moveMode = false)
                        updateEdgeTabWindow(ballCenterY)
                        applyGestureExclusion(true)
                        saveBallPosition()
                        return true
                    }

                    val dx = ev.rawX - startRawX
                    val dy = ev.rawY - startRawY
                    val totalMove = abs(dx) + abs(dy)
                    val elapsed = SystemClock.uptimeMillis() - downTimeMs

                    if (ev.actionMasked == MotionEvent.ACTION_UP) {
                        if (cfg.edgeTabGesture == "tap" && totalMove < slop) {
                            triggerDictationWithZeroLag(startFromEdgeTab = true)
                        } else if (cfg.edgeTabGesture == "pull") {
                            val inwardDelta = if (edgeSide == "right") (-dx).coerceAtLeast(0f) else dx.coerceAtLeast(0f)
                            val inwardVel = if (edgeSide == "right") -vx else vx
                            val isQuickPull = (elapsed <= 380L) || (inwardVel >= QUICK_PULL_MIN_VEL_DP * density)

                            if (inwardDelta >= pullThresholdPx && isQuickPull) {
                                view.setEdgeTabState(edgeSide, pullPx = 0f, moveMode = false)
                                triggerDictationWithZeroLag(startFromEdgeTab = true)
                            } else if (totalMove < slop) {
                                playEdgeTabBounceHint()
                            } else {
                                view.setEdgeTabState(edgeSide, pullPx = 0f, moveMode = false)
                            }
                        }
                    } else {
                        view.setEdgeTabState(edgeSide, pullPx = 0f, moveMode = false)
                    }
                    return true
                }
            }
            return false
        }

        private fun handleRecordingPillTouch(ev: MotionEvent): Boolean {
            if (ev.actionMasked != MotionEvent.ACTION_UP) return true
            val pad = getPillShadowPadPx()
            val pillH = getPillHeightPx()
            val pillW = getPillWidthPx()
            val x = ev.x - pad

            // Left zone: subtle Cancel (×) button
            if (x <= pillH * 0.92f) {
                triggerHapticTick()
                VoxaEngine.cancelDictation()
                return true
            }
            // Right zone: 3D solid glass Stop ball (■)
            if (x >= pillW - pillH * 1.12f) {
                triggerHapticTick()
                VoxaEngine.toggleDictation(this@VoxaOverlayService)
                return true
            }
            return true
        }
    }

    // ---------------------------------------------------------
    // HARDWARE-ACCELERATED CUSTOM RENDER VIEW
    // ---------------------------------------------------------
    private inner class VoxaOverlayView(context: Context) : View(context) {
        private var mode: RenderMode = RenderMode.BALL
        private var morphT: Float = 0f
        private var side: String = "right"
        private var edgePullOffsetPx: Float = 0f
        private var edgeMoveModeActive: Boolean = false

        // Screen-space coordinates for smooth full-screen GPU morph transitions
        private var morphStartX: Float = 0f
        private var morphStartY: Float = 0f
        private var morphEndPillCx: Float = 0f
        private var morphEndPillCy: Float = 0f

        // 15 sleek, dense waveform bars with gentle center-weighted envelope
        private val levels = FloatArray(15)
        private var tick = 0

        private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val moveTintFilter: ColorFilter =
            PorterDuffColorFilter(Color.argb(72, 120, 235, 255), PorterDuff.Mode.SRC_ATOP)
        private val moveGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.2f * density
            color = Color.argb(215, 110, 235, 255)
        }
        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
        }
        private val cancelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val cancelXPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
        }

        private val rect = RectF()
        private val dstRect = RectF()

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val w = right - left
                val h = bottom - top
                if (gestureExclusionEnabled && w > 0 && h > 0) {
                    systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
                } else {
                    systemGestureExclusionRects = emptyList()
                }
            }
        }

        fun setMorphGeometry(startX: Float, startY: Float, endPillCx: Float, endPillCy: Float) {
            morphStartX = startX
            morphStartY = startY
            morphEndPillCx = endPillCx
            morphEndPillCy = endPillCy
        }

        fun setEdgeTabState(edgeSide: String, pullPx: Float, moveMode: Boolean) {
            mode = RenderMode.EDGE_TAB
            side = edgeSide
            edgePullOffsetPx = pullPx
            edgeMoveModeActive = moveMode
            invalidate()
        }

        fun setRenderMode(newMode: RenderMode, morph: Float, edgeSide: String, pullPx: Float) {
            mode = newMode
            morphT = morph.coerceIn(0f, 1f)
            side = edgeSide
            edgePullOffsetPx = pullPx
            edgeMoveModeActive = false
            invalidate()
        }

        fun pushLevel(level: Float) {
            for (i in 0 until levels.size - 1) levels[i] = levels[i + 1]
            levels[levels.lastIndex] = level.coerceIn(0f, 1f)
            tick++
            if (mode == RenderMode.RECORDING_PILL || mode == RenderMode.MORPH_FROM_BALL || mode == RenderMode.MORPH_FROM_EDGE_TAB) {
                invalidate()
            }
        }

        fun tickBusy() {
            tick++
            if (mode == RenderMode.POLISHING_PILL) {
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (width <= 0 || height <= 0) return
            try {
                when (mode) {
                    RenderMode.BALL -> drawBall(canvas, bmpIdleBall, 1f)
                    RenderMode.EDGE_TAB -> drawEdgeTabWindow(canvas)
                    RenderMode.MORPH_FROM_BALL -> drawFullscreenBallMorph(canvas, morphT)
                    RenderMode.MORPH_FROM_EDGE_TAB -> drawFullscreenEdgeTabMorph(canvas, morphT)
                    RenderMode.RECORDING_PILL -> drawCompactPill(canvas, isPolishing = false)
                    RenderMode.POLISHING_PILL -> drawCompactPill(canvas, isPolishing = true)
                }
            } catch (_: Exception) {
            }
        }

        private fun drawBall(canvas: Canvas, bmp: Bitmap, alphaFraction: Float) {
            bmpPaint.colorFilter = null
            bmpPaint.alpha = (alphaFraction.coerceIn(0f, 1f) * 255).roundToInt()
            dstRect.set(0f, 0f, width.toFloat(), height.toFloat())
            canvas.drawBitmap(bmp, null, dstRect, bmpPaint)
        }

        private fun drawEdgeTabWindow(canvas: Canvas) {
            val tabW = getEdgeTabVisualWidthPx().toFloat()
            val tabH = getEdgeTabVisualHeightPx().toFloat()
            val vBuf = getEdgeTabVerticalBufferPx().toFloat()
            val top = vBuf
            val bottom = top + tabH

            bmpPaint.alpha = 255
            bmpPaint.colorFilter = if (edgeMoveModeActive) moveTintFilter else null

            canvas.save()
            if (side == "left") {
                val left = 0f + edgePullOffsetPx
                val right = left + tabW
                canvas.scale(-1f, 1f, (left + right) / 2f, (top + bottom) / 2f)
                dstRect.set(left, top, right, bottom)
                canvas.drawBitmap(bmpEdgeTab, null, dstRect, bmpPaint)
                if (edgeMoveModeActive) {
                    rect.set(left + 1.5f * density, top + 2f * density, right - 1.5f * density, bottom - 2f * density)
                    canvas.drawRoundRect(rect, tabW * 0.5f, tabW * 0.5f, moveGlowPaint)
                }
            } else {
                val right = width.toFloat() - edgePullOffsetPx
                val left = right - tabW
                dstRect.set(left, top, right, bottom)
                canvas.drawBitmap(bmpEdgeTab, null, dstRect, bmpPaint)
                if (edgeMoveModeActive) {
                    rect.set(left + 1.5f * density, top + 2f * density, right - 1.5f * density, bottom - 2f * density)
                    canvas.drawRoundRect(rect, tabW * 0.5f, tabW * 0.5f, moveGlowPaint)
                }
            }
            bmpPaint.colorFilter = null
            canvas.restore()
        }

        private fun drawCompactPill(canvas: Canvas, isPolishing: Boolean) {
            val pad = getPillShadowPadPx().toFloat()
            val pillW = (width - pad * 2f).coerceAtLeast(getBallVisibleDiameterPx())
            val pillH = (height - pad * 2f).coerceAtLeast(getBallVisibleDiameterPx())
            val t = if (isPolishing) 1f else morphT
            drawPillAt(
                canvas = canvas,
                centerX = width / 2f,
                centerY = height / 2f,
                fullPillW = pillW,
                fullPillH = pillH,
                unfurlT = t,
                ballCrossfadeT = ((t - 0.35f) / 0.65f).coerceIn(0f, 1f),
                isPolishing = isPolishing
            )
        }

        /**
         * Ball -> Pill full-screen GPU morph:
         * Ball glides directly from its exact current (morphStartX, morphStartY) to the pill's
         * right-side Stop ball anchor while the frosted glass pill unfurls smoothly to the left.
         */
        private fun drawFullscreenBallMorph(canvas: Canvas, t: Float) {
            val fullPillW = getPillWidthPx().toFloat()
            val fullPillH = getPillHeightPx().toFloat()
            val pillR = fullPillH / 2f
            val targetBallCx = morphEndPillCx + fullPillW / 2f - pillR
            val targetBallCy = morphEndPillCy

            // Smooth glide from exact current ball position to pill's right-side anchor
            val flightT = (t / 0.72f).coerceIn(0f, 1f)
            val easedFlight = 1f - (1f - flightT) * (1f - flightT) * (1f - flightT)
            val curBallCx = morphStartX + (targetBallCx - morphStartX) * easedFlight
            val curBallCy = morphStartY + (targetBallCy - morphStartY) * easedFlight

            val unfurlT = ((t - 0.36f) / 0.64f).coerceIn(0f, 1f)
            val pillW = fullPillH + (fullPillW - fullPillH) * unfurlT
            val pillCx = curBallCx - (pillW / 2f - pillR)

            drawPillAt(
                canvas = canvas,
                centerX = pillCx,
                centerY = curBallCy,
                fullPillW = fullPillW,
                fullPillH = fullPillH,
                unfurlT = unfurlT,
                ballCrossfadeT = ((t - 0.55f) / 0.45f).coerceIn(0f, 1f),
                isPolishing = false
            )
        }

        /**
         * Edge Tab -> Freed Ball -> Pill full-screen GPU morph:
         * Phase 1 (0.00..0.34): 3D glass ball visibly pops out from inside the Edge Tab as the tab retracts.
         * Phase 2 (0.24..0.72): Freed round 3D glass ball arcs clearly across the screen to the pill position.
         * Phase 3 (0.60..1.00): Adaptive frosted glass pill unfurls out to the left & crossfades to Stop orb.
         */
        private fun drawFullscreenEdgeTabMorph(canvas: Canvas, t: Float) {
            val tabW = getEdgeTabVisualWidthPx().toFloat()
            val tabH = getEdgeTabVisualHeightPx().toFloat()
            val fullPillW = getPillWidthPx().toFloat()
            val fullPillH = getPillHeightPx().toFloat()
            val pillR = fullPillH / 2f

            // 1. Retracting Edge Tab (0.00 -> 0.36)
            val tabRetractT = (t / 0.36f).coerceIn(0f, 1f)
            if (tabRetractT < 1f) {
                val tabAlpha = ((1f - tabRetractT) * 255).roundToInt()
                val retractPx = tabW * 0.85f * tabRetractT
                val top = morphStartY - tabH / 2f
                val bottom = morphStartY + tabH / 2f
                bmpPaint.colorFilter = null
                bmpPaint.alpha = tabAlpha
                canvas.save()
                if (side == "left") {
                    val left = -retractPx
                    val right = left + tabW
                    canvas.scale(-1f, 1f, (left + right) / 2f, morphStartY)
                    dstRect.set(left, top, right, bottom)
                    canvas.drawBitmap(bmpEdgeTab, null, dstRect, bmpPaint)
                } else {
                    val right = screenW.toFloat() + retractPx
                    val left = right - tabW
                    dstRect.set(left, top, right, bottom)
                    canvas.drawBitmap(bmpEdgeTab, null, dstRect, bmpPaint)
                }
                canvas.restore()
            }

            // 2. Ball popping out from inside the Edge Tab -> gliding to pill's right-side anchor
            val emergeT = (t / 0.32f).coerceIn(0f, 1f)
            val emergeX = if (side == "left") {
                tabW * 0.4f + (58f * density) * emergeT
            } else {
                screenW - tabW * 0.4f - (58f * density) * emergeT
            }
            val targetBallCx = morphEndPillCx + fullPillW / 2f - pillR
            val targetBallCy = morphEndPillCy

            val flightT = ((t - 0.22f) / 0.52f).coerceIn(0f, 1f)
            val easedFlight = flightT * flightT * (3f - 2f * flightT) // smoothstep
            val curBallCx = emergeX + (targetBallCx - emergeX) * easedFlight
            val arcLift = -sin(easedFlight * Math.PI).toFloat() * (28f * density)
            val curBallCy = morphStartY + (targetBallCy - morphStartY) * easedFlight + arcLift

            // Phase 3: Unfurl pill only once the freed ball arrives near the pill zone
            val unfurlT = ((t - 0.60f) / 0.40f).coerceIn(0f, 1f)
            if (unfurlT <= 0.01f) {
                // Draw the clearly round, freed 3D glass ball emerging and flying!
                val scale = 0.52f + 0.48f * emergeT
                val ballVisibleD = getBallVisibleDiameterPx() * scale
                val ballBmpSize = ballVisibleD * GLOW_SCALE
                bmpPaint.colorFilter = null
                bmpPaint.alpha = (min(1f, t / 0.14f) * 255).roundToInt()
                dstRect.set(
                    curBallCx - ballBmpSize / 2f,
                    curBallCy - ballBmpSize / 2f,
                    curBallCx + ballBmpSize / 2f,
                    curBallCy + ballBmpSize / 2f
                )
                canvas.drawBitmap(bmpIdleBall, null, dstRect, bmpPaint)
            } else {
                val pillW = fullPillH + (fullPillW - fullPillH) * unfurlT
                val pillCx = curBallCx - (pillW / 2f - pillR)
                drawPillAt(
                    canvas = canvas,
                    centerX = pillCx,
                    centerY = curBallCy,
                    fullPillW = fullPillW,
                    fullPillH = fullPillH,
                    unfurlT = unfurlT,
                    ballCrossfadeT = ((t - 0.68f) / 0.32f).coerceIn(0f, 1f),
                    isPolishing = false
                )
            }
        }

        private fun drawPillAt(
            canvas: Canvas,
            centerX: Float,
            centerY: Float,
            fullPillW: Float,
            fullPillH: Float,
            unfurlT: Float,
            ballCrossfadeT: Float,
            isPolishing: Boolean
        ) {
            val dark = isDarkMode()
            val pillW = fullPillH + (fullPillW - fullPillH) * unfurlT
            val pillH = fullPillH
            val left = centerX - pillW / 2f
            val top = centerY - pillH / 2f
            val right = left + pillW
            val bottom = top + pillH
            val r = pillH / 2f

            // 1. Adaptive frosted glass pill body
            val pillAlpha = ((unfurlT - 0.05f) / 0.65f).coerceIn(0f, 1f)
            if (pillAlpha > 0.01f) {
                shadowPaint.color = Color.argb(((if (dark) 98 else 46) * pillAlpha).roundToInt(), 8, 10, 24)
                rect.set(left + 2f * density, top + 4f * density, right - 2f * density, bottom + 6f * density)
                canvas.drawRoundRect(rect, r, r, shadowPaint)

                pillBgPaint.color = if (dark) {
                    Color.argb((216 * pillAlpha).roundToInt(), 22, 24, 34)
                } else {
                    Color.argb((224 * pillAlpha).roundToInt(), 255, 255, 255)
                }
                rect.set(left, top, right, bottom)
                canvas.drawRoundRect(rect, r, r, pillBgPaint)

                pillBorderPaint.color = if (dark) {
                    Color.argb((42 * pillAlpha).roundToInt(), 255, 255, 255)
                } else {
                    Color.argb((122 * pillAlpha).roundToInt(), 164, 174, 200)
                }
                canvas.drawRoundRect(rect, r, r, pillBorderPaint)
            }

            // 2. Left Cancel (×) button + Center 15-bar sleek dense waveform
            val contentAlpha = ((unfurlT - 0.35f) / 0.55f).coerceIn(0f, 1f)
            if (contentAlpha > 0.01f) {
                val cancelCx = left + r
                val cancelR = pillH * 0.27f
                val dimMult = if (isPolishing) 0.52f else 1f
                cancelBgPaint.color = if (dark) {
                    Color.argb((26 * contentAlpha * dimMult).roundToInt(), 255, 255, 255)
                } else {
                    Color.argb((18 * contentAlpha * dimMult).roundToInt(), 24, 30, 50)
                }
                canvas.drawCircle(cancelCx, centerY, cancelR, cancelBgPaint)

                cancelXPaint.strokeWidth = 2.0f * density
                cancelXPaint.color = if (dark) {
                    Color.argb((225 * contentAlpha * dimMult).roundToInt(), 220, 226, 240)
                } else {
                    Color.argb((220 * contentAlpha * dimMult).roundToInt(), 70, 78, 102)
                }
                val xs = cancelR * 0.36f
                canvas.drawLine(cancelCx - xs, centerY - xs, cancelCx + xs, centerY + xs, cancelXPaint)
                canvas.drawLine(cancelCx - xs, centerY + xs, cancelCx + xs, centerY - xs, cancelXPaint)

                // 3. Center 15-bar sleek dense voice-reactive waveform
                val waveLeft = left + pillH * 0.94f
                val waveRight = right - pillH * 1.02f
                if (waveRight > waveLeft + 12f * density) {
                    val colors = if (isPolishing) {
                        intArrayOf(
                            Color.argb((235 * contentAlpha).roundToInt(), 99, 102, 241),
                            Color.argb((235 * contentAlpha).roundToInt(), 139, 92, 246),
                            Color.argb((235 * contentAlpha).roundToInt(), 14, 185, 230)
                        )
                    } else {
                        intArrayOf(
                            Color.argb((248 * contentAlpha).roundToInt(), 255, 46, 147),
                            Color.argb((248 * contentAlpha).roundToInt(), 139, 92, 246),
                            Color.argb((248 * contentAlpha).roundToInt(), 15, 194, 230)
                        )
                    }
                    wavePaint.shader = LinearGradient(waveLeft, centerY, waveRight, centerY, colors, null, Shader.TileMode.CLAMP)
                    wavePaint.strokeWidth = 2.5f * density

                    val step = (waveRight - waveLeft) / (levels.size - 1)
                    val maxHalfH = pillH * 0.30f
                    val mid = (levels.size - 1) / 2f
                    for (i in levels.indices) {
                        // Gentle center-weighted envelope so outer bars taper organically
                        val distNorm = abs(i - mid) / mid
                        val env = 1f - 0.38f * distNorm * distNorm
                        val v = if (isPolishing) {
                            (0.14f + 0.34f * abs(sin(tick * 0.16 + i * 0.42))).toFloat() * env
                        } else {
                            (0.10f + 0.90f * levels[i]) * env
                        }
                        val hh = max(1.8f * density, maxHalfH * v)
                        val bx = waveLeft + i * step
                        canvas.drawLine(bx, centerY - hh, bx, centerY + hh, wavePaint)
                    }
                }
            }

            // 4. Right-side 3D solid glass ball (crossfades Idle -> Stop -> Polishing)
            val ballVisibleD = pillH * 0.90f
            val ballBmpSize = ballVisibleD * GLOW_SCALE
            val ballCx = right - r
            dstRect.set(
                ballCx - ballBmpSize / 2f,
                centerY - ballBmpSize / 2f,
                ballCx + ballBmpSize / 2f,
                centerY + ballBmpSize / 2f
            )
            bmpPaint.colorFilter = null

            if (isPolishing) {
                bmpPaint.alpha = 255
                canvas.drawBitmap(bmpPolishingBall, null, dstRect, bmpPaint)
            } else {
                if (ballCrossfadeT < 1f) {
                    bmpPaint.alpha = ((1f - ballCrossfadeT) * 255).roundToInt()
                    canvas.drawBitmap(bmpIdleBall, null, dstRect, bmpPaint)
                }
                if (ballCrossfadeT > 0f) {
                    bmpPaint.alpha = (ballCrossfadeT * 255).roundToInt()
                    canvas.drawBitmap(bmpStopBall, null, dstRect, bmpPaint)
                }
            }
        }
    }
}
