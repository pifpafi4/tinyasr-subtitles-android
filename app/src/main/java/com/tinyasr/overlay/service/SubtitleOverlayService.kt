package com.tinyasr.overlay.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextPaint
import android.util.DisplayMetrics
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.tinyasr.overlay.MainActivity
import com.tinyasr.overlay.R
import com.tinyasr.overlay.asr.ModelCatalog
import com.tinyasr.overlay.asr.RecognizerThread
import com.tinyasr.overlay.audio.InternalAudioCapture
import com.tinyasr.overlay.overlay.SubtitlePanelView
import com.tinyasr.overlay.settings.SettingsStore
import com.tinyasr.overlay.settings.SubtitleSettings
import com.tinyasr.overlay.subtitle.AsrEvent
import com.tinyasr.overlay.subtitle.LayoutOptions
import com.tinyasr.overlay.subtitle.SubtitleState
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Foreground service (type mediaProjection) that:
 *  - captures internal media playback via AudioPlaybackCapture (no microphone),
 *  - feeds 16 kHz mono PCM to the native tinyasr engine on a worker thread,
 *  - draws the floating subtitle pill / compact marker above all apps,
 *  - handles dragging, auto-hide on silence and live settings changes.
 */
class SubtitleOverlayService : Service(), RecognizerThread.Listener {

    private lateinit var windowManager: WindowManager
    private lateinit var projectionManager: MediaProjectionManager
    private lateinit var notificationManager: NotificationManager

    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootView: FrameLayout? = null
    private var panel: SubtitlePanelView? = null
    private var marker: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null

    private var capture: InternalAudioCapture? = null

    @Volatile
    private var recognizer: RecognizerThread? = null

    private val state = SubtitleState()
    private var settings = SubtitleSettings()
    private var currentLang = "ru"
    private var currentModel = ModelCatalog.RU_MODEL
    private var posX = 0.5f
    private var posY = 0.8f

    private var previewEnabled = false
    private var dragActive = false
    private var destroyed = false
    private var foregroundStarted = false

    // Cached measuring paint for SubtitleState (rebuilt when style changes).
    private val measurePaint = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private var measureKey: String? = null
    private var measureInnerWidth: Float = 0f

    private val hideRunnable = Runnable { onHideDeadline() }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createNotificationChannel()
        settings = SettingsStore.load(this)
        currentModel = ModelCatalog.resolve(this, SettingsStore.loadModel(this))
        currentLang = ModelCatalog.languageFor(ModelCatalog.of(currentModel), settings.language)
        val pos = SettingsStore.loadPosition(this)
        posX = pos.first
        posY = pos.second
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_STOP -> {
                if (rootView == null && projection == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                stopSelf()
            }
            ACTION_APPLY_SETTINGS -> {
                if (rootView == null && projection == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                applySettingsFromStore()
            }
            ACTION_SET_PREVIEW -> {
                if (rootView == null && projection == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                previewEnabled = intent.getBooleanExtra(EXTRA_PREVIEW, false)
                render()
            }
            else -> {
                if (rootView == null && projection == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun handleStart(intent: Intent) {
        if (projection != null || rootView != null) return // already running

        // Must be called before getMediaProjection() (required on Android 14+ and
        // best practice everywhere): promote to a mediaProjection foreground service.
        if (!promoteToForeground(getString(R.string.notification_preparing))) {
            OverlayState.update(
                Phase.ERROR,
                message = "Не удалось запустить foreground-сервис",
                error = "Не удалось запустить foreground-сервис",
                language = settings.language,
            )
            sendStateBroadcast()
            stopSelf()
            return
        }

        // Reload settings in case the Activity changed something while the
        // consent dialog was on screen.
        settings = SettingsStore.load(this)
        currentModel = ModelCatalog.resolve(this, SettingsStore.loadModel(this))
        currentLang = ModelCatalog.languageFor(ModelCatalog.of(currentModel), settings.language)

        if (!Settings.canDrawOverlays(this)) {
            fail("Нет разрешения на показ поверх других окон")
            return
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (resultCode != Activity.RESULT_OK || resultData == null) {
            fail("Не получено разрешение на захват звука")
            return
        }

        val proj = try {
            projectionManager.getMediaProjection(resultCode, resultData)
        } catch (t: Throwable) {
            Log.w(TAG, "getMediaProjection failed", t)
            null
        }
        if (proj == null) {
            fail("Не удалось получить доступ к захвату звука")
            return
        }
        projection = proj
        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post {
                    if (!destroyed && projection === proj) {
                        fail("Захват звука остановлен системой")
                    }
                }
            }
        }
        projectionCallback = callback
        proj.registerCallback(callback, mainHandler)

        OverlayState.update(
            Phase.PREPARING,
            message = "Запуск…",
            progress = -1,
            error = null,
            language = currentLang,
        )
        sendStateBroadcast()
        updateNotification(getString(R.string.notification_preparing))

        if (!buildAndShowOverlay()) {
            fail("Не удалось показать окно субтитров")
            return
        }
        state.reset()
        render()
        measureKey = null

        OverlayState.update(
            Phase.LOADING,
            message = "Подготовка модели…",
            progress = -1,
            error = null,
            language = currentLang,
        )
        sendStateBroadcast()
        updateNotification(getString(R.string.notification_preparing))

        val worker = RecognizerThread(applicationContext, currentModel, currentLang, this)
        recognizer = worker
        worker.start()
    }

    // ---------------------------------------------------------------------
    // RecognizerThread.Listener (called on the worker thread)
    // ---------------------------------------------------------------------

    override fun onEngineLoading(message: String) {
        mainHandler.post {
            if (destroyed) return@post
            val pct = PERCENT.find(message)?.groupValues?.get(1)?.toIntOrNull() ?: -1
            val text = message.substringBefore('…').trim().ifEmpty { "Подготовка модели" }
            OverlayState.update(
                Phase.LOADING,
                message = message,
                progress = pct,
                language = currentLang,
            )
            sendStateBroadcast()
            updateNotification(if (text.isEmpty()) "Подготовка…" else "Подготовка… $text")
        }
    }

    override fun onEngineReady(generation: Long, lang: String) {
        mainHandler.post {
            if (destroyed) return@post
            val worker = recognizer ?: return@post
            if (generation != worker.currentGeneration()) return@post
            currentLang = lang
            publishListening()
            startCaptureIfNeeded()
        }
    }

    override fun onSubtitleEvents(events: List<AsrEvent>, generation: Long) {
        mainHandler.post {
            if (destroyed) return@post
            val worker = recognizer ?: return@post
            if (generation != worker.currentGeneration()) return@post
            val result = state.applyEvents(events, SystemClock.uptimeMillis(), buildLayoutOptions())
            if (result.changed) {
                render()
                scheduleHide()
            }
        }
    }

    override fun onEngineError(message: String) {
        mainHandler.post {
            if (destroyed) return@post
            fail(message)
        }
    }

    private fun publishListening() {
        OverlayState.update(
            Phase.LISTENING,
            message = "Слушаю звук устройства",
            progress = -1,
            error = null,
            language = currentLang,
        )
        sendStateBroadcast()
        updateNotification(getString(R.string.notification_listening))
    }

    // ---------------------------------------------------------------------
    // Audio capture
    // ---------------------------------------------------------------------

    private fun startCaptureIfNeeded() {
        if (destroyed || capture != null) return
        val proj = projection ?: return
        val cap = InternalAudioCapture(
            projection = proj,
            onChunk = { chunk -> recognizer?.submitAudio(chunk) },
            onError = { message ->
                mainHandler.post { if (!destroyed) fail(message) }
            },
        )
        try {
            cap.start()
            capture = cap
            Log.i(TAG, "Audio capture started at ${cap.sampleRate} Hz")
        } catch (t: Throwable) {
            Log.w(TAG, "Audio capture failed to start", t)
            fail(t.message ?: "Не удалось начать захват звука")
        }
    }

    // ---------------------------------------------------------------------
    // Settings / language
    // ---------------------------------------------------------------------

    private fun applySettingsFromStore() {
        if (destroyed) return
        val oldLang = currentLang
        val oldModel = currentModel
        settings = SettingsStore.load(this)
        currentModel = ModelCatalog.resolve(this, SettingsStore.loadModel(this))
        val lang = ModelCatalog.languageFor(ModelCatalog.of(currentModel), settings.language)
        val pos = SettingsStore.loadPosition(this)
        posX = pos.first
        posY = pos.second
        panel?.setStyle(settings)
        styleMarker()
        measureKey = null
        val modelChanged = currentModel != oldModel
        if (modelChanged || lang != oldLang) {
            currentLang = lang
            state.reset()
            mainHandler.removeCallbacks(hideRunnable)
            recognizer?.restart(currentModel, currentLang)
            val phase = OverlayState.phase
            if (modelChanged) {
                // Loading the new .tzf takes a moment; show progress in the status card.
                OverlayState.update(Phase.LOADING, "Подготовка модели…", -1, null, currentLang)
                sendStateBroadcast()
            } else if (phase == Phase.LISTENING || phase == Phase.LOADING) {
                OverlayState.update(phase, OverlayState.message, OverlayState.progress, null, currentLang)
                sendStateBroadcast()
            }
        }
        render()
        if (state.text.isNotEmpty()) scheduleHide()
        rootView?.post { applyPosition() }
    }

    // ---------------------------------------------------------------------
    // Overlay UI
    // ---------------------------------------------------------------------

    private fun dp(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics
    )

    private fun dpInt(value: Float): Int = (dp(value) + 0.5f).toInt()

    private fun screenBounds(): Rect {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.currentWindowMetrics.bounds
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            Rect(0, 0, dm.widthPixels, dm.heightPixels)
        }
    }

    private fun buildAndShowOverlay(): Boolean {
        val root = FrameLayout(this)
        val subtitlePanel = SubtitlePanelView(this).apply {
            setStyle(settings)
            setOnClickListener { openApp() }
            setOnTouchListener(DragTouchListener())
        }
        val dragHandle = markerButton("⠿", getString(R.string.marker_drag)).apply {
            setOnTouchListener(DragTouchListener())
        }
        val settingsButton = markerButton("⚙", getString(R.string.marker_settings)).apply {
            setOnClickListener { openApp() }
        }
        val closeButton = markerButton("✕", getString(R.string.marker_close)).apply {
            setOnClickListener { stopSelf() }
        }
        val markerBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpInt(4f), dpInt(2f), dpInt(4f), dpInt(2f))
            elevation = dp(8f)
            addView(dragHandle)
            addView(settingsButton)
            addView(closeButton)
        }

        root.addView(subtitlePanel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ))
        root.addView(markerBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ))

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            // CENTER gravity makes lp.x / lp.y offsets from the screen centre.
            // WindowManager recomputes the frame from gravity + offsets in the same
            // relayout that applies a new WRAP_CONTENT size, so a growing/shrinking
            // panel stays centred instead of jumping between resize and reposition.
            gravity = Gravity.CENTER
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            // Without this, WindowManager plays a "move animation" whenever the
            // frame origin changes: a WRAP_CONTENT pill that grows to the right
            // would show the new size at the old position and then slide into
            // place. With the flag, the new position is applied together with the
            // next draw (same relayout that delivers the new buffer), so the pill
            // stays put while it resizes.
            runCatching {
                val field = WindowManager.LayoutParams::class.java.getField("privateFlags")
                val flags = field.getInt(this) or PRIVATE_FLAG_NO_MOVE_ANIMATION
                field.setInt(this, flags)
            }.onFailure { Log.w(TAG, "privateFlags unavailable", it) }
        }

        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) {
                root.post { applyPosition() }
            }
        }

        return try {
            windowManager.addView(root, params)
            rootView = root
            panel = subtitlePanel
            marker = markerBar
            layoutParams = params
            styleMarker()
            true
        } catch (t: Throwable) {
            Log.w(TAG, "addView failed", t)
            false
        }
    }

    private fun markerButton(text: String, description: String): TextView {
        return TextView(this).apply {
            this.text = text
            contentDescription = description
            textSize = 18f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            includeFontPadding = false
            typeface = MARKER_TYPEFACE
            setPadding(dpInt(9f), dpInt(6f), dpInt(9f), dpInt(6f))
            minWidth = dpInt(40f)
            minHeight = dpInt(40f)
            isClickable = true
            isFocusable = false
        }
    }

    private fun styleMarker() {
        val bar = marker ?: return
        bar.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(22f)
            setColor(
                SubtitlePanelView.argb(
                    SettingsStore.parseColor(settings.bgColor),
                    max(0.65f, settings.bgOpacity),
                )
            )
        }
    }

    /** Chooses between live subtitles, the in-settings preview, or the compact marker. */
    private fun render() {
        val root = rootView ?: return
        val subtitlePanel = panel ?: return
        val markerBar = marker ?: return
        val text = when {
            state.text.isNotEmpty() -> state.text
            previewEnabled -> settings.previewText
            else -> ""
        }
        val showPanel = text.isNotEmpty()
        subtitlePanel.visibility = if (showPanel) View.VISIBLE else View.GONE
        markerBar.visibility = if (showPanel) View.GONE else View.VISIBLE
        if (showPanel) subtitlePanel.setCaption(text)
        root.alpha = settings.widgetOpacity.coerceIn(0.1f, 1f)
    }

    private fun applyPosition() {
        val root = rootView ?: return
        val lp = layoutParams ?: return
        if (dragActive) return
        val w = root.width
        val h = root.height
        if (w <= 0 || h <= 0) return
        val bounds = screenBounds()
        val bw = bounds.width()
        val bh = bounds.height()
        if (bw <= 0 || bh <= 0) return
        // With Gravity.CENTER, lp.x/lp.y are offsets from the screen centre and the
        // window is guaranteed to fit when |offset| <= (screen - window) / 2.
        val maxOffX = max(0, bw - w) / 2
        val maxOffY = max(0, bh - h) / 2
        val targetX = ((posX - 0.5f) * bw + if (posX >= 0.5f) 0.5f else -0.5f).toInt()
            .coerceIn(-maxOffX, maxOffX)
        val targetY = ((posY - 0.5f) * bh + if (posY >= 0.5f) 0.5f else -0.5f).toInt()
            .coerceIn(-maxOffY, maxOffY)
        // Skip redundant relayouts: a size change already keeps the centre fixed
        // through gravity, so touching the window here would only add jitter.
        if (lp.x == targetX && lp.y == targetY) return
        lp.x = targetX
        lp.y = targetY
        runCatching { windowManager.updateViewLayout(root, lp) }
    }

    private fun savePosition(lp: WindowManager.LayoutParams) {
        val root = rootView ?: return
        if (root.width <= 0 || root.height <= 0) return
        val bounds = screenBounds()
        if (bounds.width() <= 0 || bounds.height() <= 0) return
        posX = (0.5f + lp.x / bounds.width().toFloat()).coerceIn(0f, 1f)
        posY = (0.5f + lp.y / bounds.height().toFloat()).coerceIn(0f, 1f)
        SettingsStore.savePosition(this, posX, posY)
    }

    private inner class DragTouchListener : View.OnTouchListener {
        private var startX = 0
        private var startY = 0
        private var downRawX = 0f
        private var downRawY = 0f
        private var moved = false

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            val root = rootView ?: return false
            val lp = layoutParams ?: return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x
                    startY = lp.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    moved = false
                    dragActive = true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!moved && hypot(dx, dy) > TOUCH_SLOP_PX) moved = true
                    if (moved) {
                        val bounds = screenBounds()
                        val maxOffX = max(0, bounds.width() - root.width) / 2
                        val maxOffY = max(0, bounds.height() - root.height) / 2
                        val nx = (startX + dx.toInt()).coerceIn(-maxOffX, maxOffX)
                        val ny = (startY + dy.toInt()).coerceIn(-maxOffY, maxOffY)
                        if (lp.x != nx || lp.y != ny) {
                            lp.x = nx
                            lp.y = ny
                            runCatching { windowManager.updateViewLayout(root, lp) }
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragActive = false
                    if (moved) {
                        savePosition(lp)
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        v.performClick()
                    }
                }
            }
            return true
        }
    }

    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
        }
        runCatching { startActivity(intent) }
    }

    // ---------------------------------------------------------------------
    // Auto-hide on silence
    // ---------------------------------------------------------------------

    private fun hideDelayMs(): Long = (settings.hideDelay * 1000f).toLong().coerceAtLeast(500L)

    private fun scheduleHide() {
        mainHandler.removeCallbacks(hideRunnable)
        if (destroyed) return
        if (state.text.isEmpty()) return
        val wait = state.lastChangeAt + hideDelayMs() - SystemClock.uptimeMillis()
        if (wait <= 0) {
            onHideDeadline()
        } else {
            mainHandler.postDelayed(hideRunnable, wait + 20L)
        }
    }

    private fun onHideDeadline() {
        if (destroyed) return
        if (dragActive) {
            mainHandler.postDelayed(hideRunnable, 400L)
            return
        }
        if (state.text.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        if (now - state.lastChangeAt < hideDelayMs()) {
            scheduleHide()
            return
        }
        // Silence for too long: hide the captions and forget the shown text.
        state.forgetDisplay()
        render()
    }

    // ---------------------------------------------------------------------
    // Layout options for SubtitleState
    // ---------------------------------------------------------------------

    private fun buildLayoutOptions(): LayoutOptions {
        val dm = resources.displayMetrics
        val density = dm.density
        val screenW = screenBounds().width().toFloat()
        val key = listOf(
            settings.fontFamily, settings.fontWeight, settings.customFontPath,
            settings.fontSize, settings.maxWidth, settings.padding,
            settings.textOutline, settings.outlineWidth, settings.maxLines,
            density, dm.scaledDensity, screenW,
        ).joinToString("|")
        if (key != measureKey) {
            measureKey = key
            measurePaint.textSize = settings.fontSize * dm.scaledDensity
            measurePaint.typeface = SubtitlePanelView.resolveTypeface(settings)
            val panelMax = min(settings.maxWidth * density, screenW)
            val outline = if (settings.textOutline) settings.outlineWidth * density else 0f
            measureInnerWidth = max(1f, panelMax - settings.padding * density * 2f - outline)
        }
        return LayoutOptions(
            maxLines = settings.maxLines,
            lineWidthPx = measureInnerWidth,
            measureWidth = { s -> measurePaint.measureText(s) },
        )
    }

    // ---------------------------------------------------------------------
    // State / errors / lifecycle
    // ---------------------------------------------------------------------

    private fun fail(message: String) {
        if (destroyed) return
        mainHandler.removeCallbacks(hideRunnable)
        OverlayState.update(
            Phase.ERROR,
            message = message,
            progress = -1,
            error = message,
            language = currentLang,
        )
        sendStateBroadcast()
        updateNotification(message)
        stopSelf()
    }

    private fun sendStateBroadcast() {
        sendBroadcast(Intent(OverlayState.ACTION_STATE_CHANGED).setPackage(packageName))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        measureKey = null
        rootView?.post { applyPosition() }
    }

    override fun onDestroy() {
        destroyed = true
        mainHandler.removeCallbacksAndMessages(null)

        val cap = capture
        capture = null
        runCatching { cap?.stop() }.onFailure { Log.w(TAG, "capture stop", it) }

        val worker = recognizer
        recognizer = null
        runCatching { worker?.quit() }.onFailure { Log.w(TAG, "recognizer quit", it) }

        val root = rootView
        rootView = null
        panel = null
        marker = null
        layoutParams = null
        if (root != null) {
            runCatching { windowManager.removeViewImmediate(root) }
                .onFailure { Log.w(TAG, "removeView failed", it) }
        }

        val proj = projection
        projection = null
        val callback = projectionCallback
        projectionCallback = null
        if (proj != null) {
            if (callback != null) runCatching { proj.unregisterCallback(callback) }
            runCatching { proj.stop() }
        }

        if (foregroundStarted) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            foregroundStarted = false
        }

        // Keep an error visible in the Activity; otherwise report "stopped".
        if (OverlayState.phase != Phase.ERROR) {
            OverlayState.update(Phase.IDLE, language = settings.language)
        }
        sendStateBroadcast()
        super.onDestroy()
    }

    // ---------------------------------------------------------------------
    // Foreground notification
    // ---------------------------------------------------------------------

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_description)
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, SubtitleOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_subtitles)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .addAction(0, getString(R.string.notification_stop), stopIntent)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    /** Calls startForeground() with the mediaProjection type (required before getMediaProjection). */
    private fun promoteToForeground(text: String): Boolean {
        return try {
            val notification = buildNotification(text)
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
            foregroundStarted = true
            true
        } catch (t: Throwable) {
            Log.w(TAG, "startForeground failed", t)
            false
        }
    }

    private fun updateNotification(text: String) {
        if (!foregroundStarted) return
        runCatching {
            notificationManager.notify(NOTIFICATION_ID, buildNotification(text))
        }
    }

    companion object {
        private const val TAG = "SubtitleOverlay"

        /** @hide WindowManager.LayoutParams.PRIVATE_FLAG_NO_MOVE_ANIMATION */
        private const val PRIVATE_FLAG_NO_MOVE_ANIMATION = 0x00000040

        const val ACTION_START = "com.tinyasr.overlay.action.START"
        const val ACTION_STOP = "com.tinyasr.overlay.action.STOP"
        const val ACTION_APPLY_SETTINGS = "com.tinyasr.overlay.action.APPLY_SETTINGS"
        const val ACTION_SET_PREVIEW = "com.tinyasr.overlay.action.SET_PREVIEW"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_PREVIEW = "preview"

        private const val CHANNEL_ID = "subtitle_overlay"
        private const val NOTIFICATION_ID = 1001
        private const val TOUCH_SLOP_PX = 12f

        private val PERCENT = Regex("(\\d+)\\s*%")

        private val MARKER_TYPEFACE: Typeface = runCatching {
            Typeface.create("sans-serif-symbols", Typeface.NORMAL)
        }.getOrElse { Typeface.DEFAULT }

        /** Starts the overlay service with the MediaProjection consent result. */
        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, SubtitleOverlayService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SubtitleOverlayService::class.java))
        }

        fun requestStop(context: Context) {
            runCatching {
                context.startService(
                    Intent(context, SubtitleOverlayService::class.java).setAction(ACTION_STOP)
                )
            }
        }

        /** Live-applies settings from SharedPreferences to a running overlay. */
        fun applySettings(context: Context) {
            if (!OverlayState.isRunning) return
            runCatching {
                context.startService(
                    Intent(context, SubtitleOverlayService::class.java).setAction(ACTION_APPLY_SETTINGS)
                )
            }
        }

        /** Shows the sample caption in the overlay while the settings screen is open. */
        fun setPreview(context: Context, enabled: Boolean) {
            if (!OverlayState.isRunning) return
            runCatching {
                context.startService(
                    Intent(context, SubtitleOverlayService::class.java)
                        .setAction(ACTION_SET_PREVIEW)
                        .putExtra(EXTRA_PREVIEW, enabled)
                )
            }
        }
    }
}
