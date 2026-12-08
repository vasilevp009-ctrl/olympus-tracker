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

    companion object {

        private const val TAG = "OlympusOCR"
        private const val LANGUAGE = "rus+eng"

        private const val SCALE = 3
        private const val GAME_INTERVAL = 2000L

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
        """(?:BYN|USD|EUR|RUB|KZT|[$€₽₸])\s*(\d[\d \u00A0\u202F]*[.,]\s*\d{2})(?!\d|[.,]\d)""",
        RegexOption.IGNORE_CASE
    )

    @Synchronized
    fun initialize(): Boolean {

        if (closed) return false
        if (initialized) return true

        var api: TessBaseAPI? = null

        return try {

            val root = File(
                appContext.filesDir,
                "ocr"
            )

            val tessdata = File(
                root,
                "tessdata"
            )

            if (!tessdata.exists()) {

                check(tessdata.mkdirs()) {
                    "Cannot create OCR directory"
                }
            }

            for (model in MODELS) {

                val destination = File(
                    tessdata,
                    model
                )

                if (
                    !destination.exists() ||
                    destination.length() == 0L
                ) {

                    val temporary = File(
                        tessdata,
                        "$model.tmp"
                    )

                    appContext.assets
                        .open("tessdata/$model")
                        .use { input ->

                            temporary.outputStream()
                                .use { output ->

                                    input.copyTo(output)
                                }
                        }

                    check(
                        temporary.length() > 0L
                    ) {
                        "Empty OCR model: $model"
                    }

                    if (destination.exists()) {

                        destination.delete()
                    }

                    check(
                        temporary.renameTo(destination)
                    ) {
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

            Log.i(
                TAG,
                "Optimized OCR initialized"
            )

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

            Log.e(
                TAG,
                "OCR initialization error",
                error
            )

            false

        } catch (error: LinkageError) {

            tess = null
            initialized = false

            lastError = error.message
                ?: error.javaClass.simpleName

            Log.e(
                TAG,
                "OCR native library error",
                error
            )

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
            .toInt()
            .coerceIn(0, width - 1)

        val top = (height * zone.top)
            .toInt()
            .coerceIn(0, height - 1)

        val right = (width * zone.right)
            .toInt()
            .coerceIn(left + 1, width)

        val bottom = (height * zone.bottom)
            .toInt()
            .coerceIn(top + 1, height)

        return Rect(
            left,
            top,
            right,
            bottom
        )
    }

    private fun normalizeText(
        text: String
    ): String {

        return text
            .replace('\u00A0', ' ')
            .replace('\u202F', ' ')
            .replace(
                Regex("""[ \t]+"""),
                " "
            )
            .trim()
    }

    private fun prepareContrast(
        source: Bitmap
    ): Bitmap {

        val width = source.width
        val height = source.height

        val pixels = IntArray(
            width * height
        )

        source.getPixels(
            pixels,
            0,
            width,
            0,
            0,
            width,
            height
        )

        val histogram = IntArray(256)

        var darkPixels = 0

        for (i in pixels.indices) {

            val color = pixels[i]

            val gray = (
                Color.red(color) * 299 +
                Color.green(color) * 587 +
                Color.blue(color) * 114
            ) / 1000

            pixels[i] = gray

            histogram[gray]++

            if (gray < 128) {
                darkPixels++
            }
        }

        val cutoff = (
            pixels.size * 0.02
        ).toInt()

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

        val range = (
            high - low
        ).coerceAtLeast(32)

        val invert =
            darkPixels > pixels.size / 2

        for (i in pixels.indices) {

            var gray = (
                (pixels[i] - low) *
                    255 / range
            ).coerceIn(0, 255)

            if (invert) {

                gray = 255 - gray
            }

            pixels[i] = Color.rgb(
                gray,
                gray,
                gray
            )
        }

        return Bitmap.createBitmap(
            pixels,
            width,
            height,
            Bitmap.Config.ARGB_8888
        )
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

        val bounds = getZoneRect(
            bitmap,
            zone
        )

        var cropped: Bitmap? = null
        var prepared: Bitmap? = null
        var enlarged: Bitmap? = null

        val startedAt =
            SystemClock.elapsedRealtime()

        return try {

            val crop = Bitmap.createBitmap(
                bitmap,
                bounds.left,
                bounds.top,
                bounds.width(),
                bounds.height()
            )

            cropped = crop

            // Контраст обрабатывается до увеличения,
            // чтобы уменьшить количество операций.

            val source = if (contrast) {

                prepareContrast(crop).also {

                    prepared = it
                }

            } else {

                crop
            }

            val scaled = if (scale > 1) {

                Bitmap.createScaledBitmap(
                    source,
                    source.width * scale,
                    source.height * scale,
                    true
                )

            } else {

                source
            }

            enlarged = scaled

            api.setPageSegMode(pageMode)

            api.setImage(scaled)

            val text = normalizeText(
                api.getUTF8Text() ?: ""
            )

            val duration =
                SystemClock.elapsedRealtime() -
                    startedAt

            Log.d(
                TAG,
                "ZONE=${zone.name} | " +
                    "TIME=${duration}ms | " +
                    "TEXT=$text"
            )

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

            enlarged?.let {

                if (
                    it !== prepared &&
                    it !== cropped &&
                    it !== bitmap &&
                    !it.isRecycled
                ) {

                    it.recycle()
                }
            }

            prepared?.let {

                if (
                    it !== cropped &&
                    it !== bitmap &&
                    !it.isRecycled
                ) {

                    it.recycle()
                }
            }

            cropped?.let {

                if (
                    it !== bitmap &&
                    !it.isRecycled
                ) {

                    it.recycle()
                }
            }
        }
    }

    private fun extractSingleMoney(
        text: String
    ): String? {

        val normalized = normalizeText(
            text
        )

        val currencyCount =
            currencyRegex
                .findAll(normalized)
                .count()

        val matches =
            moneyRegex
                .findAll(normalized)
                .toList()

        if (
            currencyCount != 1 ||
            matches.size != 1
        ) {

            return null
        }

        val amount = matches.first()
            .groupValues[1]
            .replace(" ", "")
            .replace(",", ".")
            .replace(
                Regex("""\s+"""),
                ""
            )

        if (
            !amount.matches(
                Regex("""\d+\.\d{2}""")
            )
        ) {

            return null
        }

        val currency =
            currencyRegex
                .find(normalized)
                ?.value
                ?: return null

        return "$currency $amount"
    }

    private fun readFinanceValue(
        api: TessBaseAPI,
        bitmap: Bitmap,
        zone: Zone
    ): String? {

        // Один проход вместо двух.

        val block = recognizeZone(
            api = api,
            bitmap = bitmap,
            zone = zone,
            scale = 3,
            contrast = true,
            pageMode =
                TessBaseAPI.PageSegMode.PSM_SINGLE_LINE
        ) ?: return null

        return extractSingleMoney(
            block.text
        )
    }

    private fun recognizeFinance(
        api: TessBaseAPI,
        bitmap: Bitmap,
        timestamp: Long
    ): List<GameRecognizer.TextBlock> {

        // Сначала проверяем всю финансовую строку.

        val original = recognizeZone(
            api = api,
            bitmap = bitmap,
            zone = financeZone,
            scale = 3,
            contrast = true
        )

        val originalBlocks =
            listOfNotNull(original)

        val originalResult =
            recognizer.recognize(
                originalBlocks,
                timestamp
            )

        if (
            originalResult.balance != null &&
            originalResult.bet != null &&
            originalResult.currency != null
        ) {

            Log.d(
                TAG,
                "FINANCE_FAST_PATH"
            )

            return originalBlocks
        }

        // Дополнительные области проверяем
        // только при неполном результате.

        val balance = if (
            originalResult.balance != null &&
            originalResult.currency != null
        ) {

            "${originalResult.currency} " +
                originalResult.balance.toPlainString()

        } else {

            readFinanceValue(
                api,
                bitmap,
                balanceZone
            )
        }

        val bet = if (
            originalResult.bet != null &&
            originalResult.currency != null
        ) {

            "${originalResult.currency} " +
                originalResult.bet.toPlainString()

        } else {

            readFinanceValue(
                api,
                bitmap,
                betZone
            )
        }

        if (
            balance != null &&
            bet != null
        ) {

            val candidates = listOf(

                GameRecognizer.TextBlock(
                    "КРЕДИТ $balance",
                    getZoneRect(
                        bitmap,
                        balanceZone
                    )
                ),

                GameRecognizer.TextBlock(
                    "СТАВКА $bet",
                    getZoneRect(
                        bitmap,
                        betZone
                    )
                )
            )

            val checked =
                recognizer.recognize(
                    candidates,
                    timestamp
                )

            val balanceAgrees =
                originalResult.balance == null ||
                    checked.balance?.compareTo(
                        originalResult.balance
                    ) == 0

            val betAgrees =
                originalResult.bet == null ||
                    checked.bet?.compareTo(
                        originalResult.bet
                    ) == 0

            val currencyAgrees =
                originalResult.currency == null ||
                    originalResult.currency ==
                        checked.currency

            if (
                checked.balance != null &&
                checked.bet != null &&
                checked.currency != null &&
                balanceAgrees &&
                betAgrees &&
                currencyAgrees
            ) {

                Log.d(
                    TAG,
                    "FINANCE_REGIONAL_PATH"
                )

                return candidates
            }
        }

        return originalBlocks
    }

    @Synchronized
    fun recognize(
        bitmap: Bitmap,
        timestamp: Long =
            System.currentTimeMillis()
    ): GameRecognizer.GameFrame? {

        if (
            closed ||
            bitmap.isRecycled ||
            bitmap.width < 2 ||
            bitmap.height < 2
        ) {

            return null
        }

        if (
            !initialized &&
            !initialize()
        ) {

            failedFrames++

            return null
        }

        val api = tess ?: return null

        val startedAt =
            SystemClock.elapsedRealtime()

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

            // Строка результата проверяется
            // на каждом обработанном кадре.

            val winBlock = recognizeZone(
                api = api,
                bitmap = bitmap,
                zone = winZone,
                scale = 3,
                contrast = true,
                pageMode =
                    TessBaseAPI.PageSegMode.PSM_SINGLE_LINE
            )

            if (winBlock != null) {

                blocks.add(winBlock)
            }

            val now =
                SystemClock.elapsedRealtime()

            // Большая игровая область
            // проверяется не чаще раза в 2 секунды.

            if (
                lastGameOcrAt == 0L ||
                now - lastGameOcrAt >= GAME_INTERVAL
            ) {

                val gameBlock = recognizeZone(
                    api = api,
                    bitmap = bitmap,
                    zone = gameZone,
                    scale = 1,
                    contrast = true,
                    pageMode =
                        TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT
                )

                lastGameOcrAt =
                    SystemClock.elapsedRealtime()

                if (gameBlock != null) {

                    blocks.add(gameBlock)
                }
            }

            // В распознавание передаются
            // только данные текущего кадра.

            val result =
                recognizer.recognize(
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

            Log.e(
                TAG,
                "OCR recognition error",
                error
            )

            null

        } finally {

            try {

                api.clear()

            } catch (_: Exception) {
            }

            lastDurationMs =
                SystemClock.elapsedRealtime() -
                    startedAt

            Log.d(
                TAG,
                "OCR_FRAME_TIME | " +
                    "${lastDurationMs}ms"
            )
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

            Log.e(
                TAG,
                "OCR release error",
                error
            )

        } finally {

            tess = null
            initialized = false
            lastGameOcrAt = 0L
        }
    }
}
