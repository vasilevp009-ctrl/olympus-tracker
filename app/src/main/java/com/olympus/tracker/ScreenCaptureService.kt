package com.olympus.tracker

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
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

    private val handler = Handler(Looper.getMainLooper())

    private var frameCount = 0L
    private var lastUpdate = 0L
    private var lastAnalysis = 0L

    private var gameState = "НЕ ОПРЕДЕЛЕНО"
    private var candidateState = "НЕ ОПРЕДЕЛЕНО"
    private var stableFrames = 0

    private var redPercent = 0
    private var whitePercent = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()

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
        )
    }

    private fun createNotification(
        message: String,
        preview: Bitmap? = null
    ): Notification {

        val stopIntent = Intent(
            this, ScreenCaptureService::class.java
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
            this, "screen_capture"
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

        val previewWidth = 240

        val previewHeight =
            (height.toFloat() / width * previewWidth)
                .toInt().coerceAtLeast(1)

        val pixels = IntArray(
            previewWidth * previewHeight
        )

        for (y in 0 until previewHeight) {

            val sourceY = y * height / previewHeight

            for (x in 0 until previewWidth) {

                val sourceX = x * width / previewWidth

                val offset =
                    sourceY * rowStride +
                    sourceX * pixelStride

                if (offset + 2 < buffer.limit()) {

                    val r = buffer.get(offset).toInt() and 255
                    val g = buffer.get(offset + 1).toInt() and 255
                    val b = buffer.get(offset + 2).toInt() and 255

                    pixels[y * previewWidth + x] =
                        Color.rgb(r, g, b)
                }
            }
        }

        return Bitmap.createBitmap(
            pixels,
            previewWidth,
            previewHeight,
            Bitmap.Config.ARGB_8888
        )
    }

    private fun analyzeButton(image: Image) {

        val plane = image.planes[0]
        val buffer = plane.buffer

        val width = image.width
        val height = image.height

        val centerX = (width * 0.50f).toInt()
        val centerY = (height * 0.656f).toInt()

        val radius = (width * 0.065f)
            .toInt().coerceAtLeast(1)

        var red = 0
        var white = 0
        var total = 0

        for (dy in -radius..radius step 3) {

            for (dx in -radius..radius step 3) {

                if (dx * dx + dy * dy > radius * radius) {
                    continue
                }

                val x = centerX + dx
                val y = centerY + dy

                if (x !in 0 until width ||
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

                val r = buffer.get(offset).toInt() and 255
                val g = buffer.get(offset + 1).toInt() and 255
                val b = buffer.get(offset + 2).toInt() and 255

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

            gameState = "НЕ ОПРЕДЕЛЕНО"
            candidateState = "НЕ ОПРЕДЕЛЕНО"
            stableFrames = 0

            redPercent = 0
            whitePercent = 0

            return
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

            stableFrames = (stableFrames + 1)
                .coerceAtMost(3)

        } else {

            candidateState = detected
            stableFrames = 1
        }

        if (stableFrames >= 3) {
            gameState = candidateState
        }
    }

    private fun blackPercentage(bitmap: Bitmap): Int {

        val pixels = IntArray(
            bitmap.width * bitmap.height
        )

        bitmap.getPixels(
            pixels,
            0,
            bitmap.width,
            0,
            0,
            bitmap.width,
            bitmap.height
        )

        var blackPixels = 0

        for (pixel in pixels) {

            if (
                Color.red(pixel) < 15 &&
                Color.green(pixel) < 15 &&
                Color.blue(pixel) < 15
            ) {
                blackPixels++
            }
        }

        return blackPixels * 100 / pixels.size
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

        if (projection != null) {
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(
            "resultCode",
            Activity.RESULT_CANCELED
        ) ?: Activity.RESULT_CANCELED

        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>("data")

        if (resultCode != Activity.RESULT_OK || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        frameCount = 0L
        lastUpdate = 0L
        lastAnalysis = 0L

        gameState = "НЕ ОПРЕДЕЛЕНО"
        candidateState = "НЕ ОПРЕДЕЛЕНО"
        stableFrames = 0

        redPercent = 0
        whitePercent = 0

        try {

            val notification = createNotification(
                "Ожидание кадров экрана..."
            )

            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    1001,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(1001, notification)
            }

            val manager = getSystemService(
                MediaProjectionManager::class.java
            )

            projection = manager.getMediaProjection(
                resultCode, data
            )

            projection?.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        stopSelf()
                    }
                },
                handler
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

                    try {

                        source.acquireLatestImage()?.use { image ->

                            frameCount++

                            val now = SystemClock.elapsedRealtime()

                            if (now - lastAnalysis >= 150L) {

                                lastAnalysis = now

                                analyzeButton(image)

                                sendDiagnostics()
                            }

                            if (now - lastUpdate >= 1000L) {

                                lastUpdate = now

                                val preview = createPreview(image)

                                val black = blackPercentage(preview)

                                val message =
                                    "$gameState | " +
                                    "Кадры: $frameCount | " +
                                    "R: $redPercent% | " +
                                    "W: $whitePercent% | " +
                                    "Чёрный: $black%"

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

                    } catch (e: Exception) {

                        android.util.Log.e(
                            "OlympusCapture",
                            "Frame error",
                            e
                        )
                    }
                },
                handler
            )

            display = projection?.createVirtualDisplay(
                "OlympusCapture",
                metrics.widthPixels,
                metrics.heightPixels,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader?.surface,
                null,
                handler
            )

        } catch (e: Exception) {

            android.util.Log.e(
                "OlympusCapture",
                "Capture error",
                e
            )

            stopSelf()
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {

        reader?.setOnImageAvailableListener(null, null)

        display?.release()
        display = null

        reader?.close()
        reader = null

        val oldProjection = projection
        projection = null
        oldProjection?.stop()

        gameState = "ЗАХВАТ ОСТАНОВЛЕН"

        redPercent = 0
        whitePercent = 0

        sendDiagnostics()

        stopForeground(STOP_FOREGROUND_REMOVE)

        super.onDestroy()
    }
}
