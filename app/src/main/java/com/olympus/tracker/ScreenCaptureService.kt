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
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class ScreenCaptureService : Service() {

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null

    private lateinit var workerThread: HandlerThread
    private lateinit var worker: Handler
    private lateinit var ocrThread: HandlerThread
    private lateinit var ocrWorker: Handler

    private var ocrEngine: OcrEngine? = null
    private val ocrBusy = AtomicBoolean(false)

    private var lastOcr = 0L
    private val ocrInterval = 1500L

    @Volatile
    private var ocrProcessed = 0L

    @Volatile
    private var ocrErrors = 0L

    @Volatile
    private var ocrDuration = 0L

    @Volatile
    private var ocrStatus = "Ожидание"

    @Volatile
    private var ocrText = ""

    private val mainHandler =
        Handler(Looper.getMainLooper())

    private var storage: SessionStorage? = null
    private var sessionId = 0L
    private var savedSpins = 0L
    private var storageErrors = 0L

    @Volatile
    private var stopping = false

    @Volatile
    private var frameCount = 0L

    private var analysisCount = 0L
    private var errorCount = 0L
    private var spinCount = 0L
    private var totalSpins = 0L

    private var lastUpdate = 0L
    private var lastAnalysis = 0L
    private var lastPublish = 0L
    private var spinStartedAt = 0L

    // Finance snapshots are owned by the analysis worker.
    private data class FinanceSpin(
        val number: Long,
        val start: Long,
        var end: Long = Long.MAX_VALUE,
        var id: Long = 0L,
        var before: GameRecognizer.GameFrame? = null,
        var after: GameRecognizer.GameFrame? = null,
        val bets: MutableSet<java.math.BigDecimal> = mutableSetOf(),
        var currency: String? = null,
        var conflict: Boolean = false,
        var persisted: Boolean = false
    )

    private val financeSpins = mutableListOf<FinanceSpin>()
    private var idleFinance: GameRecognizer.GameFrame? = null
    private var idleFinanceNumber = -1L
    private var activeFinance: FinanceSpin? = null

    private fun acceptFinance(frame: GameRecognizer.GameFrame, captured: Long, idle: Boolean, number: Long) {
        if (frame.currency == null) return
        if (idle && frame.balance != null && frame.bet != null) {
            idleFinance = frame
            idleFinanceNumber = number
            // Idle frame belongs to the completed spin, and can be the
            // baseline for the next one, even if OCR returned late.
            financeSpins.lastOrNull { it.number == number && captured >= it.end }?.let {
                if (it.after == null && captured - it.end <= 2500L) {
                    it.after = frame
                    mergeFinance(it, frame)
                    persistFinance(it)
                }
            }
            financeSpins.firstOrNull { it.number == number + 1 && captured < it.start && it.start - captured <= 2500L }?.let {
                if (it.before == null || frame.timestamp > it.before!!.timestamp) {
                    it.before = frame
                    mergeFinance(it, frame)
                    persistFinance(it)
                }
            }
        } else if (!idle) {
            financeSpins.lastOrNull { it.number == number && captured >= it.start && captured < it.end }?.let {
                mergeFinance(it, frame)
                persistFinance(it)
            }
        }
    }

    private fun mergeFinance(spin: FinanceSpin, frame: GameRecognizer.GameFrame) {
        val currency = frame.currency ?: return
        if (spin.currency != null && spin.currency != currency) spin.conflict = true
        else spin.currency = currency
        frame.bet?.let { spin.bets.add(it.stripTrailingZeros()) }
    }

    private fun persistFinance(spin: FinanceSpin) {
        if (spin.id <= 0L || spin.conflict || spin.bets.size != 1 || spin.persisted || spin.after == null) return
        val bet = spin.bets.single()
        val before = spin.before?.balance
        val after = spin.after?.balance
        val observedWin = spin.after?.win
        val win = if (before != null && after != null && observedWin != null &&
            before.subtract(bet).add(observedWin).compareTo(after) == 0) observedWin else null
        try {
            val updated = storage?.updateSpinFinance(
                sessionId = sessionId,
                spinId = spin.id,
                bet = bet,
                win = win,
                balanceBefore = before,
                balanceAfter = after,
                currency = spin.currency
            ) ?: false
            if (updated) spin.persisted = true
            if (updated) writeLog("DATABASE_FINANCE | SPIN_ID=${spin.id} | BET=$bet | BEFORE=$before | AFTER=$after")
        } catch (e: Exception) {
            registerStorageError(e)
        }
    }

    private var spinActive = false
    private var armed = false

    private var gameState = "НЕ ОПРЕДЕЛЕНО"
    private var candidateState = "НЕ ОПРЕДЕЛЕНО"

    private var stableFrames = 0
    private var redPercent = 0
    private var whitePercent = 0

    private var lastEvent = "Запуск захвата"
    private var lastError = ""

    private val regionX = 0.50f
    private val regionY = 0.656f
    private val regionRadius = 0.065f

    private val redThreshold = 12
    private val whiteThreshold = 15

    private val livePrefs by lazy {
        getSharedPreferences("olympus_live", MODE_PRIVATE)
    }

    private val autoPrefs by lazy {
        getSharedPreferences("olympus_auto", MODE_PRIVATE)
    }

    private val logFile: File
        get() = File(filesDir, "capture_log.txt")

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()

        workerThread = HandlerThread("OlympusAnalysis")
        workerThread.start()
        worker = Handler(workerThread.looper)

        ocrThread = HandlerThread(
            "OlympusOCR",
            android.os.Process.THREAD_PRIORITY_BACKGROUND
        )

        ocrThread.start()
        ocrWorker = Handler(ocrThread.looper)

        val channel = NotificationChannel(
            "screen_capture",
            "Olympus Tracker",
            NotificationManager.IMPORTANCE_LOW
        )

        getSystemService(
            NotificationManager::class.java
        ).createNotificationChannel(channel)
    }

    @Synchronized
    private fun writeLog(message: String) {
        try {
            val time = SimpleDateFormat(
                "dd.MM.yyyy HH:mm:ss.SSS",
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

            logFile.appendText("$time | $message\n")

        } catch (e: Exception) {
            android.util.Log.e(
                "OlympusCapture",
                "Log error",
                e
            )
        }
    }

    private fun registerStorageError(e: Exception) {
        storageErrors++

        writeLog(
            "DATABASE_ERROR | " +
                (e.message ?: e.javaClass.simpleName)
        )

        android.util.Log.e(
            "OlympusStorage",
            "Database error",
            e
        )
    }

    private fun startStoredSession() {
        try {
            val database = SessionStorage(this)
            storage = database
            sessionId = database.startSession("unknown")

            writeLog(
                "DATABASE_SESSION_START | ID=$sessionId"
            )

        } catch (e: Exception) {
            sessionId = 0L
            registerStorageError(e)
        }
    }

    private fun saveSpinToDatabase(
        duration: Long,
        endedAt: Long
    ) {
        try {
            val database = storage
                ?: throw IllegalStateException(
                    "База данных недоступна"
                )

            check(sessionId > 0L) {
                "Сессия не создана"
            }

            val spinId = database.saveSpin(
                sessionId,
                spinCount,
                duration,
                endedAt
            )

            savedSpins++
            activeFinance?.let {
                it.id = spinId
                it.end = SystemClock.elapsedRealtime()
                persistFinance(it)
            }

            writeLog(
                "DATABASE_SPIN | " +
                    "SESSION_ID=$sessionId | " +
                    "SPIN_ID=$spinId | " +
                    "NUMBER=$spinCount"
            )

        } catch (e: Exception) {
            registerStorageError(e)
        }
    }

    private fun finishStoredSession() {
        try {
            if (sessionId > 0L) {
                storage?.finishSession(sessionId)

                writeLog(
                    "DATABASE_SESSION_END | " +
                        "ID=$sessionId | " +
                        "DETECTED=$spinCount | " +
                        "SAVED=$savedSpins"
                )
            }

        } catch (e: Exception) {
            registerStorageError(e)

        } finally {
            try {
                storage?.close()

            } catch (e: Exception) {
                registerStorageError(e)
            }

            storage = null
        }
    }

    private fun registerOcrError(message: String) {
        ocrErrors++
        ocrStatus = "Ошибка"
        writeLog("OCR_ERROR | $message")
    }

    // Быстрое копирование изображения для OCR.

    private fun createOcrBitmap(image: Image): Bitmap {

        val plane = image.planes[0]
        val buffer = plane.buffer.duplicate()

        val width = image.width
        val height = image.height

        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride

        if (
            pixelStride != 4 ||
            rowStride < width * 4 ||
            rowStride % 4 != 0
        ) {
            return createOcrBitmapFallback(image)
        }

        val paddedWidth = rowStride / pixelStride

        val bitmap = Bitmap.createBitmap(
            paddedWidth,
            height,
            Bitmap.Config.ARGB_8888
        )

        try {
            buffer.rewind()

            val requiredBytes = bitmap.byteCount

            if (buffer.remaining() >= requiredBytes) {
                bitmap.copyPixelsFromBuffer(buffer)

            } else {
                val minimumBytes =
                    (height - 1) * rowStride + width * 4

                if (buffer.remaining() < minimumBytes) {
                    bitmap.recycle()
                    return createOcrBitmapFallback(image)
                }

                val packed = ByteBuffer.allocate(
                    requiredBytes
                )

                packed.put(buffer)
                packed.rewind()

                bitmap.copyPixelsFromBuffer(packed)
            }

            bitmap.setHasAlpha(false)

            if (paddedWidth == width) {
                return bitmap
            }

            val cropped = Bitmap.createBitmap(
                bitmap,
                0,
                0,
                width,
                height
            )

            if (cropped !== bitmap) {
                bitmap.recycle()
            }

            return cropped

        } catch (e: Exception) {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }

            return createOcrBitmapFallback(image)
        }
    }

    private fun createOcrBitmapFallback(
        image: Image
    ): Bitmap {

        val plane = image.planes[0]
        val buffer = plane.buffer

        val width = image.width
        val height = image.height

        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride

        val pixels = IntArray(width * height)

        for (y in 0 until height) {
            val rowOffset = y * rowStride

            for (x in 0 until width) {
                val offset =
                    rowOffset + x * pixelStride

                if (offset + 2 < buffer.limit()) {
                    val r =
                        buffer.get(offset).toInt() and 255

                    val g =
                        buffer.get(offset + 1).toInt() and 255

                    val b =
                        buffer.get(offset + 2).toInt() and 255

                    pixels[y * width + x] =
                        Color.rgb(r, g, b)

                } else {
                    pixels[y * width + x] = Color.BLACK
                }
            }
        }

        return Bitmap.createBitmap(
            pixels,
            width,
            height,
            Bitmap.Config.ARGB_8888
        )
    }

    private fun scheduleOcr(
        image: Image,
        now: Long
    ) {
        if (stopping) return

        if (now - lastOcr < ocrInterval) {
            return
        }

        if (!ocrBusy.compareAndSet(false, true)) {
            return
        }

        lastOcr = now

        val bitmap: Bitmap

        try {
            bitmap = createOcrBitmap(image)

        } catch (e: Exception) {
            registerOcrError(
                e.message ?: "Bitmap error"
            )

            ocrBusy.set(false)
            return
        }

        val timestamp = System.currentTimeMillis()
        val captured = now
        val capturedIdle = !spinActive && gameState == "ОЖИДАНИЕ"
        val capturedActive = spinActive && gameState == "ВРАЩЕНИЕ"
        val capturedNumber = if (capturedActive) spinCount + 1 else spinCount

        val accepted = ocrWorker.post {
            try {
                if (!stopping) {
                    ocrStatus = "Распознавание"

                    val started =
                        SystemClock.elapsedRealtime()

                    val engine = ocrEngine
                        ?: OcrEngine(
                            applicationContext
                        ).also {
                            ocrEngine = it
                            writeLog("OCR_ENGINE_CREATED")
                        }

                    val result = engine.recognize(
                        bitmap,
                        timestamp
                    )

                    ocrDuration =
                        SystemClock.elapsedRealtime() -
                            started

                    if (result != null) {
                        ocrProcessed++
                        if (capturedIdle || capturedActive) {
                            worker.post {
                                if (!stopping) acceptFinance(result, captured, capturedIdle, capturedNumber)
                            }
                        }

                        val text = result.rawText
                            .toString()
                            .replace("\r", " ")
                            .replace("\n", " | ")
                            .take(2000)

                        ocrText = text

                        ocrStatus =
                            if (text.isBlank()) {
                                "Нет текста"
                            } else {
                                "Работает"
                            }

                        if (!stopping) {
                            writeLog(
                                "OCR_RESULT | " +
                                    "FRAME=$ocrProcessed | " +
                                    "TIME=${ocrDuration}ms | " +
                                    "TEXT=$text"
                            )

                            writeLog(
                                "OCR_PARSED | " +
                                    result.toString()
                                        .replace("\n", " ")
                                        .take(2000)
                            )
                        }

                    } else {
                        registerOcrError(
                            "Результат отсутствует"
                        )
                    }
                }

            } catch (e: Exception) {
                registerOcrError(
                    e.message ?: e.javaClass.simpleName
                )

            } catch (e: LinkageError) {
                registerOcrError(
                    e.message ?: e.javaClass.simpleName
                )

            } finally {
                bitmap.recycle()
                ocrBusy.set(false)
            }
        }

        if (!accepted) {
            bitmap.recycle()
            ocrBusy.set(false)
        }
    }

    private fun publishLiveData(
        force: Boolean = false
    ) {
        val now = SystemClock.elapsedRealtime()

        if (!force && now - lastPublish < 500L) {
            return
        }

        lastPublish = now

        livePrefs.edit()
            .putLong(
                "revision",
                SystemClock.elapsedRealtimeNanos()
            )
            .putLong("updatedAt", now)
            .putString("state", gameState)
            .putLong("frames", frameCount)
            .putLong("analysis", analysisCount)
            .putLong("errors", errorCount)
            .putLong("spins", spinCount)
            .putLong("totalSpins", totalSpins)
            .putInt("red", redPercent)
            .putInt("white", whitePercent)
            .putLong("sessionId", sessionId)
            .putLong("savedSpins", savedSpins)
            .putLong("storageErrors", storageErrors)
            .putLong("ocrProcessed", ocrProcessed)
            .putLong("ocrErrors", ocrErrors)
            .putLong("ocrDuration", ocrDuration)
            .putString("ocrStatus", ocrStatus)
            .putString("ocrText", ocrText)
            .putLong("bonuses", 0L)
            .putInt("freeSpins", 0)
            .putInt("extraSpins", 0)
            .putBoolean("bonusActive", false)
            .putString("lastEvent", lastEvent)
            .putBoolean("running", !stopping)
            .apply()

        sendBroadcast(
            Intent("com.olympus.tracker.DIAGNOSTICS")
                .setPackage(packageName)
                .putExtra("state", gameState)
                .putExtra("frames", frameCount)
                .putExtra("analysis", analysisCount)
                .putExtra("errors", errorCount)
                .putExtra("spins", spinCount)
                .putExtra("totalSpins", totalSpins)
                .putExtra("red", redPercent)
                .putExtra("white", whitePercent)
                .putExtra("sessionId", sessionId)
                .putExtra("savedSpins", savedSpins)
                .putExtra("storageErrors", storageErrors)
                .putExtra("ocrProcessed", ocrProcessed)
                .putExtra("ocrErrors", ocrErrors)
                .putExtra("ocrDuration", ocrDuration)
                .putExtra("ocrStatus", ocrStatus)
                .putExtra("bonuses", 0L)
                .putExtra("freeSpins", 0)
                .putExtra("extraSpins", 0)
                .putExtra("bonusActive", false)
        )
    }

    private fun saveDetectedSpin(duration: Long) {
        spinCount++
        totalSpins++

        val endedAt = System.currentTimeMillis()

        autoPrefs.edit()
            .putLong("totalSpins", totalSpins)
            .putLong("lastSpinTime", endedAt)
            .putLong("lastSpinDuration", duration)
            .apply()

        saveSpinToDatabase(duration, endedAt)

        lastEvent = "Спин №$spinCount завершён"

        writeLog(
            "SPIN_END | " +
                "SESSION=$spinCount | " +
                "TOTAL=$totalSpins | " +
                "DURATION=${duration}ms"
        )

        publishLiveData(true)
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

        val centerX = (width * regionX).toInt()
        val centerY = (height * regionY).toInt()

        val radius = (width * regionRadius)
            .toInt()
            .coerceAtLeast(1)

        val cropRadius = radius * 2

        val left =
            (centerX - cropRadius).coerceAtLeast(0)

        val top =
            (centerY - cropRadius).coerceAtLeast(0)

        val right =
            (centerX + cropRadius).coerceAtMost(width)

        val bottom =
            (centerY + cropRadius).coerceAtMost(height)

        val cropWidth =
            (right - left).coerceAtLeast(1)

        val cropHeight =
            (bottom - top).coerceAtLeast(1)

        val size = 320
        val pixels = IntArray(size * size)

        for (y in 0 until size) {
            val sourceY =
                top + y * cropHeight / size

            for (x in 0 until size) {
                val sourceX =
                    left + x * cropWidth / size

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

                    pixels[y * size + x] =
                        Color.rgb(r, g, b)

                } else {
                    pixels[y * size + x] = Color.BLACK
                }
            }
        }

        val bitmap = Bitmap.createBitmap(
            size,
            size,
            Bitmap.Config.ARGB_8888
        )

        bitmap.setPixels(
            pixels,
            0,
            size,
            0,
            0,
            size,
            size
        )

        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        val cx =
            (centerX - left).toFloat() /
                cropWidth * size

        val cy =
            (centerY - top).toFloat() /
                cropHeight * size

        val rx =
            radius.toFloat() / cropWidth * size

        val ry =
            radius.toFloat() / cropHeight * size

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
            size.toFloat(),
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
        if (
            spinActive &&
            now - spinStartedAt > 120000L
        ) {
            spinActive = false
            armed = false
            lastEvent = "Вращение сброшено"
            writeLog("SPIN_TIMEOUT")
            activeFinance?.let { financeSpins.remove(it) }
            activeFinance = null
        }

        if (detected == candidateState) {
            stableFrames =
                (stableFrames + 1).coerceAtMost(10)

        } else {
            candidateState = detected
            stableFrames = 1
        }

        val requiredFrames = 2

        if (stableFrames < requiredFrames) {
            return
        }

        if (gameState != detected) {
            gameState = detected

            writeLog(
                "STATE=$gameState | " +
                    "R=$redPercent | " +
                    "W=$whitePercent"
            )
        }

        when (detected) {
            "ОЖИДАНИЕ" -> {
                if (spinActive) {
                    val duration =
                        now - spinStartedAt

                    spinActive = false

                    if (duration in 300L..120000L) {
                        saveDetectedSpin(duration)

                    } else {
                        activeFinance?.let { financeSpins.remove(it) }
                        activeFinance = null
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
                    val finance = FinanceSpin(spinCount + 1, now)
                    // A previous idle snapshot is accepted only through
                    // its recorded spin number in acceptFinance.
                    val previous = idleFinance
                    if (previous != null && idleFinanceNumber == spinCount && System.currentTimeMillis() - previous.timestamp in 0L..2500L) {
                        finance.before = previous
                        mergeFinance(finance, previous)
                    }
                    idleFinance = null
                    activeFinance = finance
                    financeSpins.add(finance)
                    if (financeSpins.size > 32) financeSpins.removeAt(0)

                    lastEvent = "Начало вращения"

                    writeLog(
                        "SPIN_START | " +
                            "R=$redPercent | " +
                            "W=$whitePercent"
                    )
                }
            }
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

        val centerX = (width * regionX).toInt()
        val centerY = (height * regionY).toInt()

        val radius = (width * regionRadius)
            .toInt()
            .coerceAtLeast(1)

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

        writeLog("ERROR | $lastError")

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

                if (frameCount == 1L) {
                    writeLog(
                        "FIRST_FRAME | " +
                            "WIDTH=${image.width} | " +
                            "HEIGHT=${image.height}"
                    )

                    lastEvent = "Первый кадр получен"
                    publishLiveData(true)
                }

                val now =
                    SystemClock.elapsedRealtime()

                if (now - lastAnalysis >= 50L) {
                    lastAnalysis = now

                    try {
                        analyzeButton(image, now)

                    } catch (e: Exception) {
                        registerError(e)

                        // Не сбрасываем активный спин
                        // из-за временной ошибки одного кадра.
                        gameState = "ОШИБКА АНАЛИЗА"
                        stableFrames = 0
                        candidateState = "НЕ ОПРЕДЕЛЕНО"
                    }

                    publishLiveData()
                }

                if (now - lastUpdate >= 1000L) {
                    lastUpdate = now

                    val preview =
                        createRegionPreview(image)

                    val message =
                        "OCR: $ocrProcessed | " +
                            "OCR ошибок: $ocrErrors | " +
                            "${ocrDuration}ms | " +
                            "Кадры: $frameCount | " +
                            "Анализ: $analysisCount | " +
                            "R: $redPercent% | " +
                            "W: $whitePercent% | " +
                            "Ошибки: $errorCount | " +
                            "БД: $savedSpins/$spinCount | " +
                            "Ошибки БД: $storageErrors | " +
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

                scheduleOcr(image, now)
            }

        } catch (e: Exception) {
            if (!stopping) {
                registerError(e)

                // Ошибка кадра не должна завершать спин.
                gameState = "ОШИБКА КАДРА"
                stableFrames = 0
                candidateState = "НЕ ОПРЕДЕЛЕНО"

                publishLiveData(true)
            }
        }
    }

    private val firstFrameCheck = Runnable {
        if (!stopping && frameCount == 0L) {
            lastEvent = "Первый кадр не получен"

            writeLog(
                "NO_FRAMES | " +
                    "DISPLAY_CREATED=${display != null} | " +
                    "READER_CREATED=${reader != null}"
            )

            publishLiveData(true)

            getSystemService(
                NotificationManager::class.java
            ).notify(
                1001,
                createNotification(
                    "Нет входящих кадров. " +
                        "Проверь журнал диагностики."
                )
            )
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
            writeLog("CAPTURE_PERMISSION_MISSING")
            stopSelf()
            return START_NOT_STICKY
        }

        frameCount = 0L
        analysisCount = 0L
        errorCount = 0L
        spinCount = 0L

        sessionId = 0L
        savedSpins = 0L
        storageErrors = 0L

        lastOcr = 0L
        ocrProcessed = 0L
        ocrErrors = 0L
        ocrDuration = 0L
        ocrText = ""
        ocrStatus = "Ожидание"

        ocrBusy.set(false)

        totalSpins =
            autoPrefs.getLong("totalSpins", 0L)

        lastUpdate = 0L
        lastAnalysis = 0L
        lastPublish = 0L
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

        writeLog(
            "OCR_DIAGNOSTICS_ENABLED | " +
                "INTERVAL=${ocrInterval}ms"
        )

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
                startForeground(1001, notification)
            }

            writeLog("FOREGROUND_STARTED")

            val manager = getSystemService(
                MediaProjectionManager::class.java
            )

            val activeProjection =
                manager.getMediaProjection(
                    resultCode,
                    data
                ) ?: throw IllegalStateException(
                    "MediaProjection недоступен"
                )

            projection = activeProjection

            writeLog("PROJECTION_CREATED")

            activeProjection.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        writeLog("PROJECTION_STOPPED")
                        stopSelf()
                    }
                },
                mainHandler
            )

            val metrics = resources.displayMetrics

            val width = metrics.widthPixels
            val height = metrics.heightPixels
            val density = metrics.densityDpi

            writeLog(
                "CAPTURE_SIZE | " +
                    "WIDTH=$width | " +
                    "HEIGHT=$height | " +
                    "DPI=$density"
            )

            val activeReader = ImageReader.newInstance(
                width,
                height,
                PixelFormat.RGBA_8888,
                2
            )

            reader = activeReader

            writeLog("IMAGE_READER_CREATED")

            worker.post {
                if (!stopping) {
                    startStoredSession()
                    publishLiveData(true)
                }
            }

            activeReader.setOnImageAvailableListener(
                { source ->
                    processFrame(source)
                },
                worker
            )

            writeLog("IMAGE_LISTENER_REGISTERED")

            display =
                activeProjection.createVirtualDisplay(
                    "OlympusCapture",
                    width,
                    height,
                    density,
                    DisplayManager
                        .VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    activeReader.surface,
                    null,
                    worker
                )

            if (display == null) {
                throw IllegalStateException(
                    "Не удалось создать виртуальный экран"
                )
            }

            writeLog("VIRTUAL_DISPLAY_CREATED")

            worker.postDelayed(
                firstFrameCheck,
                5000L
            )

        } catch (e: Exception) {
            registerError(e)

            gameState = "ОШИБКА ЗАХВАТА"

            publishLiveData(true)
            stopSelf()
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopping = true

        worker.removeCallbacks(firstFrameCheck)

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

            finishStoredSession()

            writeLog(
                "SESSION_END | " +
                    "SPINS=$spinCount | " +
                    "TOTAL=$totalSpins | " +
                    "FRAMES=$frameCount | " +
                    "ERRORS=$errorCount | " +
                    "SAVED=$savedSpins | " +
                    "DATABASE_ERRORS=$storageErrors"
            )

            gameState = "ЗАХВАТ ОСТАНОВЛЕН"

            redPercent = 0
            whitePercent = 0

            publishLiveData(true)

            ocrWorker.post {
                try {
                    ocrEngine?.close()

                } catch (e: Exception) {
                    registerOcrError(
                        e.message ?: "OCR close error"
                    )

                } finally {
                    ocrEngine = null
                    ocrStatus = "Остановлен"

                    ocrBusy.set(false)

                    writeLog(
                        "OCR_SESSION_END | " +
                            "PROCESSED=$ocrProcessed | " +
                            "ERRORS=$ocrErrors"
                    )

                    livePrefs.edit()
                        .putLong(
                            "ocrProcessed",
                            ocrProcessed
                        )
                        .putLong(
                            "ocrErrors",
                            ocrErrors
                        )
                        .putLong(
                            "ocrDuration",
                            ocrDuration
                        )
                        .putString(
                            "ocrStatus",
                            ocrStatus
                        )
                        .putString(
                            "ocrText",
                            ocrText
                        )
                        .apply()

                    ocrThread.quitSafely()
                }
            }

            workerThread.quitSafely()
        }

        stopForeground(STOP_FOREGROUND_REMOVE)

        super.onDestroy()
    }
}
