package com.olympus.tracker

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*

class ScreenCaptureService : Service() {

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null

    private lateinit var workerThread: HandlerThread
    private lateinit var worker: Handler

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var stopping = false

    private var frameCount = 0L
    private var analysisCount = 0L
    private var errorCount = 0L

    private var lastUpdate = 0L
    private var lastAnalysis = 0L

    private var gameState = "НЕ ОПРЕДЕЛЕНО"
    private var candidateState = "НЕ ОПРЕДЕЛЕНО"
    private var stableFrames = 0

    private var redPercent = 0
    private var whitePercent = 0
    private var blackPercent = 0

    private var lastError = ""

    private val regionX = 0.50f
    private val regionY = 0.656f
    private val regionRadius = 0.065f

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()

        workerThread = HandlerThread("OlympusAnalysis")
        workerThread.start()

        worker = Handler(workerThread.looper)

        val channel = NotificationChannel(
            "screen_capture",
            "Olympus Tracker",
            NotificationManager.IMPORTANCE_LOW
        )

        getSystemService(
            NotificationManager::class.java
        ).createNotificationChannel(channel)
    }

    private fun sendDiagnostics() {

        sendBroadcast(
            Intent("com.olympus.tracker.DIAGNOSTICS")
                .setPackage(packageName)
                .putExtra("state", gameState)
                .putExtra("frames", frameCount)
                .putExtra("red", redPercent)
                .putExtra("white", whitePercent)
                .putExtra("analysis", analysisCount)
                .putExtra("errors", errorCount)
                .putExtra("black", blackPercent)
        )
    }

    private fun createNotification(
        message: String,
        preview: Bitmap? = null
    ): Notification {

        val stopIntent = Intent(
            this,
            ScreenCaptureService::class.java
        ).apply {
            action = "STOP"
        }

        val stopAction = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or
                PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = Notification.Builder(
            this,
            "screen_capture"
        )
            .setContentTitle("Olympus Tracker")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Остановить",
                stopAction
            )

        if (preview != null) {

            builder.setStyle(
                Notification.BigPictureStyle()
                    .bigPicture(preview)
                    .setBigContentTitle(gameState)
                    .setSummaryText(message)
            )

        } else {

            builder.setStyle(
                Notification.BigTextStyle()
                    .bigText(message)
            )
        }

        return builder.build()
    }

    private fun createPreview(image: Image): Bitmap {

        val plane = image.planes[0]
        val buffer = plane.buffer

        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride

        val width = image.width
        val height = image.height

        val previewWidth = 320

        val previewHeight =
            (height.toFloat() / width * previewWidth)
                .toInt().coerceAtLeast(1)

        val pixels = IntArray(
            previewWidth * previewHeight
        )

        var blackPixels = 0

        for (y in 0 until previewHeight) {

            val sourceY = y * height / previewHeight

            for (x in 0 until previewWidth) {

                val sourceX = x * width / previewWidth

                val offset =
                    sourceY * rowStride +
                    sourceX * pixelStride

                if (offset + 2 < buffer.limit()) {

                    val r =
                        buffer.get(offset).toInt() and 255

                    val g =
                        buffer.get(offset + 1).toInt() and 255

                    val b =
                        buffer.get(offset + 2).toInt() and 255

                    pixels[y * previewWidth + x] =
                        Color.rgb(r, g, b)

                    if (r < 15 && g < 15 && b < 15) {
                        blackPixels++
                    }

                } else {

                    pixels[y * previewWidth + x] =
                        Color.BLACK

                    blackPixels++
                }
            }
        }

        blackPercent =
            blackPixels * 100 / pixels.size

        val bitmap = Bitmap.createBitmap(
            previewWidth,
            previewHeight,
            Bitmap.Config.ARGB_8888
        )

        bitmap.setPixels(
            pixels,
            0,
            previewWidth,
            0,
            0,
            previewWidth,
            previewHeight
        )

        val canvas = Canvas(bitmap)

        val paint = Paint(
            Paint.ANTI_ALIAS_FLAG
        ).apply {

            color = Color.GREEN
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }

        val cx = previewWidth * regionX
        val cy = previewHeight * regionY
        val radius = previewWidth * regionRadius

        canvas.drawCircle(
            cx,
            cy,
            radius,
            paint
        )

        canvas.drawLine(
            cx - 6,
            cy,
            cx + 6,
            cy,
            paint
        )

        canvas.drawLine(
            cx,
            cy - 6,
            cx,
            cy + 6,
            paint
        )

        paint.style = Paint.Style.FILL
        paint.color = Color.GREEN
        paint.textSize = 12f
        paint.typeface = Typeface.DEFAULT_BOLD

        canvas.drawText(
            "ANALYSIS",
            (cx - radius).coerceAtLeast(0f),
            (cy - radius - 5).coerceAtLeast(12f),
            paint
        )

        return bitmap
    }

    private fun analyzeButton(image: Image) {

        val plane = image.planes[0]
        val buffer = plane.buffer

        val width = image.width
        val height = image.height

        val centerX =
            (width * regionX).toInt()

        val centerY =
            (height * regionY).toInt()

        val radius =
            (width * regionRadius)
                .toInt().coerceAtLeast(1)

        var red = 0
        var white = 0
        var total = 0

        for (dy in -radius..radius step 3) {

            for (dx in -radius..radius step 3) {

                if (
                    dx * dx + dy * dy >
                    radius * radius
                ) {
                    continue
                }

                val x = centerX + dx
                val y = centerY + dy

                if (
                    x !in 0 until width ||
                    y !in 0 until height
                ) {
                    continue
                }

                val offset =
                    y * plane.rowStride +
                    x * plane.pixelStride

                if (offset + 2 >= buffer.limit()) {
                    continue
                }

                val r =
                    buffer.get(offset).toInt() and 255

                val g =
                    buffer.get(offset + 1).toInt() and 255

                val b =
                    buffer.get(offset + 2).toInt() and 255

                total++

                if (
                    r > 150 &&
                    r > g * 1.5f &&
                    r > b * 1.5f
                ) {
                    red++
                }

                if (
                    r > 210 &&
                    g > 210 &&
                    b > 210
                ) {
                    white++
                }
            }
        }

        if (total == 0) {

            gameState = "НЕТ ДАННЫХ"
            candidateState = "НЕ ОПРЕДЕЛЕНО"

            stableFrames = 0
            redPercent = 0
            whitePercent = 0

            throw IllegalStateException(
                "Область анализа пуста"
            )
        }

        redPercent = red * 100 / total

        whitePercent = white * 100 / total

        val detected = when {

            redPercent >= 18 &&
                whitePercent < 20 ->
                "ВРАЩЕНИЕ"

            whitePercent >= 15 &&
                redPercent < 12 ->
                "ОЖИДАНИЕ"

            else ->
                "НЕ ОПРЕДЕЛЕНО"
        }

        if (detected == candidateState) {

            stableFrames =
                (stableFrames + 1).coerceAtMost(3)

        } else {

            candidateState = detected
            stableFrames = 1
        }

        if (stableFrames >= 3) {
            gameState = candidateState
        }

        analysisCount++
    }

    private fun registerError(e: Exception) {

        errorCount++

        lastError =
            e.message ?: e.javaClass.simpleName

        android.util.Log.e(
            "OlympusCapture",
            "Processing error",
            e
        )
    }

    private fun processFrame(source: ImageReader) {

        if (stopping) return

        try {

            source.acquireLatestImage()?.use { image ->

                frameCount++

                val now =
                    SystemClock.elapsedRealtime()

                if (now - lastAnalysis >= 150L) {

                    lastAnalysis = now

                    try {

                        analyzeButton(image)

                    } catch (e: Exception) {

                        registerError(e)

                        gameState = "ОШИБКА АНАЛИЗА"
                        stableFrames = 0
                    }

                    sendDiagnostics()
                }

                if (now - lastUpdate >= 1000L) {

                    lastUpdate = now

                    try {

                        val preview =
                            createPreview(image)

                        val message =
                            "$gameState | " +
                            "Кадры: $frameCount | " +
                            "Анализ: $analysisCount | " +
                            "R: $redPercent% | " +
                            "W: $whitePercent% | " +
                            "Чёрный: $blackPercent% | " +
                            "Ошибки: $errorCount" +
                            if (lastError.isNotBlank()) {
                                " | $lastError"
                            } else {
                                ""
                            }

                        if (!stopping) {

                            getSystemService(
                                NotificationManager::class.java
                            ).notify(
                                1001,
                                createNotification(
                                    message,
                                    preview
                                )
                            )
                        }

                    } catch (e: Exception) {

                        registerError(e)
                    }
                }
            }

        } catch (e: Exception) {

            if (!stopping) {

                registerError(e)

                gameState = "ОШИБКА КАДРА"

                sendDiagnostics()
            }
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {

        if (intent?.action == "STOP") {

            stopSelf()

            return START_NOT_STICKY
        }

        if (projection != null || stopping) {

            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(
            "resultCode",
            Activity.RESULT_CANCELED
        ) ?: Activity.RESULT_CANCELED

        @Suppress("DEPRECATION")
        val data =
            intent?.getParcelableExtra<Intent>("data")

        if (
            resultCode != Activity.RESULT_OK ||
            data == null
        ) {

            stopSelf()

            return START_NOT_STICKY
        }

        frameCount = 0L
        analysisCount = 0L
        errorCount = 0L

        lastUpdate = 0L
        lastAnalysis = 0L

        gameState = "НЕ ОПРЕДЕЛЕНО"
        candidateState = "НЕ ОПРЕДЕЛЕНО"

        stableFrames = 0

        redPercent = 0
        whitePercent = 0
        blackPercent = 0

        lastError = ""

        try {

            val notification = createNotification(
                "Запуск диагностического захвата..."
            )

            if (Build.VERSION.SDK_INT >= 29) {

                startForeground(
                    1001,
                    notification,
                    ServiceInfo
                        .FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )

            } else {

                startForeground(
                    1001,
                    notification
                )
            }

            val manager = getSystemService(
                MediaProjectionManager::class.java
            )

            projection = manager.getMediaProjection(
                resultCode,
                data
            )

            projection?.registerCallback(

                object : MediaProjection.Callback() {

                    override fun onStop() {

                        stopSelf()
                    }
                },

                mainHandler
            )

            val metrics = resources.displayMetrics

            reader = ImageReader.newInstance(
                metrics.widthPixels,
                metrics.heightPixels,
                PixelFormat.RGBA_8888,
                2
            )

            reader?.setOnImageAvailableListener(

                { source ->

                    processFrame(source)
                },

                worker
            )

            display = projection?.createVirtualDisplay(
                "OlympusCapture",
                metrics.widthPixels,
                metrics.heightPixels,
                metrics.densityDpi,
                DisplayManager
                    .VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader?.surface,
                null,
                worker
            )

            if (display == null) {

                throw IllegalStateException(
                    "Не удалось создать виртуальный экран"
                )
            }

        } catch (e: Exception) {

            registerError(e)

            gameState = "ОШИБКА ЗАХВАТА"

            sendDiagnostics()

            stopSelf()
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {

        stopping = true

        reader?.setOnImageAvailableListener(
            null,
            null
        )

        display?.release()
        display = null

        val oldProjection = projection
        projection = null

        oldProjection?.stop()

        worker.post {

            reader?.close()
            reader = null

            gameState = "ЗАХВАТ ОСТАНОВЛЕН"

            redPercent = 0
            whitePercent = 0

            sendDiagnostics()

            workerThread.quitSafely()
        }

        stopForeground(
            STOP_FOREGROUND_REMOVE
        )

        super.onDestroy()
    }
}
