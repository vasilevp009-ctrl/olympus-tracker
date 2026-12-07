
package com.olympus.tracker

import android.content.Context
import android.graphics.Bitmap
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
        private const val SCALE = 2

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

    private val zones = listOf(

        Zone(
            "BALANCE",
            0.18f,
            0.777f,
            0.51f,
            0.803f
        ),

        Zone(
            "BET",
            0.51f,
            0.777f,
            0.83f,
            0.803f
        ),

        Zone(
            "WIN_STATUS",
            0.04f,
            0.483f,
            0.96f,
            0.520f
        )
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

        if (closed) {
            return false
        }

        if (initialized) {
            return true
        }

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

            Log.i(
                TAG,
                "Regional OCR initialized: $LANGUAGE"
            )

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

            Log.e(
                TAG,
                "OCR initialization error",
                error
            )

            false

        } catch (error: LinkageError) {

            tess = null
            initialized = false

            lastError =
                error.message ?: error.javaClass.simpleName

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

    private fun recognizeZone(
        api: TessBaseAPI,
        bitmap: Bitmap,
        zone: Zone
    ): GameRecognizer.TextBlock? {

        val bounds = getZoneRect(
            bitmap,
            zone
        )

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
                crop.width * SCALE,
                crop.height * SCALE,
                true
            )

            enlarged = scaled

            val image = if (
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

            api.setPageSegMode(
                TessBaseAPI.PageSegMode.PSM_SINGLE_LINE
            )

            api.setImage(image)

            val text = (
                api.getUTF8Text() ?: ""
            ).trim()

            Log.d(
                TAG,
                "${zone.name}: $text"
            )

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

            for (zone in zones) {

                val block = recognizeZone(
                    api,
                    bitmap,
                    zone
                )

                if (block != null) {
                    blocks.add(block)
                }
            }

            val result = recognizer.recognize(
                blocks,
                timestamp
            )

            processedFrames++
            lastError = null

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

        if (closed) {
            return
        }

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
