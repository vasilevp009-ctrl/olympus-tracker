package com.olympus.tracker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File

class OcrEngine(context: Context) : AutoCloseable {

    private val appContext = context.applicationContext
    private val recognizer = GameRecognizer()

    private var tess: TessBaseAPI? = null
    private var initialized = false
    private var closed = false

    private var processedFrames = 0L
    private var failedFrames = 0L
    private var lastDurationMs = 0L
    private var lastError: String? = null

    private var lastGameOcrAt = 0L
    private var cachedGameText: String? = null

    companion object {
        private const val TAG = "OlympusOCR"
        private const val LANGUAGE = "rus+eng"
        private const val SCALE = 4
        private const val GAME_INTERVAL = 1000L

        private val MODELS = listOf(
            "rus.traineddata",
            "eng.traineddata"
        )
    }

    private data class Zone(
        val name: String,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    )

    private val balanceZone = Zone(
        "BALANCE",
        0.02f, 0.765f,
        0.57f, 0.815f
    )

    private val betZone = Zone(
        "BET",
        0.43f, 0.765f,
        0.98f, 0.815f
    )

    private val financeZone = Zone(
        "FINANCE",
        0.02f, 0.765f,
        0.98f, 0.815f
    )

    private val gameZone = Zone(
        "GAME_AREA",
        0.02f, 0.10f,
        0.98f, 0.75f
    )

    private val winZone = Zone(
        "WIN_STATUS",
        0.02f, 0.46f,
        0.98f, 0.54f
    )

    data class Diagnostics(
        val initialized: Boolean,
        val processedFrames: Long,
        val failedFrames: Long,
        val lastDurationMs: Long,
        val lastError: String?
    )

    private val currencyRegex = Regex(
        """(?:BYN|USD|EUR|RUB|KZT|[$€₽₸])""",
        RegexOption.IGNORE_CASE
    )

    private val moneyRegex = Regex(
        """(?:BYN|USD|EUR|RUB|KZT|[$€₽₸])\s*(\d[\d \u00A0\u202F]*[.,]\s*\d{2})""",
        RegexOption.IGNORE_CASE
    )

    @Synchronized
    fun initialize(): Boolean {

        if (closed) return false
        if (initialized) return true

        var api: TessBaseAPI? = null

        return try {

            val root = File(appContext.filesDir, "ocr")
            val tessdata = File(root, "tessdata")

            if (!tessdata.exists()) {
                check(tessdata.mkdirs()) {
                    "Cannot create OCR directory"
                }
            }

            for (model in MODELS) {

                val destination = File(tessdata, model)

                if (!destination.exists() ||
                    destination.length() == 0L
                ) {

                    val temporary = File(
                        tessdata,
                        "$model.tmp"
                    )

                    appContext.assets
                        .open("tessdata/$model")
                        .use { input ->
                            temporary.outputStream().use {
                                output ->
                                input.copyTo(output)
                            }
                        }

                    check(temporary.length() > 0L) {
                        "Empty OCR model: $model"
                    }

                    if (destination.exists()) {
                        destination.delete()
                    }

                    check(temporary.renameTo(destination)) {
                        "Cannot save OCR model: $model"
                    }
                }
            }

            api = TessBaseAPI()

            check(
                api.init(
                    root.absolutePath,
                    LANGUAGE,
                    TessBaseAPI.OEM_LSTM_ONLY
                )
            ) {
                "Tesseract initialization failed"
            }

            api.setPageSegMode(
                TessBaseAPI.PageSegMode.PSM_SINGLE_LINE
            )

            api.setVariable(
                "preserve_interword_spaces",
                "1"
            )

            tess = api
            initialized = true
            lastError = null

            Log.i(TAG, "OCR initialized")

            true

        } catch (error: Exception) {

            try {
                api?.recycle()
            } catch (_: Exception) {
            }

            tess = null
            initialized = false

            lastError = error.message
                ?: error.javaClass.simpleName

            Log.e(TAG, "OCR initialization error", error)

            false

        } catch (error: LinkageError) {

            tess = null
            initialized = false

            lastError = error.message
                ?: error.javaClass.simpleName

            Log.e(TAG, "OCR native library error", error)

            false
        }
    }

    private fun getZoneRect(
        bitmap: Bitmap,
        zone: Zone
    ): Rect {

        val width = bitmap.width
        val height = bitmap.height

        val left = (width * zone.left)
            .toInt().coerceIn(0, width - 1)

        val top = (height * zone.top)
            .toInt().coerceIn(0, height - 1)

        val right = (width * zone.right)
            .toInt().coerceIn(left + 1, width)

        val bottom = (height * zone.bottom)
            .toInt().coerceIn(top + 1, height)

        return Rect(left, top, right, bottom)
    }

    private fun prepareContrast(source: Bitmap): Bitmap {

        val width = source.width
        val height = source.height

        val pixels = IntArray(width * height)

        source.getPixels(
            pixels, 0, width,
            0, 0, width, height
        )

        val histogram = IntArray(256)

        for (i in pixels.indices) {

            val color = pixels[i]

            val gray = (
                Color.red(color) * 299 +
                Color.green(color) * 587 +
                Color.blue(color) * 114
            ) / 1000

            pixels[i] = gray
            histogram[gray]++
        }

        val cutoff = (pixels.size * 0.02).toInt()

        var low = 0
        var high = 255
        var count = 0

        for (i in 0..255) {
            count += histogram[i]
            if (count > cutoff) {
                low = i
                break
            }
        }

        count = 0

        for (i in 255 downTo 0) {
            count += histogram[i]
            if (count > cutoff) {
                high = i
                break
            }
        }

        val range = (high - low).coerceAtLeast(32)

        var darkPixels = 0

        for (gray in pixels) {
            if (gray < 128) darkPixels++
        }

        val invert = darkPixels > pixels.size / 2

        for (i in pixels.indices) {

            var gray = (
                (pixels[i] - low) * 255 / range
            ).coerceIn(0, 255)

            if (invert) {
                gray = 255 - gray
            }

            pixels[i] = Color.rgb(gray, gray, gray)
        }

        return Bitmap.createBitmap(
            pixels,
            width,
            height,
            Bitmap.Config.ARGB_8888
        )
    }

    private fun normalizeText(text: String): String {

        return text
            .replace('\u00A0', ' ')
            .replace('\u202F', ' ')
            .replace(Regex("""[ \t]+"""), " ")
            .trim()
    }

    private fun recognizeZone(
        api: TessBaseAPI,
        bitmap: Bitmap,
        zone: Zone,
        scale: Int = SCALE,
        contrast: Boolean = true,
        pageMode: Int =
            TessBaseAPI.PageSegMode.PSM_SINGLE_LINE
    ): GameRecognizer.TextBlock? {

        val bounds = getZoneRect(bitmap, zone)

        var crop: Bitmap? = null
        var enlarged: Bitmap? = null
        var prepared: Bitmap? = null

        return try {

            crop = Bitmap.createBitmap(
                bitmap,
                bounds.left,
                bounds.top,
                bounds.width(),
                bounds.height()
            )

            enlarged = Bitmap.createScaledBitmap(
                crop!!,
                crop!!.width * scale,
                crop!!.height * scale,
                true
            )

            val image = if (contrast) {

                prepareContrast(enlarged!!).also {
                    prepared = it
                }

            } else {

                enlarged!!
            }

            api.setPageSegMode(pageMode)
            api.setImage(image)

            val text = normalizeText(
                api.getUTF8Text() ?: ""
            )

            Log.d(TAG, "${zone.name}: $text")

            if (text.isBlank()) {
                null
            } else {
                GameRecognizer.TextBlock(
                    text,
                    Rect(bounds)
                )
            }

        } finally {

            try {
                api.clear()
            } catch (_: Exception) {
            }

            prepared?.let {
                if (!it.isRecycled) it.recycle()
            }

            enlarged?.let {
                if (it !== prepared && !it.isRecycled) {
                    it.recycle()
                }
            }

            crop?.let {
                if (!it.isRecycled) it.recycle()
            }
        }
    }

    private fun readFinanceValue(
        api: TessBaseAPI,
        bitmap: Bitmap,
        zone: Zone
    ): String? {

        val modes = listOf(
            TessBaseAPI.PageSegMode.PSM_SINGLE_LINE,
            TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK
        )

        for (mode in modes) {

            val block = recognizeZone(
                api = api,
                bitmap = bitmap,
                zone = zone,
                scale = 5,
                contrast = true,
                pageMode = mode
            ) ?: continue

            val text = normalizeText(block.text)

            val currencyCount =
                currencyRegex.findAll(text).count()

            val matches = moneyRegex.findAll(text).toList()

            if (currencyCount == 1 && matches.size == 1) {

                val amount = matches.first().groupValues[1]
                    .replace(" ", "")
                    .replace(",", ".")
                    .replace(Regex("""\s+"""), "")

                if (amount.matches(Regex("""\d+\.\d{2}"""))) {

                    val currency = currencyRegex
                        .find(text)?.value ?: continue

                    return "$currency $amount"
                }
            }
        }

        return null
    }

    private fun recognizeFinance(
        api: TessBaseAPI,
        bitmap: Bitmap,
        timestamp: Long
    ): List<GameRecognizer.TextBlock> {

        val balance = readFinanceValue(
            api,
            bitmap,
            balanceZone
        )

        val bet = readFinanceValue(
            api,
            bitmap,
            betZone
        )

        if (balance != null && bet != null) {

            val candidates = listOf(
                GameRecognizer.TextBlock(
                    "КРЕДИТ $balance",
                    getZoneRect(bitmap, balanceZone)
                ),
                GameRecognizer.TextBlock(
                    "СТАВКА $bet",
                    getZoneRect(bitmap, betZone)
                )
            )

            val checked = recognizer.recognize(
                candidates,
                timestamp
            )

            if (
                checked.balance != null &&
                checked.bet != null &&
                checked.currency != null
            ) {

                Log.i(
                    TAG,
                    "Regional finance accepted: " +
                        "balance=${checked.balance}, " +
                        "bet=${checked.bet}"
                )

                return candidates
            }
        }

        val original = recognizeZone(
            api,
            bitmap,
            financeZone,
            scale = 5,
            contrast = true
        )

        return listOfNotNull(original)
    }

    @Synchronized
    fun recognize(
        bitmap: Bitmap,
        timestamp: Long = System.currentTimeMillis()
    ): GameRecognizer.GameFrame? {

        if (
            closed ||
            bitmap.isRecycled ||
            bitmap.width < 2 ||
            bitmap.height < 2
        ) {
            return null
        }

        if (!initialized && !initialize()) {
            failedFrames++
            return null
        }

        val api = tess ?: return null

        val startedAt = SystemClock.elapsedRealtime()

        return try {

            val blocks = mutableListOf<
                GameRecognizer.TextBlock
            >()

            blocks.addAll(
                recognizeFinance(
                    api,
                    bitmap,
                    timestamp
                )
            )

            val now = SystemClock.elapsedRealtime()

            if (
                lastGameOcrAt == 0L ||
                now - lastGameOcrAt >= GAME_INTERVAL
            ) {

                val gameBlock = recognizeZone(
                    api,
                    bitmap,
                    gameZone,
                    scale = 2,
                    contrast = true,
                    pageMode =
                        TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT
                )

                cachedGameText = gameBlock?.text
                lastGameOcrAt = now
            }

            cachedGameText?.let {

                blocks.add(
                    GameRecognizer.TextBlock(
                        it,
                        getZoneRect(bitmap, gameZone)
                    )
                )
            }

            val winBlock = recognizeZone(
                api,
                bitmap,
                winZone,
                scale = 4,
                contrast = true,
                pageMode =
                    TessBaseAPI.PageSegMode.PSM_SINGLE_LINE
            )

            if (winBlock != null) {
                blocks.add(winBlock)
            }

            val result = recognizer.recognize(
                blocks,
                timestamp
            )

            processedFrames++
            lastError = null

            Log.d(
                TAG,
                "OCR_PARSED | $result"
            )

            result

        } catch (error: Exception) {

            failedFrames++

            lastError = error.message
                ?: error.javaClass.simpleName

            Log.e(TAG, "OCR recognition error", error)

            null

        } finally {

            try {
                api.clear()
            } catch (_: Exception) {
            }

            lastDurationMs =
                SystemClock.elapsedRealtime() - startedAt
        }
    }

    @Synchronized
    fun getDiagnostics(): Diagnostics {

        return Diagnostics(
            initialized,
            processedFrames,
            failedFrames,
            lastDurationMs,
            lastError
        )
    }

    @Synchronized
    override fun close() {

        if (closed) return

        closed = true

        try {
            tess?.recycle()
        } catch (error: Exception) {
            Log.e(TAG, "OCR release error", error)
        } finally {
            tess = null
            initialized = false
            lastGameOcrAt = 0L
            cachedGameText = null
        }
    }
}
