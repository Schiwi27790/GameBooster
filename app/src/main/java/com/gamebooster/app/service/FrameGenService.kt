package com.gamebooster.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Choreographer
import android.view.Display
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.gamebooster.app.MainActivity
import com.gamebooster.app.data.formatMultiplier
import com.gamebooster.app.framegen.NativeFrameGen
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * Captures the screen with MediaProjection, feeds frames to the native Vulkan
 * frame generator and presents interpolated frames on a secure overlay surface.
 *
 * Presentation is paced by Choreographer so rendered frames land on display
 * vsyncs (up to the panel refresh rate) instead of being drawn in one burst.
 */
class FrameGenService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var notificationManager: NotificationManager

    private var overlayRoot: FrameLayout? = null
    private var surfaceView: SurfaceView? = null
    private var hudView: TextView? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var displayManager: DisplayManager? = null
    private var displayListenerRegistered = false
    private var lastRotation = -1

    private var frameThread: HandlerThread? = null
    private var frameHandler: Handler? = null
    private var renderThread: HandlerThread? = null
    private var renderHandler: Handler? = null
    private var choreographer: Choreographer? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val nativeLock = Any()
    @Volatile private var nativeReady = false
    @Volatile private var nativeInitedForSize: Long = 0L
    @Volatile private var nativeInitedCaptureKey: Long = 0L

    // Current overlay surface, so the engine can be re-created if the swapchain
    // goes out of date (system resized the window outside our rotation path).
    @Volatile private var overlayHolder: SurfaceHolder? = null
    @Volatile private var overlayW = 0
    @Volatile private var overlayH = 0

    @Volatile private var captureW = 720
    @Volatile private var captureH = 1280
    private var captureMaxLongSide = 1280
    @Volatile private var multiplier = 2f
    @Volatile private var strength = 1.0f
    @Volatile private var targetFps = 120
    @Volatile private var hudEnabled = true
    @Volatile private var running = false

    /**
     * Immutable capture-buffer snapshot (buffer + dimensions), replaced
     * atomically under [bufferLock] so the frame thread never mixes a new
     * buffer with old dimensions (or vice versa) mid-frame.
     */
    private class CaptureBuffer(
        val buffer: ByteBuffer,
        val width: Int,
        val height: Int
    ) {
        // Scratch for strided row copies; only the single frame thread writes it.
        var rowScratch: ByteArray? = null
    }

    private val bufferLock = Any()
    @Volatile private var capture: CaptureBuffer? = null

    // Frame pacing state: source frames arrive on the frame thread, render
    // ticks run on the Choreographer thread.
    private val paceLock = Any()
    private var lastSourceNs = 0L
    private var sourceIntervalNs = 16_666_667L
    private var frameSeq = 0L
    private var lastRenderedSeq = -1L
    private var lastRenderedRaw = false
    private var lastPresentNs = 0L

    // stats (touched on frame thread / render thread / main handler under statsLock)
    private val statsLock = Any()
    private var sourceFrames = 0
    private var presentedFrames = 0
    private var lastSourceFrames = 0
    private var lastPresentedFrames = 0
    private var lastStatsTime = 0L
    private var lastError: String? = null
    private var droppedBeforeInit = 0

    // Capture health diagnostics: brightness of the last sampled capture frame
    // (≈0 means the capture itself is black — secure content blacked out or a
    // capture-protected game) plus frame-arrival timing so a stalled pipeline
    // (e.g. after rotation) is visible in the status line and reports.
    @Volatile private var captureLuma = -1
    @Volatile private var lastFrameArrivalNs = 0L
    @Volatile private var nativeReadyAtNs = 0L
    private var lumaSampleCounter = 0L

    private val hudRunnable = object : Runnable {
        override fun run() {
            updateHud()
            if (running) mainHandler.postDelayed(this, HUD_INTERVAL_MS)
        }
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            presentFrame()
            if (running) {
                try {
                    choreographer?.postFrameCallback(this)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            mainHandler.post { stopSelf() }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            handleDisplayChange()
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                cleanup()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                multiplier = intent.getFloatExtra(EXTRA_MULTIPLIER, 2f).coerceIn(1f, 4f)
                strength = intent.getFloatExtra(EXTRA_STRENGTH, 1.0f).coerceIn(0f, 2f)
                targetFps = intent.getIntExtra(EXTRA_TARGET_FPS, 120).coerceIn(30, 240)
                hudEnabled = intent.getBooleanExtra(EXTRA_HUD, true)
                captureMaxLongSide = intent.getIntExtra(EXTRA_MAX_LONG_SIDE, 1280).coerceIn(320, 4096)
                val maxLongSide = captureMaxLongSide

                if (resultData == null) {
                    fail("Missing screen capture permission result")
                    return START_NOT_STICKY
                }
                if (!SettingsCompat.canDrawOverlays(this)) {
                    fail("Overlay permission is required for frame generation")
                    return START_NOT_STICKY
                }
                if (running) {
                    // Already running: tear down the old session before starting a new one.
                    cleanup()
                }
                startAsForeground()
                startSession(resultCode, resultData, maxLongSide)
            }
            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun startAsForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun startSession(resultCode: Int, resultData: Intent, maxLongSide: Int) {
        try {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = manager.getMediaProjection(resultCode, resultData)
            if (projection == null) {
                fail("MediaProjection was not granted")
                return
            }
            mediaProjection = projection

            // Capture size follows the current display rotation so landscape
            // games (e.g. CoD Mobile) are captured landscape, not sideways.
            val (cw, ch) = computeCaptureSize(maxLongSide)
            captureW = cw
            captureH = ch
            allocateBuffers()
            lastRotation = SystemMonitorCompat.display(this)?.rotation ?: 0

            synchronized(paceLock) {
                lastSourceNs = 0L
                sourceIntervalNs = 16_666_667L
                frameSeq = 0L
                lastRenderedSeq = -1L
                lastRenderedRaw = false
                lastPresentNs = 0L
            }

            frameThread = HandlerThread("FrameGen").also { it.start() }
            frameHandler = Handler(frameThread!!.looper)

            renderThread = HandlerThread("FramePresent").also { it.start() }
            renderHandler = Handler(renderThread!!.looper)

            // Overlay surface + HUD first, so the overlay is ready when frames arrive.
            addOverlay()

            projection.registerCallback(projectionCallback, mainHandler)
            setupCapturePipeline(projection)

            synchronized(statsLock) {
                sourceFrames = 0
                presentedFrames = 0
                lastSourceFrames = 0
                lastPresentedFrames = 0
                lastStatsTime = System.currentTimeMillis()
                lastError = null
                droppedBeforeInit = 0
            }
            captureLuma = -1
            lastFrameArrivalNs = 0L
            nativeReadyAtNs = 0L
            lumaSampleCounter = 0L
            running = true
            registerDisplayListener()
            FrameGenState.running.value = true
            FrameGenState.multiplier.value = multiplier
            FrameGenState.status.value = "Starting capture…"
            FrameGenState.error.value = null
            mainHandler.postDelayed(hudRunnable, HUD_INTERVAL_MS)

            // Start the vsync-paced presenter on its own looper.
            val rh = renderHandler
            if (rh != null) {
                rh.post {
                    if (!running) return@post
                    try {
                        val ch = Choreographer.getInstance()
                        choreographer = ch
                        ch.postFrameCallback(frameCallback)
                    } catch (t: Throwable) {
                        recordError("Choreographer error: ${t.message ?: t.javaClass.simpleName}")
                    }
                }
            }
        } catch (t: Throwable) {
            fail("Frame gen failed to start: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    /**
     * Computes the capture resolution from the current display orientation:
     * long side clamped to [maxLongSide], even dimensions. Falls back to
     * 1080x1920 when the display is unavailable.
     *
     * Display.getRealMetrics() already returns dimensions adjusted for the
     * current rotation (landscape → wide bounds), so no manual swap here:
     * double-swapping captured portrait frames for landscape games and made
     * the overlay render vertically.
     */
    private fun computeCaptureSize(maxLongSide: Int): Pair<Int, Int> {
        val display = SystemMonitorCompat.display(this)
        val metrics = DisplayMetrics()
        if (display != null) {
            @Suppress("DEPRECATION")
            display.getRealMetrics(metrics)
        } else {
            metrics.widthPixels = 1080
            metrics.heightPixels = 1920
        }
        val sw = max(2, metrics.widthPixels)
        val sh = max(2, metrics.heightPixels)
        val longSide = max(sw, sh)
        val scale = min(1f, maxLongSide.toFloat() / longSide.toFloat())
        return evenAtLeast2((sw * scale).toInt()) to evenAtLeast2((sh * scale).toInt())
    }

    private fun allocateBuffers() {
        synchronized(bufferLock) {
            capture = CaptureBuffer(
                ByteBuffer.allocateDirect(captureW * captureH * 4),
                captureW,
                captureH
            )
        }
    }

    private fun setupCapturePipeline(projection: MediaProjection) {
        try { virtualDisplay?.release() } catch (_: Throwable) {}
        virtualDisplay = null
        try { imageReader?.close() } catch (_: Throwable) {}
        imageReader = null

        val handler = frameHandler ?: throw IllegalStateException("Frame handler not ready")
        val reader = ImageReader.newInstance(captureW, captureH, PixelFormat.RGBA_8888, 3)
        imageReader = reader
        reader.setOnImageAvailableListener({ r -> onFrameAvailable(r) }, handler)

        val dpi = resources.displayMetrics.densityDpi
        virtualDisplay = projection.createVirtualDisplay(
            "GameBoosterFrameGen",
            captureW,
            captureH,
            dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )
    }

    /**
     * Rebuilds only the capture surface after a rotation. Android 14+ (this
     * HyperOS build included) forbids creating a second VirtualDisplay from
     * the same MediaProjection instance, so resize the existing display and
     * swap in a fresh ImageReader surface instead.
     */
    private fun rebuildCapturePipeline() {
        val handler = frameHandler ?: throw IllegalStateException("Frame handler not ready")
        val display = virtualDisplay ?: throw IllegalStateException("Virtual display lost")
        try { display.setSurface(null) } catch (_: Throwable) {}
        try { imageReader?.close() } catch (_: Throwable) {}
        imageReader = null

        val reader = ImageReader.newInstance(captureW, captureH, PixelFormat.RGBA_8888, 3)
        reader.setOnImageAvailableListener({ r -> onFrameAvailable(r) }, handler)
        imageReader = reader

        val dpi = resources.displayMetrics.densityDpi
        try {
            display.resize(captureW, captureH, dpi)
            display.setSurface(reader.surface)
        } catch (t: Throwable) {
            try { reader.close() } catch (_: Throwable) {}
            imageReader = null
            throw t
        }
    }

    private fun registerDisplayListener() {
        val dm = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        displayManager = dm
        if (dm == null) return
        try {
            dm.registerDisplayListener(displayListener, mainHandler)
            displayListenerRegistered = true
        } catch (_: Throwable) {
            displayListenerRegistered = false
        }
    }

    private fun handleDisplayChange() {
        if (!running) return
        val rotation = SystemMonitorCompat.display(this)?.rotation ?: 0
        if (rotation == lastRotation) return
        lastRotation = rotation
        val (newW, newH) = computeCaptureSize(captureMaxLongSide)
        if (newW == captureW && newH == captureH) return
        if (mediaProjection == null) return
        // Destroy the old native engine before changing capture size so stale
        // frames are never pushed with mismatched dimensions.
        synchronized(nativeLock) {
            if (nativeReady) {
                try { NativeFrameGen.nativeDestroy() } catch (_: Throwable) {}
            }
            nativeReady = false
            nativeInitedForSize = 0L
            nativeInitedCaptureKey = 0L
        }
        captureW = newW
        captureH = newH
        allocateBuffers()
        // Old frames and pacing no longer match the new capture size.
        synchronized(paceLock) {
            lastSourceNs = 0L
            frameSeq = 0L
            lastRenderedSeq = -1L
            lastRenderedRaw = false
            lastPresentNs = 0L
        }
        captureLuma = -1
        lastFrameArrivalNs = 0L
        nativeReadyAtNs = 0L
        lumaSampleCounter = 0L
        try {
            rebuildCapturePipeline()
            addOverlay()
        } catch (t: Throwable) {
            // The capture pipeline is unusable after a failed rebuild — stop
            // cleanly instead of presenting a frozen engine.
            fail("Rotation rebuild failed: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun addOverlay() {
        removeOverlay()
        val root = FrameLayout(this)
        val sv = SurfaceView(this)
        sv.setSecure(true)
        root.addView(
            sv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val hud = TextView(this)
        hud.text = "FG …"
        hud.setTextColor(0xFF00E5A0.toInt())
        hud.textSize = 12f
        hud.setShadowLayer(4f, 0f, 0f, 0xFF000000.toInt())
        hud.setBackgroundColor(0x66000000)
        hud.setPadding(18, 8, 18, 8)
        val hudParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            topMargin = 96
            leftMargin = 24
        }
        root.addView(hud, hudParams)
        hud.visibility = if (hudEnabled) TextView.VISIBLE else TextView.GONE

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "GameBoosterFrameGen"
        }

        sv.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                // Initialization happens in surfaceChanged once size is known.
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                // Ignore callbacks from a stale overlay that is being replaced.
                if (surfaceView !== sv) return
                if (width <= 0 || height <= 0) return
                overlayHolder = holder
                overlayW = width
                overlayH = height
                initNativeForSurface(holder, width, height)
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                if (surfaceView !== sv) return
                overlayHolder = null
                nativeReadyAtNs = 0L
                synchronized(nativeLock) {
                    if (nativeReady) {
                        try { NativeFrameGen.nativeDestroy() } catch (_: Throwable) {}
                    }
                    nativeReady = false
                    nativeInitedForSize = 0L
                    nativeInitedCaptureKey = 0L
                }
            }
        })

        overlayRoot = root
        surfaceView = sv
        hudView = hud
        try {
            windowManager.addView(root, params)
        } catch (t: Throwable) {
            removeOverlay()
            fail("Could not add overlay: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun initNativeForSurface(holder: SurfaceHolder, width: Int, height: Int) {
        val viewKey = (width.toLong() shl 32) or (height.toLong() and 0xFFFFFFFFL)
        val capW = captureW
        val capH = captureH
        val capKey = (capW.toLong() shl 32) or (capH.toLong() and 0xFFFFFFFFL)
        synchronized(nativeLock) {
            if (nativeReady && nativeInitedForSize == viewKey && nativeInitedCaptureKey == capKey) return
            if (nativeReady) {
                try { NativeFrameGen.nativeDestroy() } catch (_: Throwable) {}
                nativeReady = false
            }
            val result = try {
                NativeFrameGen.nativeInit(holder.surface, width, height, capW, capH)
            } catch (t: Throwable) {
                FrameGenState.error.value = "Native init error: ${t.message}"
                -99
            }
            if (result == 0) {
                nativeReady = true
                nativeReadyAtNs = System.nanoTime()
                nativeInitedForSize = viewKey
                nativeInitedCaptureKey = capKey
                FrameGenState.engineVersion.value = try {
                    NativeFrameGen.nativeVersion() ?: "framegen-vulkan"
                } catch (_: Throwable) {
                    "framegen-vulkan"
                }
            } else {
                val msg = try { NativeFrameGen.nativeLastError() } catch (_: Throwable) { null }
                val text = "Vulkan init failed ($result): ${msg ?: "unknown error"}"
                FrameGenState.error.value = text
                synchronized(statsLock) { lastError = text }
            }
        }
    }

    /**
     * Re-creates the native engine on the current overlay surface. Used when
     * the swapchain reports ERROR_OUT_OF_DATE (system resized the window
     * outside our rotation path) — the proven re-init path, not a half-done
     * in-place swapchain swap.
     */
    private fun rebuildNativeEngine() {
        val holder = overlayHolder ?: return
        val w = overlayW
        val h = overlayH
        if (w <= 0 || h <= 0) return
        synchronized(nativeLock) {
            if (nativeReady) {
                try { NativeFrameGen.nativeDestroy() } catch (_: Throwable) {}
            }
            nativeReady = false
            nativeInitedForSize = 0L
            nativeInitedCaptureKey = 0L
        }
        initNativeForSurface(holder, w, h)
    }

    private fun onFrameAvailable(reader: ImageReader) {
        if (!running) {
            try { reader.acquireLatestImage()?.close() } catch (_: Throwable) {}
            return
        }
        val image: Image = try {
            reader.acquireLatestImage() ?: return
        } catch (_: Throwable) {
            return
        }
        try {
            if (!nativeReady) {
                synchronized(statsLock) { droppedBeforeInit++ }
                return
            }
            val cap = capture ?: return
            val dst = cap.buffer
            // A stale ImageReader can still deliver old-size frames right after
            // a rotation rebuild; skip them so they are never pushed with the
            // new snapshot's dimensions.
            if (image.width != cap.width || image.height != cap.height) return
            val plane = image.planes[0]
            val buffer = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val rowBytes = cap.width * 4
            val limit = buffer.limit()
            dst.clear()

            if (pixelStride == 4 && rowStride >= rowBytes) {
                val row = cap.rowScratch ?: ByteArray(rowBytes).also { cap.rowScratch = it }
                for (y in 0 until cap.height) {
                    val start = y * rowStride
                    if (start + rowBytes <= limit) {
                        buffer.position(start)
                        buffer.get(row, 0, rowBytes)
                    } else {
                        // Truncated plane: keep the rows we have and pad the rest black.
                        row.fill(0)
                    }
                    dst.put(row, 0, rowBytes)
                }
            } else {
                // Unusual RGBA packing (interleaved padding): per-pixel fallback.
                for (y in 0 until cap.height) {
                    for (x in 0 until cap.width) {
                        val p = y * rowStride + x * pixelStride
                        if (p + 2 < limit) {
                            dst.put(buffer.get(p))
                            dst.put(buffer.get(p + 1))
                            dst.put(buffer.get(p + 2))
                            dst.put(if (p + 3 < limit) buffer.get(p + 3) else 255.toByte())
                        } else {
                            dst.putInt(0)
                        }
                    }
                }
            }
            dst.rewind()

            // Sample brightness every ~15th frame (absolute gets, position
            // untouched). lum≈0 means the capture is producing black frames.
            if (lumaSampleCounter++ % 15L == 0L) {
                var sum = 0L
                var n = 0
                var i = 0
                val capLen = dst.capacity()
                while (i < capLen) {
                    sum += (dst.get(i).toInt() and 0xFF)
                    n++
                    i += 512
                }
                if (n > 0) captureLuma = (sum / n).toInt()
            }
            lastFrameArrivalNs = System.nanoTime()

            val pushed = synchronized(nativeLock) {
                if (!nativeReady) return
                NativeFrameGen.nativePushFrame(dst)
            }
            if (pushed != 0) {
                recordError("pushFrame failed ($pushed): ${safeLastError()}")
                return
            }
            val now = System.nanoTime()
            synchronized(statsLock) { sourceFrames++ }
            synchronized(paceLock) {
                if (lastSourceNs != 0L) {
                    val delta = (now - lastSourceNs).coerceIn(4_000_000L, 66_000_000L)
                    sourceIntervalNs = ((sourceIntervalNs * 0.8) + (delta * 0.2))
                        .toLong()
                        .coerceIn(4_000_000L, 66_000_000L)
                }
                lastSourceNs = now
                frameSeq++
            }
        } catch (t: Throwable) {
            recordError("frame loop error: ${t.message ?: t.javaClass.simpleName}")
        } finally {
            try { image.close() } catch (_: Throwable) {}
        }
    }

    /**
     * Called once per display vsync on the presenter thread. Interpolates
     * between the two most recent source frames according to how far we are
     * through the estimated source frame interval, reaching the raw current
     * frame at phase 1.0.
     */
    private fun presentFrame() {
        if (!running || !nativeReady) return
        val seq: Long
        val last: Long
        val interval: Long
        synchronized(paceLock) {
            seq = frameSeq
            last = lastSourceNs
            interval = sourceIntervalNs
        }
        if (seq == 0L || last == 0L) return
        val nowNs = System.nanoTime()
        // Pace presentation to the requested output rate (never above panel
        // vsync). Pace state is read and written under paceLock so the frame
        // thread and presenter never race on it.
        val targetIntervalNs = 1_000_000_000L / targetFps.coerceIn(30, 240)
        val elapsed = (nowNs - last).coerceAtLeast(0L)
        val phase = (elapsed.toDouble() / interval.coerceAtLeast(4_000_000L).toDouble())
            .coerceIn(0.0, 1.0)
            .toFloat()
        val raw = phase >= 0.995f
        val skip: Boolean
        synchronized(paceLock) {
            skip = (lastPresentNs != 0L && nowNs - lastPresentNs < (targetIntervalNs * 0.9).toLong()) ||
                (seq == lastRenderedSeq && raw && lastRenderedRaw)
        }
        if (skip) return

        val pushed = synchronized(nativeLock) {
            if (!nativeReady) return
            NativeFrameGen.nativeRender(phase, strength)
        }
        if (pushed == -5) {
            // Swapchain out of date (the surface was resized outside our
            // rotation path): re-init the engine on the current overlay
            // surface instead of retrying a dead swapchain forever.
            rebuildNativeEngine()
            return
        }
        if (pushed != 0) {
            recordError("render failed ($pushed): ${safeLastError()}")
            return
        }
        synchronized(paceLock) {
            lastRenderedSeq = seq
            lastRenderedRaw = raw
            lastPresentNs = nowNs
        }
        synchronized(statsLock) { presentedFrames++ }
    }

    private fun safeLastError(): String {
        return try {
            NativeFrameGen.nativeLastError() ?: "unknown"
        } catch (_: Throwable) {
            "unknown"
        }
    }

    private fun recordError(msg: String) {
        synchronized(statsLock) {
            if (lastError != msg) {
                lastError = msg
                FrameGenState.error.value = msg
            }
        }
    }

    private fun updateHud() {
        val now = System.currentTimeMillis()
        var srcFps = 0
        var outFps = 0
        var totalGen = 0L
        var err: String?
        synchronized(statsLock) {
            val dt = (now - lastStatsTime).coerceAtLeast(1L)
            srcFps = (((sourceFrames - lastSourceFrames) * 1000f) / dt).toInt()
            outFps = (((presentedFrames - lastPresentedFrames) * 1000f) / dt).toInt()
            lastSourceFrames = sourceFrames
            lastPresentedFrames = presentedFrames
            lastStatsTime = now
            totalGen = presentedFrames.toLong()
            err = lastError
        }
        // Cross-check with the native engine's own counters.
        val nativeStats = if (nativeReady) {
            synchronized(nativeLock) {
                try { NativeFrameGen.nativeStats() } catch (_: Throwable) { null }
            }
        } else null
        val nativeGen = nativeStats?.getOrNull(0) ?: 0L
        if (nativeGen > totalGen) totalGen = nativeGen

        FrameGenState.sourceFps.value = srcFps
        FrameGenState.outputFps.value = outFps
        FrameGenState.presentedFrames.value = totalGen
        FrameGenState.error.value = err

        val stallMs = when {
            lastFrameArrivalNs != 0L -> (System.nanoTime() - lastFrameArrivalNs) / 1_000_000
            nativeReadyAtNs != 0L -> (System.nanoTime() - nativeReadyAtNs) / 1_000_000
            else -> -1L
        }
        FrameGenState.status.value = when {
            err != null -> "Error: $err"
            !nativeReady -> "Waiting for overlay surface…"
            stallMs > 1500 -> "Capture stalled ${stallMs}ms — no frames arriving"
            else -> "Running · ${captureW}×${captureH} · lum ${if (captureLuma >= 0) captureLuma.toString() else "…"}"
        }
        val hud = hudView ?: return
        if (!hudEnabled) {
            hud.visibility = TextView.GONE
            return
        }
        hud.visibility = TextView.VISIBLE
        val expected = (srcFps * multiplier).toInt()
        val target = if (expected > 0) min(expected, targetFps) else targetFps
        hud.text = "FG ${srcFps}→${outFps} fps · ${formatMultiplier(multiplier)}× · target ${target} Hz"
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, FrameGenService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this,
            2,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("GameBooster frame generation")
            .setContentText("${formatMultiplier(multiplier)}× interpolation · target ${targetFps} Hz")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_media_pause,
                    "Stop",
                    stopPending
                ).build()
            )
        return builder.build()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Frame Generation",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shown while Vulkan frame interpolation is active"
            setShowBadge(false)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun fail(message: String) {
        FrameGenState.error.value = message
        FrameGenState.status.value = "Error: $message"
        cleanup()
        stopSelf()
    }

    private fun removeOverlay() {
        val root = overlayRoot
        overlayRoot = null
        surfaceView = null
        hudView = null
        overlayHolder = null
        overlayW = 0
        overlayH = 0
        if (root != null) {
            try { windowManager.removeView(root) } catch (_: Throwable) {}
        }
    }

    private fun cleanup() {
        running = false
        mainHandler.removeCallbacks(hudRunnable)

        if (displayListenerRegistered) {
            try { displayManager?.unregisterDisplayListener(displayListener) } catch (_: Throwable) {}
        }
        displayListenerRegistered = false
        displayManager = null
        lastRotation = -1

        renderThread?.let { thread ->
            try { thread.quitSafely() } catch (_: Throwable) {}
        }
        renderThread = null
        renderHandler = null
        choreographer = null

        synchronized(nativeLock) {
            if (nativeReady) {
                try { NativeFrameGen.nativeDestroy() } catch (_: Throwable) {}
            }
            nativeReady = false
            nativeInitedForSize = 0L
            nativeInitedCaptureKey = 0L
        }
        removeOverlay()

        try { virtualDisplay?.release() } catch (_: Throwable) {}
        virtualDisplay = null
        try { imageReader?.close() } catch (_: Throwable) {}
        imageReader = null
        try { mediaProjection?.unregisterCallback(projectionCallback) } catch (_: Throwable) {}
        try { mediaProjection?.stop() } catch (_: Throwable) {}
        mediaProjection = null

        frameThread?.let { thread ->
            try { thread.quitSafely() } catch (_: Throwable) {}
        }
        frameThread = null
        frameHandler = null
        capture = null
        captureLuma = -1
        lastFrameArrivalNs = 0L
        nativeReadyAtNs = 0L
        synchronized(paceLock) {
            lastSourceNs = 0L
            frameSeq = 0L
            lastRenderedSeq = -1L
            lastRenderedRaw = false
            lastPresentNs = 0L
        }

        FrameGenState.running.value = false
        FrameGenState.sourceFps.value = 0
        FrameGenState.outputFps.value = 0
        if (FrameGenState.error.value == null) {
            FrameGenState.status.value = "Stopped"
        }
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun evenAtLeast2(v: Int): Int {
        val x = max(2, v)
        return if (x % 2 == 0) x else x - 1
    }

    companion object {
        const val ACTION_START = "com.gamebooster.app.action.FRAMEGEN_START"
        const val ACTION_STOP = "com.gamebooster.app.action.FRAMEGEN_STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_MULTIPLIER = "multiplier"
        const val EXTRA_STRENGTH = "strength"
        const val EXTRA_TARGET_FPS = "target_fps"
        const val EXTRA_HUD = "hud"
        const val EXTRA_MAX_LONG_SIDE = "max_long_side"
        const val CHANNEL_ID = "framegen"
        const val NOTIF_ID = 4201
        private const val HUD_INTERVAL_MS = 500L

        fun startIntent(
            context: Context,
            resultCode: Int,
            resultData: Intent,
            multiplier: Float,
            strength: Float,
            targetFps: Int,
            hud: Boolean,
            maxLongSide: Int
        ): Intent {
            return Intent(context, FrameGenService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, resultData)
                putExtra(EXTRA_MULTIPLIER, multiplier)
                putExtra(EXTRA_STRENGTH, strength)
                putExtra(EXTRA_TARGET_FPS, targetFps)
                putExtra(EXTRA_HUD, hud)
                putExtra(EXTRA_MAX_LONG_SIDE, maxLongSide)
            }
        }

        fun stopIntent(context: Context): Intent {
            return Intent(context, FrameGenService::class.java).setAction(ACTION_STOP)
        }
    }
}

/** Process-wide observable state for the frame generation service. */
object FrameGenState {
    val running = MutableStateFlow(false)
    val status = MutableStateFlow("Stopped")
    val sourceFps = MutableStateFlow(0)
    val outputFps = MutableStateFlow(0)
    val presentedFrames = MutableStateFlow(0L)
    val multiplier = MutableStateFlow(2f)
    val engineVersion = MutableStateFlow("not loaded")
    val error = MutableStateFlow<String?>(null)
}

/** Small compat helpers kept private to the service file. */
internal object SettingsCompat {
    fun canDrawOverlays(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            android.provider.Settings.canDrawOverlays(context)
        } else {
            true
        }
    }
}

internal object SystemMonitorCompat {
    fun display(context: Context): Display? {
        return try {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            dm?.getDisplay(Display.DEFAULT_DISPLAY)
        } catch (_: Throwable) {
            null
        }
    }
}
