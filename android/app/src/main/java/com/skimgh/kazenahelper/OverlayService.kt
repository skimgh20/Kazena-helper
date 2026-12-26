package com.skimgh.kazenahelper

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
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
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.min

/**
 * 플로팅 버블 오버레이 + 화면 캡처(MediaProjection) + 온디바이스 OCR(ML Kit 한국어).
 *
 * - 100% 읽기 전용: 화면을 캡처해 글자를 읽고 추천을 보여줄 뿐,
 *   게임 조작·터치 주입·접근성 서비스·메모리 읽기는 하지 않는다.
 * - 버블을 누를 때만 현재 프레임을 읽는다(평소에는 캡처 처리 없음).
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
        const val CAPTURE_TIMEOUT_MS = 2500L
        const val DEFAULT_NOTE = "BEST는 파티와 AP에 따라 달라져. 절대값이 아니야."

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val analyzerExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "kazena-ocr") }

    private var windowManager: WindowManager? = null
    private var bubbleView: BubbleView? = null
    private var resultView: View? = null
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
    private var captureTimeout: Runnable? = null
    private var dismissBadge: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                val data = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
                if (resultCode != Activity.RESULT_OK || data == null) {
                    toastMain("화면 캡처 권한이 없어 오버레이를 시작하지 않았어.")
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!Settings.canDrawOverlays(this)) {
                    toastMain("'다른 앱 위에 표시' 권한을 먼저 허용해줘.")
                    stopSelf()
                    return START_NOT_STICKY
                }
                // Android 14+: mediaProjection 타입 전경 서비스로 먼저 올린 뒤 getMediaProjection 해야 한다.
                try {
                    startAsForeground()
                } catch (e: Exception) {
                    toastMain("화면 캡처 서비스를 시작하지 못했어 (${e.javaClass.simpleName}).")
                    stopSelf()
                    return START_NOT_STICKY
                }
                startCapture(resultCode, data)
            }
            else -> {
                if (!running) stopSelf()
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
    }

    private fun screenSize(): Pair<Int, Int> {
        val wm = windowManager ?: return Pair(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            Pair(bounds.width(), bounds.height())
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            Pair(dm.widthPixels, dm.heightPixels)
        }
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        releaseCapture()
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        try {
            val projection = mpm.getMediaProjection(resultCode, data)
            if (projection == null) {
                toastMain("화면 캡처를 시작하지 못했어.")
                stopSelf()
                return
            }
            mediaProjection = projection
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    if (!shuttingDown) {
                        toastMain("화면 캡처가 중지됐어. 오버레이를 다시 시작해줘.")
                        stopSelf()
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
            virtualDisplay = projection.createVirtualDisplay(
                "KazenaHelperCapture",
                screenWidth, screenHeight,
                resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface, null, handler
            )
            running = true
            isRunning = true
            showBubble()
        } catch (e: SecurityException) {
            toastMain("화면 캡처 권한이 취소됐어. 오버레이를 다시 시작해줘.")
            stopSelf()
        } catch (e: Exception) {
            toastMain("화면 캡처를 시작하지 못했어 (${e.javaClass.simpleName}).")
            stopSelf()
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
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = (screenWidth - size - dp(8)).coerceAtLeast(0)
        lp.y = (screenHeight / 3).coerceAtLeast(dp(24))
        val bubble = BubbleView(this, wm, lp, screenWidth, screenHeight) { requestCapture() }
        try {
            wm.addView(bubble, lp)
            bubbleView = bubble
        } catch (e: Exception) {
            toastMain("버블을 띄우지 못했어 (${e.javaClass.simpleName}).")
            stopSelf()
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
        // 버블을 누른 캡처 요청이 있을 때만 프레임을 가져간다(평소에는 큐에 둔 최신 프레임 유지).
        if (!pendingCapture) return
        val image = try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            null
        } ?: return
        pendingCapture = false
        captureTimeout?.let { mainHandler.removeCallbacks(it) }
        handleImage(image)
    }

    private fun requestCapture() {
        if (!running || imageReader == null) return
        if (analyzing) {
            toastMain("아직 분석 중이야. 잠깐만.")
            return
        }
        if (pendingCapture) return
        pendingCapture = true
        val handler = captureHandler
        if (handler == null) {
            pendingCapture = false
            return
        }
        handler.post {
            val reader = imageReader
            if (reader == null) {
                pendingCapture = false
                return@post
            }
            val image = try {
                reader.acquireLatestImage()
            } catch (e: Exception) {
                null
            }
            if (image != null) {
                pendingCapture = false
                handleImage(image)
            } else {
                // 정지 화면이라 대기 중인 프레임이 없으면 다음 프레임을 잠깐 기다린다.
                val timeout = Runnable {
                    if (pendingCapture) {
                        pendingCapture = false
                        toastMain("화면 프레임을 받지 못했어. 게임 화면을 살짝 움직인 뒤 버블을 다시 눌러줘.")
                    }
                }
                captureTimeout = timeout
                mainHandler.postDelayed(timeout, CAPTURE_TIMEOUT_MS)
            }
        }
    }

    private fun handleImage(image: Image) {
        val bitmap: Bitmap? = try {
            imageToBitmap(image, screenWidth, screenHeight)
        } catch (e: Exception) {
            null
        } finally {
            try {
                image.close()
            } catch (e: Exception) {
                // 무시
            }
        }
        if (bitmap == null) {
            toastMain("화면을 읽지 못했어. 다시 눌러줘.")
            return
        }
        analyzing = true
        analyzerExecutor.execute {
            try {
                val repository = DataRepository(applicationContext)
                val loaded = repository.load()
                val data = loaded.data
                val checklist = ChecklistStore(applicationContext)
                    .load(data.allCombatants.toSet(), data.cardInfo.keys.toSet())
                val targets = (checklist.favorites + checklist.targets).toSet()
                val outcome = Analyzer.analyze(
                    bitmap.width, bitmap.height,
                    { region -> MlKitOcr.cropAndRecognize(bitmap, region) },
                    data = data,
                    owned = emptySet(),
                    targets = targets
                )
                bitmap.recycle()
                mainHandler.post {
                    analyzing = false
                    if (running && !shuttingDown) showResult(outcome)
                }
            } catch (e: Exception) {
                try {
                    bitmap.recycle()
                } catch (_: Exception) {
                }
                mainHandler.post {
                    analyzing = false
                    toastMain("인식 중 문제가 생겼어 (${e.javaClass.simpleName}). 다시 눌러줘.")
                }
            }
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
        val result = outcome.result
        val pick = result.pick

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackground(
                roundedBg(
                    Palette.OVERLAY_CARD, 18f, 1.2f,
                    if (pick != null) Palette.TEAL else Palette.GOLD
                )
            )
            setPadding(dp(16), dp(12), dp(16), dp(14))
        }

        // 헤더: [1순위 추천] [전투원]            [닫기]
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            badgeView(
                if (pick != null) "1순위 추천" else "판정 보류",
                if (pick != null) Palette.BG else Palette.GOLD,
                if (pick != null) Palette.TEAL else Palette.GOLD_DIM
            )
        )
        if (pick != null) {
            header.addView(hspace(6))
            header.addView(badgeView(pick.kind, Palette.TEXT, Palette.SURFACE2))
        }
        header.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        val closeBtn = textView("닫기", 12f, Palette.MUTED, true).apply {
            setPadding(dp(10), dp(5), dp(10), dp(5))
            setBackground(roundedBg(Palette.SURFACE2, 8f))
            setOnClickListener { removeResult() }
        }
        header.addView(closeBtn)
        container.addView(header)

        if (pick != null) {
            container.addView(space(8))
            container.addView(textView(pick.name, 22f, Palette.TEXT, true))
            container.addView(space(4))
            container.addView(textView(Matching.oneLineReason(pick), 13f, Palette.TEAL))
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
                        },
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    )
                    container.addView(row)
                }
            }
            if (result.note.isNotEmpty() && result.note != DEFAULT_NOTE) {
                container.addView(textView(result.note, 11f, Palette.MUTED).apply { layoutParams = marginParams(top = 8) })
            }
        } else {
            container.addView(space(8))
            container.addView(textView("1순위를 정할 수 없어", 18f, Palette.GOLD, true))
            container.addView(space(4))
            container.addView(textView(result.note, 13f, Palette.TEXT))
            val listed = result.choices.take(3)
            if (listed.isNotEmpty()) {
                container.addView(space(6))
                container.addView(
                    textView(
                        listed.joinToString(" · ") { "${it.name}(${it.kind})" },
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
        container.setOnClickListener { removeResult() }

        val root = FrameLayout(this).apply {
            setPadding(dp(10), dp(4), dp(10), 0)
            addView(container, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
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

    private fun statusBarHeight(): Int {
        val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) resources.getDimensionPixelSize(resId) else dp(24)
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
        pendingCapture = false
        captureTimeout?.let { mainHandler.removeCallbacks(it) }
        captureTimeout = null
        running = false
        isRunning = false
        analyzing = false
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
        removeBubble()
        releaseCapture()
        analyzerExecutor.shutdownNow()
        mainHandler.removeCallbacksAndMessages(null)
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
        }
        isRunning = false
        super.onDestroy()
    }
}

/**
 * 화면 가장자리에 붙는 작은 버블. 드래그하면 움직이고, 그냥 누르면 onTap(캡처·판정)을 부른다.
 * 이모지·글자 없이 도형만 그린다.
 */
class BubbleView(
    context: Context,
    private val wm: WindowManager,
    private val params: WindowManager.LayoutParams,
    private val screenW: Int,
    private val screenH: Int,
    private val onTap: () -> Unit
) : View(context) {

    private val density = resources.displayMetrics.density
    private val sizePx = (58 * density).toInt()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downRawX = 0f
    private var downRawY = 0f
    private var startX = 0
    private var startY = 0
    private var dragging = false

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val flatPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    init {
        contentDescription = "카제나 헬퍼 버블 — 누르면 화면을 읽어 1순위 추천을 보여줘"
        isClickable = true
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(cx, cy) - 3f * density
        // 바깥 헤일로
        flatPaint.style = Paint.Style.FILL
        flatPaint.color = 0x337C5CFF
        canvas.drawCircle(cx, cy, r + 3f * density, flatPaint)
        // 보라→민트 그라데이션 원
        fillPaint.style = Paint.Style.FILL
        fillPaint.shader = LinearGradient(
            cx - r, cy - r, cx + r, cy + r,
            Palette.ACCENT, Palette.TEAL, Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r, fillPaint)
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
                // 누르는 동안 살짝 커지게
                animate().scaleX(1.08f).scaleY(1.08f).setDuration(80).start()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!dragging && hypot(dx, dy) > slop) dragging = true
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
                animate().scaleX(1f).scaleY(1f).setDuration(80).start()
                if (dragging) {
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
}
