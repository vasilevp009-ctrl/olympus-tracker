package com.olympus.tracker

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var floatingView: LinearLayout? = null

    private lateinit var details: LinearLayout
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var frames: TextView
    private lateinit var colors: TextView
    private lateinit var spins: TextView
    private lateinit var bonuses: TextView
    private lateinit var freeSpins: TextView
    private lateinit var connection: TextView

    private var collapsed = false
    private var scale = 1f
    private var receiverRegistered = false

    private val gold = Color.rgb(255, 207, 75)
    private val white = Color.WHITE
    private val green = Color.rgb(76, 230, 130)
    private val redColor = Color.rgb(255, 95, 95)

    private val updateHandler =
        Handler(Looper.getMainLooper())

    private var currentState = "ОЖИДАНИЕ ДАННЫХ"

    private var currentFrames = 0L
    private var currentSpins = 0L
    private var currentBonuses = 0L

    private var currentFreeSpins = 0
    private var currentExtraSpins = 0

    private var currentRed = 0
    private var currentWhite = 0

    private var bonusActive = false
    private var lastDataTime = 0L

    private var lastRevision = -1L

    private val livePreferences by lazy {

        getSharedPreferences(
            "olympus_live",
            Context.MODE_PRIVATE
        )
    }

    private val diagnosticsReceiver =
        object : BroadcastReceiver() {

            override fun onReceive(
                context: Context?,
                intent: Intent?
            ) {

                if (
                    intent?.action !=
                    "com.olympus.tracker.DIAGNOSTICS"
                ) {
                    return
                }

                currentState =
                    intent.getStringExtra("state")
                        ?: "НЕ ОПРЕДЕЛЕНО"

                currentFrames =
                    intent.getLongExtra("frames", 0L)

                currentSpins =
                    intent.getLongExtra("spins", 0L)

                currentRed =
                    intent.getIntExtra("red", 0)

                currentWhite =
                    intent.getIntExtra("white", 0)

                currentBonuses =
                    intent.getLongExtra(
                        "bonuses",
                        0L
                    )

                currentFreeSpins =
                    intent.getIntExtra(
                        "freeSpins",
                        0
                    )

                currentExtraSpins =
                    intent.getIntExtra(
                        "extraSpins",
                        0
                    )

                bonusActive =
                    intent.getBooleanExtra(
                        "bonusActive",
                        false
                    )

                lastDataTime =
                    SystemClock.elapsedRealtime()

                refreshDisplay()
            }
        }

    private val updateTask =
        object : Runnable {

            override fun run() {

                if (floatingView == null) {
                    return
                }

                readLiveData()

                refreshDisplay()

                updateHandler.postDelayed(
                    this,
                    250L
                )
            }
        }

    override fun onBind(
        intent: Intent?
    ): IBinder? = null

    private fun readLiveData() {

        try {

            val data = livePreferences.all

            val revision =
                (data["revision"] as? Number)
                    ?.toLong() ?: -1L

            if (
                revision < 0L ||
                revision == lastRevision
            ) {
                return
            }

            val updatedAt =
                (data["updatedAt"] as? Number)
                    ?.toLong() ?: 0L

            if (updatedAt < lastDataTime) {

                lastRevision = revision
                return
            }

            lastRevision = revision

            currentState =
                data["state"] as? String
                    ?: currentState

            currentFrames =
                (data["frames"] as? Number)
                    ?.toLong() ?: currentFrames

            currentSpins =
                (data["spins"] as? Number)
                    ?.toLong() ?: currentSpins

            currentBonuses =
                (data["bonuses"] as? Number)
                    ?.toLong() ?: currentBonuses

            currentRed =
                (data["red"] as? Number)
                    ?.toInt() ?: currentRed

            currentWhite =
                (data["white"] as? Number)
                    ?.toInt() ?: currentWhite

            currentFreeSpins =
                (data["freeSpins"] as? Number)
                    ?.toInt() ?: currentFreeSpins

            currentExtraSpins =
                (data["extraSpins"] as? Number)
                    ?.toInt() ?: currentExtraSpins

            bonusActive =
                data["bonusActive"] as? Boolean
                    ?: bonusActive

            lastDataTime = updatedAt

        } catch (e: Exception) {

            android.util.Log.e(
                "OlympusOverlay",
                "Live data error",
                e
            )
        }
    }

    private fun refreshDisplay() {

        if (!::status.isInitialized) {
            return
        }

        status.text = currentState

        frames.text =
            "Кадры: $currentFrames"

        colors.text =
            "R: $currentRed%   W: $currentWhite%"

        spins.text =
            "Спины: $currentSpins"

        bonuses.text =
            "Бонусы: $currentBonuses"

        freeSpins.text =
            "Осталось: $currentFreeSpins" +
                "  (+$currentExtraSpins)"

        freeSpins.visibility =
            if (bonusActive) View.VISIBLE
            else View.GONE

        status.setTextColor(

            when (currentState) {

                "ОЖИДАНИЕ" -> green

                "ВРАЩЕНИЕ" -> redColor

                "БОНУСНАЯ ИГРА" -> gold

                "ЗАХВАТ ОСТАНОВЛЕН" ->
                    Color.LTGRAY

                else -> gold
            }
        )

        val age =
            SystemClock.elapsedRealtime() -
                lastDataTime

        when {

            currentState ==
                "ЗАХВАТ ОСТАНОВЛЕН" -> {

                connection.text =
                    "● Захват остановлен"

                connection.setTextColor(
                    Color.LTGRAY
                )
            }

            lastDataTime == 0L -> {

                connection.text =
                    "● Ожидание данных"

                connection.setTextColor(gold)
            }

            age > 2500L || age < 0L -> {

                connection.text =
                    "● Нет новых данных"

                connection.setTextColor(
                    redColor
                )
            }

            else -> {

                connection.text =
                    "● Данные обновляются"

                connection.setTextColor(green)
            }
        }
    }

    private fun dp(value: Int): Int {

        return (
            value *
                resources.displayMetrics.density
        ).toInt()
    }

    private fun background(
        color: Int,
        radius: Int,
        border: Int
    ): GradientDrawable {

        return GradientDrawable().apply {

            setColor(color)

            cornerRadius =
                dp(radius).toFloat()

            setStroke(dp(1), border)
        }
    }

    private fun makeText(
        value: String,
        size: Float,
        color: Int
    ): TextView {

        return TextView(this).apply {

            text = value
            textSize = size

            setTextColor(color)

            setPadding(
                dp(5),
                dp(4),
                dp(5),
                dp(4)
            )
        }
    }

    private fun makeButton(
        value: String,
        action: () -> Unit
    ): TextView {

        return makeText(
            value,
            16f,
            gold
        ).apply {

            gravity = Gravity.CENTER

            minWidth = dp(34)
            minHeight = dp(34)

            background = background(

                Color.rgb(53, 35, 83),

                8,

                Color.rgb(130, 95, 190)
            )

            setOnClickListener {
                action()
            }

            layoutParams =
                LinearLayout.LayoutParams(

                    LinearLayout.LayoutParams
                        .WRAP_CONTENT,

                    LinearLayout.LayoutParams
                        .WRAP_CONTENT

                ).apply {

                    setMargins(
                        dp(2),
                        dp(2),
                        dp(2),
                        dp(2)
                    )
                }
        }
    }

    private fun updateScale() {

        title.textSize = 14f * scale

        status.textSize = 13f * scale

        spins.textSize = 20f * scale

        bonuses.textSize = 15f * scale

        freeSpins.textSize = 13f * scale

        frames.textSize = 11f * scale

        colors.textSize = 11f * scale

        connection.textSize = 10f * scale
    }

    override fun onCreate() {

        super.onCreate()

        windowManager =
            getSystemService(WINDOW_SERVICE)
                as WindowManager

        val panel = LinearLayout(this).apply {

            orientation = LinearLayout.VERTICAL

            background = background(

                Color.argb(240, 24, 16, 43),

                12,

                gold
            )

            setPadding(
                dp(8),
                dp(6),
                dp(8),
                dp(6)
            )
        }

        val header =
            LinearLayout(this).apply {

                orientation =
                    LinearLayout.HORIZONTAL

                gravity =
                    Gravity.CENTER_VERTICAL
            }

        title = makeText(
            "⚡ OLYMPUS",
            14f,
            gold
        ).apply {

            setTypeface(
                null,
                Typeface.BOLD
            )

            layoutParams =
                LinearLayout.LayoutParams(

                    LinearLayout.LayoutParams
                        .WRAP_CONTENT,

                    LinearLayout.LayoutParams
                        .WRAP_CONTENT
                )
        }

        val collapse = makeButton("▾") {

            collapsed = !collapsed

            details.visibility =
                if (collapsed) View.GONE
                else View.VISIBLE
        }

        val close = makeButton("×") {

            stopSelf()
        }

        header.addView(title)

        header.addView(collapse)

        header.addView(close)

        details = LinearLayout(this).apply {

            orientation =
                LinearLayout.VERTICAL
        }

        status = makeText(
            "ОЖИДАНИЕ ДАННЫХ",
            13f,
            gold
        ).apply {

            setTypeface(
                null,
                Typeface.BOLD
            )
        }

        spins = makeText(
            "Спины: 0",
            20f,
            green
        ).apply {

            setTypeface(
                null,
                Typeface.BOLD
            )
        }

        bonuses = makeText(
            "Бонусы: 0",
            15f,
            gold
        ).apply {

            setTypeface(
                null,
                Typeface.BOLD
            )
        }

        freeSpins = makeText(
            "Осталось: 0",
            13f,
            white
        ).apply {

            visibility = View.GONE
        }

        frames = makeText(
            "Кадры: 0",
            11f,
            white
        )

        colors = makeText(
            "R: 0%   W: 0%",
            11f,
            white
        )

        connection = makeText(
            "● Ожидание данных",
            10f,
            gold
        )

        val controls =
            LinearLayout(this).apply {

                orientation =
                    LinearLayout.HORIZONTAL

                gravity = Gravity.CENTER
            }

        val smaller = makeButton("−") {

            scale =
                (scale - 0.1f)
                    .coerceAtLeast(0.7f)

            updateScale()
        }

        val larger = makeButton("+") {

            scale =
                (scale + 0.1f)
                    .coerceAtMost(1.6f)

            updateScale()
        }

        controls.addView(smaller)

        controls.addView(larger)

        details.addView(status)

        details.addView(spins)

        details.addView(bonuses)

        details.addView(freeSpins)

        details.addView(frames)

        details.addView(colors)

        details.addView(connection)

        details.addView(controls)

        panel.addView(header)

        panel.addView(details)

        val params = WindowManager.LayoutParams(

            WindowManager.LayoutParams
                .WRAP_CONTENT,

            WindowManager.LayoutParams
                .WRAP_CONTENT,

            if (
                Build.VERSION.SDK_INT >=
                Build.VERSION_CODES.O
            )

                WindowManager.LayoutParams
                    .TYPE_APPLICATION_OVERLAY

            else

                WindowManager.LayoutParams
                    .TYPE_PHONE,

            WindowManager.LayoutParams
                .FLAG_NOT_FOCUSABLE,

            PixelFormat.TRANSLUCENT

        ).apply {

            gravity =
                Gravity.TOP or Gravity.START

            x = dp(15)

            y = dp(100)
        }

        title.setOnTouchListener(

            object : View.OnTouchListener {

                var startX = 0
                var startY = 0

                var touchX = 0f
                var touchY = 0f

                override fun onTouch(
                    v: View,
                    event: MotionEvent
                ): Boolean {

                    when (event.action) {

                        MotionEvent.ACTION_DOWN -> {

                            startX = params.x
                            startY = params.y

                            touchX = event.rawX
                            touchY = event.rawY

                            return true
                        }

                        MotionEvent.ACTION_MOVE -> {

                            params.x =
                                startX +
                                    (
                                        event.rawX -
                                            touchX
                                    ).toInt()

                            params.y =
                                startY +
                                    (
                                        event.rawY -
                                            touchY
                                    ).toInt()

                            try {

                                windowManager
                                    .updateViewLayout(
                                        panel,
                                        params
                                    )

                            } catch (
                                e: Exception
                            ) {

                                android.util.Log.e(
                                    "OlympusOverlay",
                                    "Move error",
                                    e
                                )
                            }

                            return true
                        }

                        MotionEvent.ACTION_UP -> {

                            v.performClick()

                            return true
                        }
                    }

                    return false
                }
            }
        )

        try {

            windowManager.addView(
                panel,
                params
            )

            floatingView = panel

            val filter = IntentFilter(
                "com.olympus.tracker.DIAGNOSTICS"
            )

            if (Build.VERSION.SDK_INT >= 33) {

                registerReceiver(

                    diagnosticsReceiver,

                    filter,

                    Context.RECEIVER_NOT_EXPORTED
                )

            } else {

                @Suppress("DEPRECATION")
                registerReceiver(
                    diagnosticsReceiver,
                    filter
                )
            }

            receiverRegistered = true

            updateHandler.post(updateTask)

        } catch (e: Exception) {

            android.util.Log.e(
                "OlympusOverlay",
                "Overlay error",
                e
            )

            stopSelf()
        }
    }

    override fun onDestroy() {

        updateHandler.removeCallbacks(
            updateTask
        )

        if (receiverRegistered) {

            try {

                unregisterReceiver(
                    diagnosticsReceiver
                )

            } catch (_: Exception) {
            }

            receiverRegistered = false
        }

        floatingView?.let {

            try {

                windowManager.removeView(it)

            } catch (_: Exception) {
            }
        }

        floatingView = null

        super.onDestroy()
    }
}
