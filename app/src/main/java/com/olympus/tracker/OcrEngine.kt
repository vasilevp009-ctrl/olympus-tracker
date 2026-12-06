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

        private val MODELS = listOf(
            "rus.traineddata",
            "eng.traineddata"
        )
    }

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
                TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT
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
                "OCR initialized: $LANGUAGE"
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

    @Synchronized
    fun recognize(
        bitmap: Bitmap,
        timestamp: Long = System.currentTimeMillis()
    ): GameRecognizer.GameFrame? {

        if (closed || bitmap.isRecycled) {
            return null
        }

        if (!initialized && !initialize()) {
            failedFrames++
            return null
        }

        val api = tess ?: return null

        val startedAt =
            SystemClock.elapsedRealtime()

        var prepared: Bitmap? = null

        return try {

            val image = if (
                bitmap.config == Bitmap.Config.ARGB_8888
            ) {

                bitmap

            } else {

                bitmap.copy(
                    Bitmap.Config.ARGB_8888,
                    false
                ).also {
                    prepared = it
                }
            }

            api.setImage(image)

            val fullText =
                api.getUTF8Text() ?: ""

            val blocks = mutableListOf<
                GameRecognizer.TextBlock
            >()

            val iterator = api.getResultIterator()

            if (iterator != null) {

                try {

                    val level =
                        TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE

                    iterator.begin()

                    do {

                        val text = iterator
                            .getUTF8Text(level)
                            ?.trim()

                        val bounds = iterator
                            .getBoundingRect(level)

                        if (
                            !text.isNullOrBlank() &&
                            bounds != null &&
                            bounds.width() > 0 &&
                            bounds.height() > 0
                        ) {

                            blocks.add(
                                GameRecognizer.TextBlock(
                                    text = text,
                                    bounds = Rect(bounds)
                                )
                            )
                        }

                    } while (
                        iterator.next(level)
                    )

                } finally {

                    iterator.delete()
                }
            }

            if (
                blocks.isEmpty() &&
                fullText.isNotBlank()
            ) {

                blocks.add(
                    GameRecognizer.TextBlock(
                        text = fullText,
                        bounds = Rect(
                            0,
                            0,
                            image.width,
                            image.height
                        )
                    )
                )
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
                "Frame recognition error",
                error
            )

            null

        } finally {

            try {
                api.clear()
            } catch (_: Exception) {
            }

            prepared?.recycle()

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
