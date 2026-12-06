package com.olympus.tracker

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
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

    private var collapsed = false
    private var scale = 1f

    private val gold = Color.rgb(255, 207, 75)
    private val white = Color.WHITE

    override fun onBind(intent: Intent?): IBinder? = null

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private fun background(
        color: Int,
        radius: Int,
        border: Int
    ): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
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
            setPadding(dp(5), dp(4), dp(5), dp(4))
        }
    }

    private fun makeButton(
        value: String,
        action: () -> Unit
    ): TextView {
        return makeText(value, 16f, gold).apply {
            gravity = Gravity.CENTER
            minWidth = dp(34)
            minHeight = dp(34)
            background = background(
                Color.rgb(53, 35, 83),
                8,
                Color.rgb(130, 95, 190)
            )
            setOnClickListener { action() }

            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(2), dp(2), dp(2), dp(2))
            }
        }
    }

    private fun updateScale() {
        title.textSize = 14f * scale
        status.textSize = 13f * scale
        frames.textSize = 12f * scale
        colors.textSize = 12f * scale
    }

    override fun onCreate() {
        super.onCreate()

        windowManager =
            getSystemService(WINDOW_SERVICE) as WindowManager

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL

            background = background(
                Color.argb(240, 24, 16, 43),
                12,
                gold
            )

            setPadding(dp(8), dp(6), dp(8), dp(6))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        title = makeText(
            "⚡ OLYMPUS",
            14f,
            gold
        ).apply {
            setTypeface(null, Typeface.BOLD)

            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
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
            orientation = LinearLayout.VERTICAL
        }

        status = makeText(
            "Диагностика: ожидание данных",
            13f,
            gold
        )

        frames = makeText(
            "Кадры: —",
            12f,
            white
        )

        colors = makeText(
            "R: —  W: —",
            12f,
            white
        )

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val smaller = makeButton("−") {
            scale = (scale - 0.1f)
                .coerceAtLeast(0.7f)

            updateScale()
        }

        val larger = makeButton("+") {
            scale = (scale + 0.1f)
                .coerceAtMost(1.6f)

            updateScale()
        }

        controls.addView(smaller)
        controls.addView(larger)

        details.addView(status)
        details.addView(frames)
        details.addView(colors)
        details.addView(controls)

        panel.addView(header)
        panel.addView(details)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                WindowManager.LayoutParams.TYPE_PHONE,

            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,

            PixelFormat.TRANSLUCENT

        ).apply {
            gravity = Gravity.TOP or Gravity.START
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

                            params.x = startX +
                                (event.rawX - touchX).toInt()

                            params.y = startY +
                                (event.rawY - touchY).toInt()

                            windowManager.updateViewLayout(
                                panel,
                                params
                            )

                            return true
                        }

                        MotionEvent.ACTION_UP -> {
                            return true
                        }
                    }

                    return false
                }
            }
        )

        floatingView = panel

        try {
            windowManager.addView(panel, params)
        } catch (e: Exception) {
            floatingView = null
            stopSelf()
        }
    }

    override fun onDestroy() {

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
