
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

    companion object {
        private const val TAG = "OlympusOCR"
        private const val LANGUAGE = "rus+eng"
        private const val SCALE = 3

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

    private val financeZone = Zone(
        "FINANCE",
        0.02f,
        0.775f,
        0.98f,
        0.803f
    )

    private val balanceZone = Zone(
        "BALANCE",
        0.02f,
        0.775f,
        0.57f,
        0.803f
    )

    private val betZone = Zone(
        "BET",
        0.57f,
        0.775f,
        0.98f,
        0.803f
    )

    private val gameZone = Zone(
        "GAME_AREA",
        0.02f,
        0.10f,
        0.98f,
        0.75f
    )

    private val winZone = Zone(
        "WIN_STATUS",
        0.02f,
        0.480f,
        0.98f,
        0.525f
    )

    private val currencyPattern = Regex(
        """(?:BYN|USD|EUR|RUB|KZT|BR|BP|ВR|ВP|BР|ВР|[$€₽₸])""",
        RegexOption.IGNORE_CASE
    )

    data class Diagnostics(
        val initialized: Boolean,
        val processedFrames: Long,
        val failedFrames: Long,
        val lastDurationMs: Long,
        val lastError: String?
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

                    check(temporary.length() > 0L) {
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

            val success = api.init(
                root.absolutePath,
                LANGUAGE,
                TessBaseAPI.OEM_LSTM_ONLY
            )

            check(success) {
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

            lastError =
                error.message ?: error.javaClass.simpleName

            Log.e(TAG, "OCR initialization error", error)

            false

        } catch (error: LinkageError) {

            tess = null
            initialized = false

            lastError =
                error.message ?: error.javaClass.simpleName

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

        return Rect(left, top, right, bottom)
    }

    private fun normalizeText(text: String): String {

        return text
            .replace('\u00A0', ' ')
            .replace('\u202F', ' ')
            .replace(
                Regex("""[ \t]+"""),
                " "
            )
            .trim()
    }

    // Исправлено: принимаются валюта до суммы
    // и валюта после суммы.

    private fun extractSingleMoney(
        text: String
    ): String? {

        val normalized = normalizeText(text)

        val amountPattern =
            """\d+(?:[ \u00A0\u202F]+\d+)*(?:[.,]\s*\d{2}|[ \u00A0\u202F]+\d{2})"""

        val prefixRegex = Regex(
            """(${currencyPattern.pattern})\s*($amountPattern)(?!\d|[.,]\d|\s+\d)""",
            RegexOption.IGNORE_CASE
        )

        val suffixRegex = Regex(
            """(?<![\d., ])($amountPattern)\s*(${currencyPattern.pattern})(?!\p{L})""",
            RegexOption.IGNORE_CASE
        )

        val currencyCount = currencyPattern
            .findAll(normalized)
            .count()

        if (currencyCount != 1) return null

        val prefixMatches =
            prefixRegex.findAll(normalized).toList()

        val suffixMatches =
            suffixRegex.findAll(normalized).toList()

        if (
            prefixMatches.size + suffixMatches.size != 1
        ) {
            return null
        }

        val prefix = prefixMatches.firstOrNull()
        val suffix = suffixMatches.firstOrNull()

        val amountText =
            prefix?.groupValues?.get(2)
                ?: suffix?.groupValues?.get(1)
                ?: return null

        val currency =
            prefix?.groupValues?.get(1)
                ?: suffix?.groupValues?.get(2)
                ?: return null

        val cleanAmount = amountText
            .replace(
                Regex("""[\s\u00A0\u202F]+"""),
                ""
            )

        val normalizedAmount = if (
            cleanAmount.contains(".") ||
            cleanAmount.contains(",")
        ) {

            cleanAmount.replace(',', '.')

        } else {

            val groups = amountText.split(
                Regex("""[\s\u00A0\u202F]+""")
            )

            if (
                groups.size < 2 ||
                groups.last().length != 2
            ) {
                return null
            }

            groups.dropLast(1).joinToString("") +
                "." + groups.last()
        }

        if (
            !normalizedAmount.matches(
                Regex("""\d+\.\d{2}""")
            )
        ) {
            return null
        }

        return "${currency.uppercase()} $normalizedAmount"
    }

    private fun prepareContrast(
        source: Bitmap
    ): Bitmap {

        val width = source.width
        val height = source.height

        val pixels = IntArray(width * height)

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

        for (index in pixels.indices) {

            val color = pixels[index]

            val red = Color.red(color)
            val green = Color.green(color)
            val blue = Color.blue(color)

            val gray = (
                red * 299 +
                green * 587 +
                blue * 114
            ) / 1000

            pixels[index] = gray
            histogram[gray]++
        }

        val cutoff = (
            pixels.size * 0.02
        ).toInt()

        var low = 0
        var high = 255
        var count = 0

        for (value in 0..255) {

            count += histogram[value]

            if (count > cutoff) {
                low = value
                break
            }
        }

        count = 0

        for (value in 255 downTo 0) {

            count += histogram[value]

            if (count > cutoff) {
                high = value
                break
            }
        }

        val range = (
            high - low
        ).coerceAtLeast(32)

        var darkPixels = 0

        for (gray in pixels) {
            if (gray < 128) darkPixels++
        }

        val invert =
            darkPixels > pixels.size / 2

        for (index in pixels.indices) {

            var gray = (
                (pixels[index] - low) *
                    255 / range
            ).coerceIn(0, 255)

            if (invert) {
                gray = 255 - gray
            }

            pixels[index] = Color.rgb(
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
        contrast: Boolean = true,
        scale: Int = SCALE,
        pageSegMode: Int =
            TessBaseAPI.PageSegMode.PSM_SINGLE_LINE
    ): GameRecognizer.TextBlock? {

        val bounds = getZoneRect(bitmap, zone)

        var cropped: Bitmap? = null
        var enlarged: Bitmap? = null
        var prepared: Bitmap? = null

        return try {

            val crop = Bitmap.createBitmap(
                bitmap,
                bounds.left,
                bounds.top,
                bounds.width(),
                bounds.height()
            )

            cropped = crop

            val scaled = Bitmap.createScaledBitmap(
                crop,
                crop.width * scale,
                crop.height * scale,
                true
            )

            enlarged = scaled

            val image = if (contrast) {

                prepareContrast(scaled).also {
                    prepared = it
                }

            } else if (
                scaled.config == Bitmap.Config.ARGB_8888
            ) {

                scaled

            } else {

                scaled.copy(
                    Bitmap.Config.ARGB_8888,
                    false
                ).also {
                    prepared = it
                }
            }

            api.setPageSegMode(pageSegMode)
            api.setImage(image)

            val text = (
                api.getUTF8Text() ?: ""
            ).trim()

            Log.d(TAG, "${zone.name}: $text")

            if (text.isBlank()) {

                null

            } else {

                GameRecognizer.TextBlock(
                    text = text,
                    bounds = Rect(bounds)
                )
            }

        } finally {

            try {
                api.clear()
            } catch (_: Exception) {
            }

            prepared?.let {

                if (
                    it !== enlarged &&
                    it !== cropped &&
                    it !== bitmap &&
                    !it.isRecycled
                ) {
                    it.recycle()
                }
            }

            enlarged?.let {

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

    private fun recognizeFinance(
        api: TessBaseAPI,
        bitmap: Bitmap,
        timestamp: Long
    ): List<GameRecognizer.TextBlock> {

        val original = recognizeZone(
            api,
            bitmap,
            financeZone,
            contrast = false,
            scale = 2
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
            originalResult.bet != null
        ) {
            return originalBlocks
        }

        val balanceBlock = recognizeZone(
            api,
            bitmap,
            balanceZone
        )

        val betBlock = recognizeZone(
            api,
            bitmap,
            betZone
        )

        val balanceMoney = balanceBlock
            ?.let {
                extractSingleMoney(it.text)
            }

        val betMoney = betBlock
            ?.let {
                extractSingleMoney(it.text)
            }

        val blocks = mutableListOf<
            GameRecognizer.TextBlock
        >()

        if (original != null) {
            blocks.add(original)
        }

        if (
            balanceMoney != null &&
            betMoney != null &&
            balanceBlock != null &&
            betBlock != null
        ) {

            val balanceCandidate =
                GameRecognizer.TextBlock(
                    text = "БАЛАНС $balanceMoney",
                    bounds = Rect(balanceBlock.bounds)
                )

            val betCandidate =
                GameRecognizer.TextBlock(
                    text = "СТАВКА $betMoney",
                    bounds = Rect(betBlock.bounds)
                )

            val regionalResult =
                recognizer.recognize(
                    listOf(
                        balanceCandidate,
                        betCandidate
                    ),
                    timestamp
                )

            val validPair =
                regionalResult.balance != null &&
                regionalResult.bet != null &&
                regionalResult.currency != null

            val balanceAgrees =
                originalResult.balance == null ||
                originalResult.balance ==
                    regionalResult.balance

            val betAgrees =
                originalResult.bet == null ||
                originalResult.bet ==
                    regionalResult.bet

            val currencyAgrees =
                originalResult.currency == null ||
                originalResult.currency ==
                    regionalResult.currency

            if (
                validPair &&
                balanceAgrees &&
                betAgrees &&
                currencyAgrees
            ) {

                blocks.add(balanceCandidate)
                blocks.add(betCandidate)

                Log.d(
                    TAG,
                    "Regional finance pair accepted"
                )
            }
        }

        return blocks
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

        val startedAt =
            SystemClock.elapsedRealtime()

        return try {

            val blocks = mutableListOf<
                GameRecognizer.TextBlock
            >()

            val financeBlocks =
                recognizeFinance(
                    api,
                    bitmap,
                    timestamp
                )

            blocks.addAll(financeBlocks)

            val gameBlock = recognizeZone(
                api,
                bitmap,
                gameZone,
                contrast = true,
                scale = 2,
                pageSegMode =
                    TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT
            )

            if (gameBlock != null) {
                blocks.add(gameBlock)
            }

            val winBlock = recognizeZone(
                api,
                bitmap,
                winZone,
                contrast = true,
                scale = 3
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
                "OCR_RESULT: $result"
            )

            result

        } catch (error: Exception) {

            failedFrames++

            lastError =
                error.message ?: error.javaClass.simpleName

            Log.e(
                TAG,
                "Regional recognition error",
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
        }
    }

    @Synchronized
    fun getDiagnostics(): Diagnostics {

        return Diagnostics(
            initialized = initialized,
            processedFrames = processedFrames,
            failedFrames = failedFrames,
            lastDurationMs = lastDurationMs,
            lastError = lastError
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
        }
    }
}
