package com.olympus.tracker

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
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

    private fun createNotification(
        message: String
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

        return Notification.Builder(
            this, "screen_capture"
        )
            .setContentTitle("Olympus Tracker")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Остановить",
                stopAction
            )
            .build()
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

                            if (now - lastUpdate >= 1000L) {

                                lastUpdate = now

                                val message =
                                    "Кадры: $frameCount | " +
                                    "${image.width} x ${image.height}"

                                getSystemService(
                                    NotificationManager::class.java
                                ).notify(
                                    1001,
                                    createNotification(message)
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

        projection?.stop()
        projection = null

        stopForeground(STOP_FOREGROUND_REMOVE)

        super.onDestroy()
    }
}
