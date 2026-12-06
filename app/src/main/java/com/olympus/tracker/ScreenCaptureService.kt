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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ScreenCaptureService : Service() {

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null

    private lateinit var workerThread: HandlerThread
    private lateinit var worker: Handler

    private val mainHandler =
        Handler(Looper.getMainLooper())

    @Volatile
    private var stopping = false

    private var frameCount = 0L
    private var analysisCount = 0L
    private var errorCount = 0L
    private var spinCount = 0L

    private var lastUpdate = 0L
    private var lastAnalysis = 0L
    private var spinStartedAt = 0L

    private var spinActive = false
    private var armed = false

    private var gameState = "НЕ ОПРЕДЕЛЕНО"
    private var candidateState = "НЕ ОПРЕДЕЛЕНО"

    private var stableFrames = 0

    private var redPercent = 0
    private var whitePercent = 0

    private var lastError = ""
    private var lastEvent = "Запуск захвата"

    private val regionX = 0.50f
    private val regionY = 0.656f
    private val regionRadius = 0.065f

    private val redThreshold = 12
    private val whiteThreshold = 15

    private val logFile: File
        get() = File(filesDir, "capture_log.txt")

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

    private fun writeLog(message: String) {

        try {

            val time = SimpleDateFormat(
                "HH:mm:ss.SSS",
                Locale.US
            ).format(Date())

            if (logFile.length() > 500000L) {

                val oldFile = File(
                    filesDir,
                    "capture_log_previous.txt"
                )

                oldFile.delete()
                logFile.renameTo(oldFile)
            }

            logFile.appendText(
                "$time | $message\n"
            )

        } catch (e: Exception) {

            android.util.Log.e(
                "OlympusCapture",
                "Log error",
                e
            )
        }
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
                .putExtra("spins", spinCount)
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
            .setContentTitle(
                "Olympus Tracker | Спины: $spinCount"
            )
            .setContentText(message)
            .setSmallIcon(
                android.R.drawable.ic_menu_camera
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(
                Notification.VISIBILITY_SECRET
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Остановить",
                stopAction
            )

        if (preview != null) {

            builder.setStyle(

                Notification.BigPictureStyle()
                    .bigPicture(preview)
                    .setBigContentTitle(
                        "Спины: $spinCount | $gameState"
                    )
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

    private fun createRegionPreview(
        image: Image
    ): Bitmap {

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

        val cropRadius = radius * 2

        val left =
            (centerX - cropRadius)
                .coerceAtLeast(0)

        val top =
            (centerY - cropRadius)
                .coerceAtLeast(0)

        val right =
            (centerX + cropRadius)
                .coerceAtMost(width)

        val bottom =
            (centerY + cropRadius)
                .coerceAtMost(height)

        val cropWidth =
            (right - left).coerceAtLeast(1)

        val cropHeight =
            (bottom - top).coerceAtLeast(1)

        val previewWidth = 320
        val previewHeight = 320

        val pixels = IntArray(
            previewWidth * previewHeight
        )

        for (y in 0 until previewHeight) {

            val sourceY =
                top + y * cropHeight / previewHeight

            for (x in 0 until previewWidth) {

                val sourceX =
                    left + x * cropWidth / previewWidth

                val offset =
                    sourceY * plane.rowStride +
                    sourceX * plane.pixelStride

                if (offset + 2 < buffer.limit()) {

                    val r =
                        buffer.get(offset).toInt() and 255

                    val g =
                        buffer.get(offset + 1).toInt() and 255

                    val b =
                        buffer.get(offset + 2).toInt() and 255

                    pixels[y * previewWidth + x] =
                        Color.rgb(r, g, b)

                } else {

                    pixels[y * previewWidth + x] =
                        Color.BLACK
                }
            }
        }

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
        )

        val cx =
            (centerX - left).toFloat() /
                cropWidth * previewWidth

        val cy =
            (centerY - top).toFloat() /
                cropHeight * previewHeight

        val rx =
            radius.toFloat() /
                cropWidth * previewWidth

        val ry =
            radius.toFloat() /
                cropHeight * previewHeight

        paint.color = Color.GREEN
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f

        canvas.drawOval(

            RectF(
                cx - rx,
                cy - ry,
                cx + rx,
                cy + ry
            ),

            paint
        )

        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK

        canvas.drawRect(
            0f,
            0f,
            previewWidth.toFloat(),
            48f,
            paint
        )

        paint.color = Color.WHITE
        paint.textSize = 17f
        paint.typeface = Typeface.DEFAULT_BOLD

        canvas.drawText(
            "SPINS: $spinCount",
            8f,
            19f,
            paint
        )

        canvas.drawText(
            "R: $redPercent%   W: $whitePercent%",
            8f,
            39f,
            paint
        )

        return bitmap
    }

    private fun processState(
        detected: String,
        now: Long
    ) {

        if (detected == candidateState) {

            stableFrames =
                (stableFrames + 1)
                    .coerceAtMost(10)

        } else {

            candidateState = detected
            stableFrames = 1
        }

        val requiredFrames =
            if (detected == "ОЖИДАНИЕ") 4
            else 2

        if (stableFrames < requiredFrames) {
            return
        }

        if (gameState != detected) {

            gameState = detected

            writeLog(
                "STATE=$gameState | " +
                "R=$redPercent | W=$whitePercent"
            )
        }

        when (detected) {

            "ОЖИДАНИЕ" -> {

                if (spinActive) {

                    val duration =
                        now - spinStartedAt

                    spinActive = false

                    if (duration in 300L..120000L) {

                        spinCount++

                        lastEvent =
                            "Спин №$spinCount завершён"

                        writeLog(
                            "SPIN_END | " +
                            "COUNT=$spinCount | " +
                            "DURATION=${duration}ms"
                        )

                    } else {

                        lastEvent =
                            "Неверная длительность"

                        writeLog(
                            "SPIN_REJECTED | " +
                            "DURATION=${duration}ms"
                        )
                    }
                }

                armed = true
            }

            "ВРАЩЕНИЕ" -> {

                if (armed && !spinActive) {

                    armed = false
                    spinActive = true
                    spinStartedAt = now

                    lastEvent =
                        "Начало вращения"

                    writeLog(
                        "SPIN_START | " +
                        "R=$redPercent | W=$whitePercent"
                    )
                }
            }
        }

        if (
            spinActive &&
            now - spinStartedAt > 120000L
        ) {

            spinActive = false
            armed = false

            lastEvent = "Вращение сброшено"

            writeLog("SPIN_TIMEOUT")
        }
    }

    private fun analyzeButton(
        image: Image,
        now: Long
    ) {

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

            throw IllegalStateException(
                "Область анализа пуста"
            )
        }

        redPercent = red * 100 / total
        whitePercent = white * 100 / total

        analysisCount++

        val detected = when {

            redPercent >= redThreshold &&
                whitePercent < 12 ->
                "ВРАЩЕНИЕ"

            whitePercent >= whiteThreshold &&
                redPercent < 8 ->
                "ОЖИДАНИЕ"

            else ->
                "НЕ ОПРЕДЕЛЕНО"
        }

        processState(detected, now)
    }

    private fun registerError(e: Exception) {

        errorCount++

        lastError =
            e.message ?: e.javaClass.simpleName

        writeLog(
            "ERROR | $lastError"
        )

        android.util.Log.e(
            "OlympusCapture",
            "Processing error",
            e
        )
    }

    private fun processFrame(
        source: ImageReader
    ) {

        if (stopping) return

        try {

            source.acquireLatestImage()?.use { image ->

                frameCount++

                val now =
                    SystemClock.elapsedRealtime()

                if (now - lastAnalysis >= 100L) {

                    lastAnalysis = now

                    try {

                        analyzeButton(image, now)

                    } catch (e: Exception) {

                        registerError(e)

                        gameState = "ОШИБКА АНАЛИЗА"
                        stableFrames = 0
                        spinActive = false
                        armed = false
                    }

                    sendDiagnostics()
                }

                if (now - lastUpdate >= 1000L) {

                    lastUpdate = now

                    val preview =
                        createRegionPreview(image)

                    val message =
                        "Кадры: $frameCount | " +
                        "Анализ: $analysisCount | " +
                        "R: $redPercent% | " +
                        "W: $whitePercent% | " +
                        "Ошибки: $errorCount | " +
                        lastEvent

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
                }
            }

        } catch (e: Exception) {

            if (!stopping) {

                registerError(e)

                gameState = "ОШИБКА КАДРА"

                spinActive = false
                armed = false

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
        spinCount = 0L

        lastUpdate = 0L
        lastAnalysis = 0L
        spinStartedAt = 0L

        spinActive = false
        armed = false

        gameState = "НЕ ОПРЕДЕЛЕНО"
        candidateState = "НЕ ОПРЕДЕЛЕНО"

        stableFrames = 0

        redPercent = 0
        whitePercent = 0

        lastError = ""
        lastEvent = "Запуск захвата"

        writeLog("SESSION_START")

        try {

            val notification = createNotification(
                "Запуск захвата экрана..."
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

            writeLog(
                "SESSION_END | " +
                "SPINS=$spinCount | " +
                "FRAMES=$frameCount | " +
                "ERRORS=$errorCount"
            )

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
