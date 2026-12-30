package com.skimgh.kazenahelper

import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageFormat
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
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
import android.provider.Settings
import android.text.TextUtils
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.hypot
import kotlin.math.min

/**
 * 플로팅 버블 오버레이 + 화면 캡처(MediaProjection) + 온디바이스 OCR(ML Kit 한국어).
 *
 * - 100% 읽기 전용: 화면을 캡처해 글자를 읽고 추천을 보여줄 뿐,
 *   게임 조작·터치 주입·접근성 서비스·메모리 읽기는 하지 않는다.
 * - 버블을 누를 때만 프레임을 읽는다. 누르면 결과 배지·공략 카드·버블을 먼저 숨기고
 *   (자기 자신을 OCR하지 않게), 숨긴 뒤에 새로 도착한 프레임만 쓴다(오래된 큐 프레임 폐기).
 *   오버레이 창에는 FLAG_SECURE도 걸어, 혹시 남은 프레임에도 글자가 찍히지 않게 한다.
 * - 3칸 분할(왼쪽/가운데/오른쪽) 인식 → 못 찾으면 전체 화면 재시도.
 */
class OverlayService : Service() {

    companion object {
        const val ACTION_START = "com.skimgh.kazenahelper.action.START_OVERLAY"
        const val ACTION_STOP = "com.skimgh.kazenahelper.action.STOP_OVERLAY"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val CHANNEL_ID = "kazena_overlay"
        const val NOTIFICATION_ID = 1001
        const val BADGE_AUTO_DISMISS_MS = 15000L
        const val GUIDE_AUTO_DISMISS_MS = 30000L
        const val CAPTURE_TIMEOUT_MS = 2500L
        const val DEFAULT_NOTE = "BEST는 파티와 AP에 따라 달라져. 절대값이 아니야."

        @Volatile
        var isRunning: Boolean = false
            private set

        /**
         * 숨긴 시각([hideTimeNs], System.nanoTime 기준) 이후에 만들어진 프레임인가.
         * 타임스탬프가 없거나(0 이하) 기준이 완전히 달라 보이는 값(5초 넘게 과거)은
         * 기기 차이로 보고 받아들이고, 숨기기 직전 프레임만 오래된 것으로 버린다.
         */
        fun isFrameFresh(imageTimestampNs: Long, hideTimeNs: Long): Boolean {
            if (imageTimestampNs <= 0L || hideTimeNs <= 0L) return true
            val delta = imageTimestampNs - hideTimeNs
            return delta >= 0L || delta < -5_000_000_000L
        }

        /** 디스플레이 크기를 현재 방향(가로/세로)에 맞게 맞춘다. maximumWindowMetrics가 방향을 안 바꿔줄 때의 보정. */
        fun orientSize(width: Int, height: Int, landscape: Boolean?): Pair<Int, Int> {
            return when {
                landscape == true && width < height -> Pair(height, width)
                landscape == false && width > height -> Pair(height, width)
                else -> Pair(width, height)
            }
        }

        /** 버블 위치를 화면 안으로 가둔다. */
        fun clampBubblePosition(x: Int, y: Int, screenW: Int, screenH: Int, sizePx: Int): Pair<Int, Int> {
            return Pair(
                x.coerceIn(0, maxOf(0, screenW - sizePx)),
                y.coerceIn(0, maxOf(0, screenH - sizePx))
            )
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val analyzerExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "kazena-ocr") }

    private var windowManager: WindowManager? = null
    private var bubbleView: BubbleView? = null
    private var resultView: View? = null
    private var guideView: View? = null
    private var mediaProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var screenWidth = 0
    private var screenHeight = 0
    private var running = false
    private var shuttingDown = false

    @Volatile
    private var pendingCapture = false

    @Volatile
    private var analyzing = false

    @Volatile
    private var guideLoading = false
    private var captureTimeout: Runnable? = null
    private var dismissBadge: Runnable? = null
    private var dismissGuide: Runnable? = null
    private var foregroundStarted = false

    @Volatile
    private var captureGeneration = 0

    @Volatile
    private var captureHideTimeNs = 0L

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelfSafely()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                val data = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
                if (resultCode != Activity.RESULT_OK || data == null) {
                    toastMain("화면 캡처 권한이 없어 오버레이를 시작하지 않았어.")
                    stopSelfSafely()
                    return START_NOT_STICKY
                }
                if (!Settings.canDrawOverlays(this)) {
                    toastMain("'다른 앱 위에 표시' 권한을 먼저 허용해줘.")
                    stopSelfSafely()
                    return START_NOT_STICKY
                }
                // Android 14+: mediaProjection 타입 전경 서비스로 먼저 올린 뒤 getMediaProjection 해야 한다.
                try {
                    startAsForeground()
                } catch (e: Exception) {
                    toastMain("화면 캡처 서비스를 시작하지 못했어 (${e.javaClass.simpleName}).")
                    stopSelfSafely()
                    return START_NOT_STICKY
                }
                startCapture(resultCode, data)
            }
            else -> {
                if (!running) stopSelfSafely()
            }
        }
        return START_NOT_STICKY
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.overlay_channel_name),
            NotificationManager.IMPORTANCE_LOW
        )
        channel.description = "화면 인식 대기 중임을 알려주는 알림"
        channel.setShowBadge(false)
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): android.app.Notification {
        val openIntent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openPending = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPending = PendingIntent.getService(
            this, 1,
            Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_helper)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(getString(R.string.overlay_notification_text))
            .setOngoing(true)
            .setContentIntent(openPending)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.overlay_notification_stop), stopPending)
            .build()
    }

    private fun startAsForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        foregroundStarted = true
    }

    /**
     * startForegroundService로 시작됐는데 startForeground 없이 stopSelf하면
     * ForegroundServiceDidNotStartInTimeException이 날 수 있다. 아직 전경이 아니면
     * 먼저 전경으로 올린 뒤 멈춘다. 백그라운드에서 그냥 시작된 경우의
     * startForeground 거절은 잡아서 무시한다(그 경우엔 전경 의무 자체가 없다).
     */
    private fun stopSelfSafely() {
        if (!foregroundStarted) {
            try {
                startAsForeground()
            } catch (e: Exception) {
                // 전경으로 못 올리면 그대로 멈춘다.
            }
        }
        stopSelf()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 회전·해상도 변경: 캡처 크기와 버블 범위를 현재 디스플레이 기준으로 다시 맞춘다.
        if (running) {
            mainHandler.post { resizeCaptureIfNeeded() }
        }
    }

    private fun screenSize(): Pair<Int, Int> {
        val wm = windowManager ?: return Pair(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            Pair(bounds.width(), bounds.height())
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            Pair(dm.widthPixels, dm.heightPixels)
        }
        val landscape = when (resources.configuration.orientation) {
            Configuration.ORIENTATION_LANDSCAPE -> true
            Configuration.ORIENTATION_PORTRAIT -> false
            else -> null
        }
        return orientSize(raw.first, raw.second, landscape)
    }

    /**
     * 현재 디스플레이 크기가 캡처 크기와 다르면 ImageReader·VirtualDisplay를 새 크기로
     * 다시 맞추고 버블을 화면 안으로 가둔다. 메인 스레드에서 부를 것.
     * 캡처 직전에도 불러서 onConfigurationChanged를 놓친 경우(폴더블 등)를 받는다.
     */
    private fun resizeCaptureIfNeeded(): Boolean {
        val display = virtualDisplay ?: return false
        val oldReader = imageReader ?: return false
        val handler = captureHandler ?: return false
        val size = screenSize()
        if (size.first <= 0 || size.second <= 0) return false
        if (size.first == screenWidth && size.second == screenHeight) {
            bubbleView?.updateScreenBounds(screenWidth, screenHeight)
            return true
        }
        var newReader: ImageReader? = null
        return try {
            val reader = ImageReader.newInstance(size.first, size.second, PixelFormat.RGBA_8888, 2)
            newReader = reader
            reader.setOnImageAvailableListener({ r -> onImageAvailable(r) }, handler)
            display.setSurface(reader.surface)
            display.resize(size.first, size.second, resources.displayMetrics.densityDpi)
            imageReader = reader
            screenWidth = size.first
            screenHeight = size.second
            try {
                oldReader.close()
            } catch (e: Exception) {
            }
            bubbleView?.updateScreenBounds(screenWidth, screenHeight)
            true
        } catch (e: Exception) {
            closeReaderIfUnused(newReader)
            false
        } catch (e: OutOfMemoryError) {
            closeReaderIfUnused(newReader)
            false
        }
    }

    private fun closeReaderIfUnused(reader: ImageReader?) {
        if (reader != null && reader !== imageReader) {
            try {
                reader.close()
            } catch (e: Exception) {
            }
        }
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        releaseCapture()
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        try {
            val projection = mpm.getMediaProjection(resultCode, data)
            if (projection == null) {
                toastMain("화면 캡처를 시작하지 못했어.")
                stopSelfSafely()
                return
            }
            mediaProjection = projection
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    if (!shuttingDown) {
                        toastMain("화면 캡처가 중지됐어. 오버레이를 다시 시작해줘.")
                        stopSelfSafely()
                    }
                }
            }
            projectionCallback = callback
            projection.registerCallback(callback, mainHandler)

            val size = screenSize()
            screenWidth = size.first
            screenHeight = size.second
            val thread = HandlerThread("kazena-capture")
            thread.start()
            captureThread = thread
            val handler = Handler(thread.looper)
            captureHandler = handler

            val reader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)
            reader.setOnImageAvailableListener({ r -> onImageAvailable(r) }, handler)
            imageReader = reader
            val display = projection.createVirtualDisplay(
                "KazenaHelperCapture",
                screenWidth, screenHeight,
                resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface, null, handler
            )
            if (display == null) {
                toastMain("화면 캡처 화면을 만들지 못했어. 오버레이를 다시 시작해줘.")
                stopSelfSafely()
                return
            }
            virtualDisplay = display
            running = true
            isRunning = true
            showBubble()
        } catch (e: SecurityException) {
            toastMain("화면 캡처 권한이 취소됐어. 오버레이를 다시 시작해줘.")
            stopSelfSafely()
        } catch (e: Exception) {
            toastMain("화면 캡처를 시작하지 못했어 (${e.javaClass.simpleName}).")
            stopSelfSafely()
        }
    }

    // ---------------- 버블 ----------------

    private fun showBubble() {
        val wm = windowManager ?: return
        removeBubble()
        val size = dp(58)
        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // FLAG_SECURE: 캡처 프레임에 버블이 찍히지 않게 한다.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = (screenWidth - size - dp(8)).coerceAtLeast(0)
        lp.y = (screenHeight / 3).coerceAtLeast(dp(24))
        val bubble = BubbleView(this, wm, lp, screenWidth, screenHeight, onTap = { requestCapture() }, onLongPress = { requestGuide() })
        try {
            wm.addView(bubble, lp)
            bubbleView = bubble
        } catch (e: Exception) {
            toastMain("버블을 띄우지 못했어 (${e.javaClass.simpleName}).")
            stopSelfSafely()
        }
    }

    private fun removeBubble() {
        val b = bubbleView ?: return
        try {
            windowManager?.removeView(b)
        } catch (e: Exception) {
            // 이미 제거됨
        }
        bubbleView = null
    }

    // ---------------- 화면 캡처 ----------------

    private fun onImageAvailable(reader: ImageReader) {
        // 캡처 요청이 무장(pendingCapture)된 뒤에 도착한 프레임만 가져간다.
        if (!pendingCapture) return
        val image = try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            null
        } ?: return
        if (!isFrameFresh(image.timestamp, captureHideTimeNs)) {
            // 오버레이를 숨기기 전에 만들어진 프레임 — 버리고 다음 프레임을 기다린다.
            try {
                image.close()
            } catch (e: Exception) {
            }
            return
        }
        pendingCapture = false
        captureTimeout?.let { mainHandler.removeCallbacks(it) }
        captureTimeout = null
        mainHandler.post { restoreBubble() }
        handleImage(image)
    }

    private fun restoreBubble() {
        bubbleView?.visibility = View.VISIBLE
    }

    /** 캡처 실패 정리(메인 스레드). 세대가 다르면 이미 끝난 캡처라 건드리지 않는다. */
    private fun failCapture(generation: Int, message: String) {
        if (generation != captureGeneration) return
        captureGeneration++
        pendingCapture = false
        captureTimeout?.let { mainHandler.removeCallbacks(it) }
        captureTimeout = null
        analyzing = false
        restoreBubble()
        toastMain(message)
    }

    private fun requestCapture() {
        if (!running || imageReader == null) return
        if (analyzing) {
            toastMain("아직 분석 중이야. 잠깐만.")
            return
        }
        val handler = captureHandler
        if (handler == null) return
        if (!resizeCaptureIfNeeded()) {
            toastMain("화면 크기를 맞추지 못했어. 오버레이를 다시 시작해줘.")
            return
        }
        analyzing = true
        val generation = ++captureGeneration
        captureHideTimeNs = 0L
        pendingCapture = false
        val timeout = Runnable {
            failCapture(
                generation,
                "화면 프레임을 받지 못했어. 게임 화면을 살짝 움직인 뒤 버블을 다시 눌러줘."
            )
        }
        captureTimeout = timeout
        mainHandler.postDelayed(timeout, CAPTURE_TIMEOUT_MS)
        handler.post {
            // 1) 큐에 쌓인 오래된 프레임을 먼저 버린다.
            val reader = imageReader
            if (reader != null) {
                try {
                    reader.acquireLatestImage()?.close()
                } catch (e: Exception) {
                }
            }
            // 2) 메인에서 배지·공략·버블을 숨긴 뒤 무장한다. 숨김 자체가 새 합성을
            //    일으키므로, 그 뒤 도착하는 프레임은 오버레이 없는 최신 화면이다.
            mainHandler.post armCapture@ {
                if (generation != captureGeneration || shuttingDown || !running) {
                    failCapture(generation, "화면 캡처가 중지됐어. 오버레이를 다시 시작해줘.")
                    return@armCapture
                }
                removeResult()
                removeGuide()
                bubbleView?.visibility = View.INVISIBLE
                captureHideTimeNs = System.nanoTime()
                pendingCapture = true
            }
        }
    }

    /** 종료 경합(shutdownNow 뒤 execute)에서도 크래시하지 않게 감싼다. */
    private fun executeAnalyzer(task: () -> Unit, onRejected: () -> Unit) {
        try {
            analyzerExecutor.execute { task() }
        } catch (e: RejectedExecutionException) {
            onRejected()
        }
    }

    private fun handleImage(image: Image) {
        val fullBitmap: Bitmap? = try {
            imageToBitmap(image, image.width, image.height)
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        } finally {
            try {
                image.close()
            } catch (e: Exception) {
                // 무시
            }
        }
        if (fullBitmap == null) {
            analyzing = false
            toastMain("화면을 읽지 못했어. 다시 눌러줘.")
            return
        }
        // 전체 해상도를 OCR 내내 들고 있지 않게 긴 변 상한으로 줄인다.
        val bitmap: Bitmap = try {
            val scaled = MlKitOcr.downscaleToMaxDimension(fullBitmap)
            if (scaled !== fullBitmap) fullBitmap.recycle()
            scaled
        } catch (e: OutOfMemoryError) {
            analyzing = false
            try {
                fullBitmap.recycle()
            } catch (_: Exception) {
            }
            toastMain("화면이 너무 커서 읽지 못했어. 다시 눌러줘.")
            return
        }
        executeAnalyzer(
            task = {
                try {
                    val repository = DataRepository(applicationContext)
                    val loaded = repository.load()
                    val data = loaded.data
                    val checklist = ChecklistStore(applicationContext)
                        .load(data.allCombatants.toSet(), data.cardInfo.keys.toSet())
                    val targets = (checklist.favorites + checklist.targets).toSet()
                    val party = Advisor.partyOf(checklist.favorites, data)
                    val outcome = Analyzer.analyze(
                        bitmap.width, bitmap.height,
                        { region -> MlKitOcr.cropAndRecognize(bitmap, region) },
                        data = data,
                        owned = emptySet(),
                        targets = targets,
                        party = party
                    )
                    bitmap.recycle()
                    mainHandler.post {
                        analyzing = false
                        if (running && !shuttingDown) showResult(outcome)
                    }
                } catch (e: Exception) {
                    recycleQuietly(bitmap)
                    mainHandler.post {
                        analyzing = false
                        toastMain("인식 중 문제가 생겼어 (${e.javaClass.simpleName}). 다시 눌러줘.")
                    }
                } catch (e: OutOfMemoryError) {
                    recycleQuietly(bitmap)
                    mainHandler.post {
                        analyzing = false
                        toastMain("메모리가 부족해 인식하지 못했어. 다시 눌러줘.")
                    }
                }
            },
            onRejected = {
                recycleQuietly(bitmap)
                analyzing = false
                toastMain("오버레이가 종료 중이라 인식하지 않았어.")
            }
        )
    }

    private fun recycleQuietly(bitmap: Bitmap) {
        try {
            bitmap.recycle()
        } catch (_: Exception) {
        }
    }

    private fun imageToBitmap(image: Image, width: Int, height: Int): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * width
        val paddedWidth = width + rowPadding / pixelStride
        val bmp = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(buffer)
        if (paddedWidth == width) return bmp
        val cropped = Bitmap.createBitmap(bmp, 0, 0, width, height)
        bmp.recycle()
        return cropped
    }

    // ---------------- 결과 배지 ----------------

    private fun showResult(outcome: Analyzer.Outcome) {
        val wm = windowManager ?: return
        removeResult()
        removeGuide()
        val result = outcome.result
        val advice = outcome.advice
        val primary = advice?.primary ?: "rank"
        val hasPick = if (advice != null) {
            when (primary) {
                "none" -> false
                "rank" -> result.pick != null
                "removal" -> advice.removal?.pick != null
                "copy" -> advice.copy?.pick != null
                "event_unknown" -> advice.eventUnknown?.pick != null
                else -> true
            }
        } else result.pick != null
        val kindBadge = when (primary) {
            "epiphany" -> "번뜩임"
            "event", "event_unknown" -> "이벤트"
            "gear" -> "장비"
            "removal" -> "제거"
            "copy" -> "복제"
            else -> result.pick?.kind
        }
        val headline = when {
            advice != null -> advice.headline
            result.pick != null -> "1순위: ${result.pick!!.name}"
            else -> "1순위를 정할 수 없어"
        }
        val summary = when {
            advice != null -> advice.summary
            result.pick != null -> Matching.oneLineReason(result.pick!!)
            else -> result.note
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackground(
                roundedBg(
                    Palette.OVERLAY_CARD, 18f, 1.2f,
                    if (hasPick) Palette.TEAL else Palette.GOLD
                )
            )
            setPadding(dp(16), dp(12), dp(16), dp(14))
        }

        // 헤더: [1순위 추천] [번뜩임]            [공략][닫기]
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            badgeView(
                if (hasPick) "1순위 추천" else "판정 보류",
                if (hasPick) Palette.BG else Palette.GOLD,
                if (hasPick) Palette.TEAL else Palette.GOLD_DIM
            )
        )
        if (kindBadge != null) {
            header.addView(hspace(6))
            header.addView(badgeView(kindBadge, Palette.TEXT, Palette.SURFACE2))
        }
        header.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        val guideBtn = textView("공략", 12f, Palette.TEAL, true).apply {
            setPadding(dp(10), dp(5), dp(10), dp(5))
            setBackground(roundedBg(Palette.TEAL_DIM, 8f, 1f, Palette.TEAL))
            tag = "overlay_btn_guide"
            setOnClickListener {
                removeResult()
                requestGuide()
            }
        }
        header.addView(guideBtn)
        header.addView(hspace(6))
        val closeBtn = textView("닫기", 12f, Palette.MUTED, true).apply {
            setPadding(dp(10), dp(5), dp(10), dp(5))
            setBackground(roundedBg(Palette.SURFACE2, 8f))
            setOnClickListener { removeResult() }
        }
        header.addView(closeBtn)
        container.addView(header)

        container.addView(space(8))
        container.addView(textView(headline, 19f, if (hasPick) Palette.TEXT else Palette.GOLD, true))
        if (summary.isNotEmpty()) {
            container.addView(space(4))
            container.addView(textView(summary, 13f, if (hasPick) Palette.TEAL else Palette.TEXT))
        }

        when (primary) {
            "epiphany" -> advice?.epiphany?.let { addEpiphanyDetails(container, it) }
            "event" -> advice?.event?.let { addEventDetails(container, it) }
            "gear" -> advice?.gear?.let { addGearDetails(container, it) }
            "removal" -> advice?.removal?.let { addRemovalDetails(container, it) }
            "copy" -> advice?.copy?.let { addCopyDetails(container, it) }
            "event_unknown" -> advice?.eventUnknown?.let { addEventUnknownDetails(container, it) }
            "rank" -> addRankDetails(container, result)
            else -> {
                if (result.choices.isNotEmpty()) {
                    container.addView(space(6))
                    container.addView(
                        textView(
                            result.choices.take(3).joinToString(" · ") { "${it.name}(${it.kind})" },
                            12f, Palette.MUTED
                        )
                    )
                } else {
                    val preview = outcome.text.replace("\n", " ").trim().take(80)
                    container.addView(space(6))
                    container.addView(
                        textView(
                            "인식 원문: " + if (preview.isEmpty()) "(아무 글자도 못 읽었어)" else preview,
                            11f, Palette.MUTED
                        )
                    )
                }
            }
        }
        container.setOnClickListener { removeResult() }

        val root = FrameLayout(this).apply {
            setPadding(dp(10), dp(4), dp(10), 0)
            addView(container, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // FLAG_SECURE: 다음 캡처에 배지·공략 글자가 찍혀 자기 자신을 OCR하지 않게 한다.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.y = dp(42) + statusBarHeight()
        try {
            wm.addView(root, lp)
            resultView = root
        } catch (e: Exception) {
            toastMain("결과 배지를 띄우지 못했어 (${e.javaClass.simpleName}).")
            return
        }
        val dismiss = Runnable { removeResult() }
        dismissBadge = dismiss
        mainHandler.postDelayed(dismiss, BADGE_AUTO_DISMISS_MS)
    }

    /** 번뜩임 3선택: 각 칸의 보정 결과·이유·점수 (상위 3개). */
    private fun addEpiphanyDetails(container: LinearLayout, advice: Advisor.EpiphanyAdvice) {
        container.addView(space(8))
        for ((i, c) in advice.ranked.take(3).withIndex()) {
            val mark = if (advice.pick === c) "★ " else "${i + 1}. "
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = marginParams(top = 5)
            }
            val nameColor = if (advice.pick === c) Palette.TEAL else Palette.TEXT
            row.addView(textView("$mark${c.name}", 14f, nameColor, advice.pick === c))
            row.addView(hspace(6))
            row.addView(badgeView("${Math.round(c.score)}점", Palette.MUTED, Palette.SURFACE2, 10f))
            container.addView(row)
            val reason = c.reasons.firstOrNull { !it.startsWith("OCR 문구를") } ?: c.reasons.firstOrNull()
            if (reason != null) {
                container.addView(textView("   $reason", 11f, Palette.MUTED).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
            if (c.corrected && c.correctedEffect.isNotEmpty()) {
                container.addView(textView("   보정: " + c.correctedEffect.replace("\n", " / "), 11f, Palette.TEXT).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = marginParams(top = 2)
                })
            }
        }
    }

    /** 이벤트: 단계별 선택지 → 보상 장비 → 내 파티 추천 연결. */
    private fun addEventDetails(container: LinearLayout, advice: Advisor.EventAdvice) {
        container.addView(space(8))
        for (st in advice.stages.take(2)) {
            container.addView(textView("· ${st.label}", 12f, Palette.GOLD, true).apply {
                layoutParams = marginParams(top = 4)
            })
            for (opt in st.options.take(3)) {
                val mark = if (st.pick === opt) "★ " else "· "
                val color = if (st.pick === opt) Palette.TEAL else Palette.TEXT
                container.addView(
                    textView(
                        "$mark${opt.shortChoice} → ${opt.item} (${opt.rarity}) → ${opt.partyNote}",
                        13f, color, st.pick === opt
                    ).apply { layoutParams = marginParams(top = 3) }
                )
            }
        }
        if (advice.stages.size > 2) {
            container.addView(textView("…나머지 단계는 앱 검색 탭에서 '${advice.name}' 검색", 11f, Palette.MUTED).apply {
                layoutParams = marginParams(top = 4)
            })
        }
    }

    /** 장비: 내 파티 3명 각각의 추천 여부와 이유. */
    private fun addGearDetails(container: LinearLayout, advice: Advisor.GearAdvice) {
        if (advice.ranking.isEmpty()) {
            container.addView(space(6))
            container.addView(textView(advice.summary, 12f, Palette.MUTED))
            return
        }
        container.addView(space(8))
        for (r in advice.ranking) {
            val isPick = advice.pick?.name == r.name
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = marginParams(top = 5)
            }
            row.addView(textView((if (isPick) "★ " else "· ") + r.name, 14f, if (isPick) Palette.TEAL else Palette.TEXT, isPick))
            row.addView(hspace(6))
            row.addView(badgeView(r.roleLabel, Palette.MUTED, Palette.SURFACE2, 10f))
            if (r.guideRecommended) {
                row.addView(hspace(4))
                row.addView(badgeView("추천 장비", Palette.BG, Palette.TEAL, 10f))
            }
            container.addView(row)
            val reason = r.reasons.firstOrNull() ?: ""
            if (reason.isNotEmpty()) {
                container.addView(textView("   $reason", 11f, Palette.MUTED).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
        }
        val gear = advice.gear
        if (gear != null) {
            container.addView(textView("효과: " + gear.effect.replace("\n", " / "), 11f, Palette.MUTED).apply {
                layoutParams = marginParams(top = 4)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
        }
    }

    /** 카드 제거: 읽은 카드 순위 + 유지(제거 금지) 경고, 폴백이면 파티 제거 우선순위. */
    private fun addRemovalDetails(container: LinearLayout, advice: RemovalCopy.RemovalAdvice) {
        container.addView(space(8))
        if (advice.candidates.isNotEmpty()) {
            val pick = advice.pick
            var shown = 0
            for ((i, c) in advice.candidates.withIndex()) {
                if (c.isProtected) continue
                if (shown >= 3) break
                val mark = if (pick === c) "★ " else "${i + 1}. "
                val color = if (pick === c) Palette.TEAL else Palette.TEXT
                container.addView(
                    textView("$mark${c.name} (${c.tier})", 13f, color, pick === c).apply {
                        layoutParams = marginParams(top = 4)
                    }
                )
                container.addView(textView("   ${c.reasons.firstOrNull() ?: ""}", 11f, Palette.MUTED).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                shown++
            }
            if (advice.protectedCards.isNotEmpty()) {
                container.addView(
                    textView(
                        "유지! 제거 금지: " + advice.protectedCards.joinToString(" · ") { it.name },
                        12f, Palette.GOLD, true
                    ).apply { layoutParams = marginParams(top = 6) }
                )
            }
        }
        if (advice.fallback) {
            // 화면에서 카드 이름을 못 읽었을 때: 파티 기준 제거 우선순위를 바로 보여준다.
            for ((i, line) in advice.lines.withIndex()) {
                if (line.startsWith("· ") || line.startsWith("   유지!") ||
                    line.startsWith(ChaosGuide.EMPTY_PARTY_HINT.take(12))
                ) {
                    container.addView(
                        textView(line, 11.5f, if (line.startsWith("   유지!")) Palette.GOLD else Palette.TEXT).apply {
                            layoutParams = marginParams(top = 2)
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                        }
                    )
                }
                if (i > 12) break
            }
            if (advice.party.isEmpty()) {
                container.addView(
                    textView(ChaosGuide.EMPTY_PARTY_HINT, 11f, Palette.MUTED).apply {
                        layoutParams = marginParams(top = 4)
                    }
                )
            }
        }
        container.addView(
            textView(RemovalCopy.REMOVE_COMMON_ORDER.first(), 11f, Palette.MUTED).apply {
                layoutParams = marginParams(top = 6)
            }
        )
    }

    /** 카드 복제: 효과 문구로 변형을 구분한 추천과 파티 복제 우선순위. */
    private fun addCopyDetails(container: LinearLayout, advice: RemovalCopy.CopyAdvice) {
        container.addView(space(8))
        val pick = advice.pick
        if (advice.candidates.isNotEmpty()) {
            for ((i, c) in advice.candidates.take(3).withIndex()) {
                val mark = if (pick === c) "★ " else "${i + 1}. "
                val color = if (pick === c) Palette.TEAL else Palette.TEXT
                container.addView(
                    textView("$mark${c.label}", 13f, color, pick === c).apply {
                        layoutParams = marginParams(top = 4)
                    }
                )
                val reason = c.reasons.firstOrNull { it.contains("핸드로 이동") || it.contains("복제 우선") || it.contains("복제 추천") }
                    ?: c.reasons.firstOrNull() ?: ""
                if (reason.isNotEmpty()) {
                    container.addView(textView("   $reason", 11f, Palette.MUTED).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }
                if (c.effect.isNotEmpty()) {
                    container.addView(textView("   효과: ${c.effect}", 11f, Palette.MUTED).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }
            }
        }
        if (advice.fallback) {
            for (line in advice.lines) {
                if (line.startsWith("· ") || line.startsWith("▲")) {
                    container.addView(textView(line, 11.5f, Palette.TEXT).apply {
                        layoutParams = marginParams(top = 2)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }
            }
        }
    }

    /** 이벤트 DB에 없는 이벤트: 화면 선택지 문구만으로 비교한 1순위. */
    private fun addEventUnknownDetails(container: LinearLayout, advice: Advisor.UnknownEventAdvice) {
        container.addView(space(8))
        val pick = advice.pick
        for ((i, c) in advice.options.take(3).withIndex()) {
            val mark = if (pick === c) "★ " else "${i + 1}. "
            val color = if (pick === c) Palette.TEAL else Palette.TEXT
            container.addView(textView("$mark${c.name} (${Math.round(c.score)}점)", 13f, color, pick === c).apply {
                layoutParams = marginParams(top = 4)
            })
            container.addView(textView("   ${c.effect}", 11f, Palette.MUTED).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        container.addView(
            textView("※ 이벤트 DB에 없는 화면 — 선택지 문구 기준 비교(절대값 아님)", 11f, Palette.MUTED).apply {
                layoutParams = marginParams(top = 6)
            }
        )
    }

    /** 기존 선택지 순위(전투원·카드·효과 비교). */
    private fun addRankDetails(container: LinearLayout, result: Matching.RankResult) {
        val pick = result.pick ?: return
        val others = result.choices.filter { it.name != pick.name || it.kind != pick.kind }.take(3)
        if (others.isNotEmpty()) {
            container.addView(space(8))
            for ((i, c) in others.withIndex()) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = marginParams(top = 5)
                }
                row.addView(textView("${i + 2}", 12f, Palette.MUTED, true))
                row.addView(hspace(8))
                row.addView(textView(c.name, 14f, Palette.TEXT))
                row.addView(hspace(6))
                row.addView(badgeView(c.kind, Palette.MUTED, Palette.SURFACE2, 10f))
                row.addView(hspace(6))
                row.addView(
                    textView(Matching.oneLineReason(c), 11f, Palette.MUTED).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                )
                container.addView(row)
            }
        }
        if (result.note.isNotEmpty() && result.note != DEFAULT_NOTE) {
            container.addView(textView(result.note, 11f, Palette.MUTED).apply { layoutParams = marginParams(top = 8) })
        }
    }

    private fun statusBarHeight(): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = windowManager ?: return dp(24)
            return wm.currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        }
        return dp(24)
    }

    // ---------------- 내 파티 제거·선택 공략 ----------------

    /** 버블 길게 누르기 또는 결과 배지의 `공략` 버튼: 체크리스트 즐겨찾기 파티 공략을 띄운다. */
    private fun requestGuide() {
        if (!running || shuttingDown || guideLoading) return
        guideLoading = true
        executeAnalyzer(task = {
            val guide = try {
                val d = DataRepository(applicationContext).load().data
                val cl = ChecklistStore(applicationContext)
                    .load(d.allCombatants.toSet(), d.cardInfo.keys.toSet())
                ChaosGuide.forFavorites(cl.favorites, d)
            } catch (e: Exception) {
                null
            }
            mainHandler.post {
                guideLoading = false
                if (!running || shuttingDown) return@post
                if (guide == null) {
                    toastMain("내 파티 공략을 불러오지 못했어. 다시 눌러줘.")
                } else {
                    removeResult()
                    showGuide(guide)
                }
            }
        }, onRejected = {
            guideLoading = false
        })
    }

    private fun showGuide(guide: ChaosGuide.Guide) {
        val wm = windowManager ?: return
        removeGuide()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackground(roundedBg(0xF510151F.toInt(), 18f, 1.2f, Palette.TEAL))
            setPadding(dp(16), dp(12), dp(16), dp(14))
            tag = "overlay_guide_card"
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(badgeView("내 파티 공략", Palette.BG, Palette.TEAL, 11f))
        header.addView(hspace(6))
        header.addView(badgeView("제거·선택", Palette.TEXT, Palette.SURFACE2, 10f))
        header.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        header.addView(textView("닫기", 12f, Palette.MUTED, true).apply {
            setPadding(dp(10), dp(5), dp(10), dp(5))
            setBackground(roundedBg(Palette.SURFACE2, 8f))
            setOnClickListener { removeGuide() }
        })
        container.addView(header)

        if (!guide.partyBased) {
            container.addView(textView(ChaosGuide.EMPTY_PARTY_HINT, 11.5f, Palette.GOLD).apply {
                layoutParams = marginParams(top = 8)
            })
        }
        val shown = if (guide.partyBased) guide.notes.take(ChaosGuide.MAX_OVERLAY_MEMBERS) else guide.notes
        for (note in shown) {
            container.addView(divider(topMargin = 8))
            val head = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = marginParams(top = 8)
            }
            head.addView(textView(note.name, 15f, Palette.TEXT, true))
            if (guide.partyBased) {
                head.addView(hspace(6))
                head.addView(badgeView(note.role, Palette.MUTED, Palette.SURFACE2, 10f))
            }
            container.addView(head)
            container.addView(guideRow("제거", note.remove, Palette.GOLD))
            container.addView(guideRow("선택", note.pick, Palette.TEAL))
        }
        if (guide.partyBased && guide.notes.size > shown.size) {
            container.addView(
                textView("외 ${guide.notes.size - shown.size}명은 앱 홈 탭에서 확인해.", 11f, Palette.MUTED).apply {
                    layoutParams = marginParams(top = 6)
                }
            )
        }
        container.addView(divider(topMargin = 8))
        container.addView(guideRow("동선", guide.route, Palette.TEAL, top = 8))

        val root = FrameLayout(this).apply {
            setPadding(dp(10), dp(4), dp(10), 0)
            addView(container, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
            tag = "overlay_guide_root"
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // FLAG_SECURE: 다음 캡처에 배지·공략 글자가 찍혀 자기 자신을 OCR하지 않게 한다.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.y = dp(42) + statusBarHeight()
        try {
            wm.addView(root, lp)
            guideView = root
        } catch (e: Exception) {
            toastMain("공략을 띄우지 못했어 (${e.javaClass.simpleName}).")
            return
        }
        val dismiss = Runnable { removeGuide() }
        dismissGuide = dismiss
        mainHandler.postDelayed(dismiss, GUIDE_AUTO_DISMISS_MS)
    }

    private fun guideRow(label: String, text: String, labelColor: Int, top: Int = 5): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = marginParams(top = top)
        }
        row.addView(textView(label, 12f, labelColor, true).apply {
            layoutParams = LinearLayout.LayoutParams(dp(30), LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        row.addView(textView(text, 12f, Palette.TEXT).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        return row
    }

    private fun removeGuide() {
        dismissGuide?.let { mainHandler.removeCallbacks(it) }
        dismissGuide = null
        val v = guideView ?: return
        try {
            windowManager?.removeView(v)
        } catch (e: Exception) {
            // 이미 제거됨
        }
        guideView = null
    }

    private fun removeResult() {
        dismissBadge?.let { mainHandler.removeCallbacks(it) }
        dismissBadge = null
        val v = resultView ?: return
        try {
            windowManager?.removeView(v)
        } catch (e: Exception) {
            // 이미 제거됨
        }
        resultView = null
    }

    // ---------------- 정리 ----------------

    private fun releaseCapture() {
        captureGeneration++
        pendingCapture = false
        restoreBubble()
        captureTimeout?.let { mainHandler.removeCallbacks(it) }
        captureTimeout = null
        running = false
        isRunning = false
        analyzing = false
        guideLoading = false
        removeGuide()
        try {
            virtualDisplay?.release()
        } catch (e: Exception) {
        }
        virtualDisplay = null
        try {
            imageReader?.close()
        } catch (e: Exception) {
        }
        imageReader = null
        val cb = projectionCallback
        if (cb != null) {
            try {
                mediaProjection?.unregisterCallback(cb)
            } catch (e: Exception) {
            }
        }
        projectionCallback = null
        try {
            mediaProjection?.stop()
        } catch (e: Exception) {
        }
        mediaProjection = null
        try {
            captureThread?.quitSafely()
        } catch (e: Exception) {
        }
        captureThread = null
        captureHandler = null
    }

    private fun toastMain(message: String) {
        mainHandler.post {
            Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        shuttingDown = true
        removeResult()
        removeGuide()
        removeBubble()
        releaseCapture()
        analyzerExecutor.shutdownNow()
        mainHandler.removeCallbacksAndMessages(null)
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
        }
        isRunning = false
        foregroundStarted = false
        super.onDestroy()
    }
}

/**
 * 화면 가장자리에 붙는 작은 버블. 드래그하면 움직이고, 그냥 누르면 onTap(캡처·판정),
 * 길게 누르면 onLongPress(내 파티 공략)을 부른다. 이모지·글자 없이 도형만 그린다.
 */
@SuppressLint("ViewConstructor")
class BubbleView(
    context: Context,
    private val wm: WindowManager,
    private val params: WindowManager.LayoutParams,
    private var screenW: Int,
    private var screenH: Int,
    private val onTap: () -> Unit,
    private val onLongPress: () -> Unit = {}
) : View(context) {

    private val density = resources.displayMetrics.density
    private val sizePx = (58 * density).toInt()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downRawX = 0f
    private var downRawY = 0f
    private var startX = 0
    private var startY = 0
    private var dragging = false
    private var longPressed = false
    private var gradient: LinearGradient? = null
    private val longPressRunnable = Runnable {
        if (!dragging && !longPressed) {
            longPressed = true
            animate().scaleX(1f).scaleY(1f).setDuration(80).start()
            performLongClick()
        }
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val flatPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    init {
        contentDescription = "카제나 헬퍼 버블 — 누르면 화면을 읽어 1순위 추천, 길게 누르면 내 파티 공략"
        isClickable = true
        isLongClickable = true
    }

    /** 회전·해상도 변경 뒤 이동 범위를 새 화면 기준으로 바꾸고 위치를 화면 안으로 가둔다. */
    fun updateScreenBounds(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        screenW = width
        screenH = height
        val (x, y) = OverlayService.clampBubblePosition(params.x, params.y, screenW, screenH, sizePx)
        if (x != params.x || y != params.y) {
            params.x = x
            params.y = y
            try {
                wm.updateViewLayout(this, params)
            } catch (e: Exception) {
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val cx = w / 2f
        val cy = h / 2f
        val r = min(cx, cy) - 3f * density
        gradient = LinearGradient(
            cx - r, cy - r, cx + r, cy + r,
            Palette.ACCENT, Palette.TEAL, Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(cx, cy) - 3f * density
        // 바깥 헤일로
        flatPaint.style = Paint.Style.FILL
        flatPaint.shader = null
        flatPaint.color = 0x337C5CFF
        canvas.drawCircle(cx, cy, r + 3f * density, flatPaint)
        // 보라→민트 그라데이션 원 (셰이더는 onSizeChanged에서 미리 만들어 둔다)
        val shader = gradient
        if (shader != null) {
            fillPaint.style = Paint.Style.FILL
            fillPaint.shader = shader
            canvas.drawCircle(cx, cy, r, fillPaint)
        } else {
            flatPaint.color = Palette.ACCENT
            canvas.drawCircle(cx, cy, r, flatPaint)
        }
        // 안쪽 어두운 원
        flatPaint.shader = null
        flatPaint.color = 0xE610141F.toInt()
        canvas.drawCircle(cx, cy, r * 0.66f, flatPaint)
        // 스캔 브래킷 4개
        strokePaint.color = Palette.TEAL
        val b = r * 0.40f
        val arm = r * 0.22f
        val x0 = cx - b
        val x1 = cx + b
        val y0 = cy - b
        val y1 = cy + b
        canvas.drawLine(x0, y0 + arm, x0, y0, strokePaint)
        canvas.drawLine(x0, y0, x0 + arm, y0, strokePaint)
        canvas.drawLine(x1 - arm, y0, x1, y0, strokePaint)
        canvas.drawLine(x1, y0, x1, y0 + arm, strokePaint)
        canvas.drawLine(x1, y1 - arm, x1, y1, strokePaint)
        canvas.drawLine(x1, y1, x1 - arm, y1, strokePaint)
        canvas.drawLine(x0 + arm, y1, x0, y1, strokePaint)
        canvas.drawLine(x0, y1, x0, y1 - arm, strokePaint)
        // 중심점
        flatPaint.color = Palette.TEXT
        canvas.drawCircle(cx, cy, r * 0.11f, flatPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                startX = params.x
                startY = params.y
                dragging = false
                longPressed = false
                postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong())
                // 누르는 동안 살짝 커지게
                animate().scaleX(1.08f).scaleY(1.08f).setDuration(80).start()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!dragging && hypot(dx, dy) > slop) {
                    dragging = true
                    removeCallbacks(longPressRunnable)
                }
                if (dragging) {
                    params.x = (startX + dx.toInt()).coerceIn(0, maxOf(0, screenW - sizePx))
                    params.y = (startY + dy.toInt()).coerceIn(0, maxOf(0, screenH - sizePx))
                    try {
                        wm.updateViewLayout(this, params)
                    } catch (e: Exception) {
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                animate().scaleX(1f).scaleY(1f).setDuration(80).start()
                if (longPressed) {
                    longPressed = false
                } else if (dragging) {
                    // 좌우 가장자리로 붙이기
                    params.x = if (params.x + sizePx / 2 < screenW / 2) 0 else maxOf(0, screenW - sizePx)
                    try {
                        wm.updateViewLayout(this, params)
                    } catch (e: Exception) {
                    }
                } else {
                    performClick()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                longPressed = false
                animate().scaleX(1f).scaleY(1f).setDuration(80).start()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        onTap()
        return true
    }

    override fun performLongClick(): Boolean {
        super.performLongClick()
        onLongPress()
        return true
    }
}
