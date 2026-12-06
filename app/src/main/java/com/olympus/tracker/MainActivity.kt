package com.olympus.tracker

import android.app.Activity
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.content.pm.PackageManager
import android.os.Bundle
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.WindowInsets
import android.view.View
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {

    data class Spin(
        val bet: Double,
        val win: Double,
        val scatter: String,
        val multiplier: Double,
        val cascades: Int
    )

    data class Bonus(
        val type: String,
        val initial: Int,
        val extra: Int,
        val multiplier: Double,
        val payout: Double,
        val cost: Double
    )

    private val spins = mutableListOf<Spin>()
    private val bonuses = mutableListOf<Bonus>()
    private var page = "Обзор"
    private lateinit var content: LinearLayout

    private val gold = Color.rgb(239, 190, 83)
    private val purple = Color.rgb(105, 65, 165)
    private val dark = Color.rgb(18, 15, 31)
    private val cardColor = Color.rgb(37, 29, 55)
    private val white = Color.WHITE
    private val muted = Color.rgb(190, 180, 205)

    private val prefs by lazy {
        getSharedPreferences("olympus_data", MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = dark
        window.navigationBarColor = dark
        window.decorView.systemUiVisibility = 0

        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        } else {
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }

        loadData()
        showApp()
    }

    private fun dp(v: Int): Int =
        (v * resources.displayMetrics.density).toInt()

    private fun background(
        color: Int,
        radius: Int = 16,
        stroke: Int = 0
    ): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (stroke > 0) {
                setStroke(dp(1), stroke)
            }
        }
    }

    private fun label(
        value: String,
        size: Float = 16f,
        color: Int = white,
        bold: Boolean = false
    ): TextView {
        return TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) {
                typeface = Typeface.DEFAULT_BOLD
            }
            setPadding(dp(6), dp(5), dp(6), dp(5))
        }
    }

    private fun field(hint: String): EditText {
        return EditText(this).apply {
            this.hint = hint
            textSize = 15f
            setSingleLine(true)
            setTextColor(white)
            setHintTextColor(muted)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = background(cardColor, 12, purple)
        }
    }

    private fun button(
        text: String,
        action: () -> Unit
    ): Button {
        return Button(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(white)
            isAllCaps = false
            background = background(purple, 14, gold)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setOnClickListener { action() }
        }
    }

    private fun section(text: String) {
        content.addView(
            label(text, 19f, gold, true)
        )
    }

    private fun card(
        title: String,
        value: String,
        subtitle: String = ""
    ): LinearLayout {

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = background(cardColor, 16, purple)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            minimumHeight = dp(90)
        }

        box.addView(label(title, 12f, muted))
        box.addView(label(value, 21f, gold, true))

        if (subtitle.isNotBlank()) {
            box.addView(label(subtitle, 11f, muted))
        }

        return box
    }

    private fun addMetric(
        title: String,
        value: String,
        subtitle: String = ""
    ) {
        content.addView(
            card(title, value, subtitle),
            LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                setMargins(dp(4), dp(4), dp(4), dp(4))
            }
        )
    }

    private fun requestCapture() {
        if (
            Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(
                android.Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                701
            )
            return
        }

        openCaptureConsent()
    }

    private fun openCaptureConsent() {
        val manager =
            getSystemService(MediaProjectionManager::class.java)

        startActivityForResult(
            manager.createScreenCaptureIntent(),
            702
        )
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(
            requestCode,
            permissions,
            grantResults
        )

        if (requestCode == 701) {
            if (
                grantResults.firstOrNull() ==
                PackageManager.PERMISSION_GRANTED
            ) {
                openCaptureConsent()
            } else {
                Toast.makeText(
                    this,
                    "Разреши уведомления",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode != 702) return

        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(
                this,
                "Захват отменён",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        val serviceIntent = Intent(
            this,
            ScreenCaptureService::class.java
        ).apply {
            putExtra("resultCode", resultCode)
            putExtra("data", data)
        }

        try {
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Не удалось запустить захват",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun showApp() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(dark)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }

        root.setOnApplyWindowInsetsListener { view, insets ->

            val left: Int
            val top: Int
            val right: Int
            val bottom: Int

            if (Build.VERSION.SDK_INT >= 30) {

                val safe = insets.getInsets(
                    WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or
                    WindowInsets.Type.ime()
                )

                left = safe.left
                top = safe.top
                right = safe.right
                bottom = safe.bottom

            } else {

                left = insets.systemWindowInsetLeft
                top = insets.systemWindowInsetTop
                right = insets.systemWindowInsetRight
                bottom = insets.systemWindowInsetBottom
            }

            view.setPadding(
                dp(12) + left,
                dp(8) + top,
                dp(12) + right,
                dp(8) + bottom
            )

            insets
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
        }

        val pageContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        content = pageContent

        scroll.addView(pageContent)

        root.addView(
            scroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        setContentView(root)
        root.requestApplyInsets()

        when (page) {
            "Обзор" -> overview()
            "Спины" -> spinPage()
            "Бонусы" -> bonusPage()
        }

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(5), 0, 0)
        }

        listOf("Обзор", "Спины", "Бонусы").forEach { tab ->

            val b = Button(this).apply {
                text = tab
                textSize = 12f
                isAllCaps = false

                setTextColor(
                    if (page == tab) gold else white
                )

                background = background(
                    if (page == tab) purple else cardColor,
                    12
                )

                setOnClickListener {
                    page = tab
                    showApp()
                }
            }

            footer.addView(
                b,
                LinearLayout.LayoutParams(
                    0,
                    dp(48),
                    1f
                ).apply {
                    setMargins(dp(3), 0, dp(3), 0)
                }
            )
        }

        for (i in 0 until content.childCount) {

            val child = content.getChildAt(i)

            val params =
                child.layoutParams as LinearLayout.LayoutParams

            params.bottomMargin = dp(8)

            child.layoutParams = params
        }

        root.addView(footer)
    }

    private fun header() {

        val banner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER

            background = background(
                Color.rgb(43, 27, 68),
                20,
                gold
            )

            setPadding(dp(12), dp(14), dp(12), dp(14))
        }

        banner.addView(
            label("⚡ GATES OF OLYMPUS ⚡", 14f, gold, true)
        )

        banner.addView(
            label("SUPER SCATTER", 13f, gold, true)
        )

        banner.addView(
            label("OLYMPUS", 30f, gold, true)
        )

        banner.addView(
            label("TRACKER", 20f, white, true)
        )

        banner.addView(
            label(
                "СТАТИСТИКА ИГРЫ • ТЕСТОВАЯ ВЕРСИЯ",
                10f,
                muted
            )
        )

        content.addView(banner)

        content.addView(
            label(" ", 4f)
        )
    }

    private fun controls() {

        content.addView(
            button("▶ НАЧАТЬ ЗАХВАТ ЭКРАНА") {
                requestCapture()
            }
        )

        content.addView(
            button("■ ОСТАНОВИТЬ ЗАХВАТ") {

                stopService(
                    Intent(this, ScreenCaptureService::class.java)
                )

                Toast.makeText(
                    this,
                    "Остановка захвата",
                    Toast.LENGTH_SHORT
                ).show()
            }
        )

        content.addView(
            button("ПЛАВАЮЩЕЕ ОКНО") {

                if (!Settings.canDrawOverlays(this)) {

                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )

                    startActivity(intent)

                } else {

                    startService(
                        Intent(this, OverlayService::class.java)
                    )
                }
            }
        )
    }

    private fun overview() {

        header()

        section("СТАТИСТИКА ИГРЫ")

        val bets = spins.sumOf { it.bet }
        val wins = spins.sumOf { it.win }
        val profit = wins - bets

        val rtp =
            if (bets > 0) wins / bets * 100
            else 0.0

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        row1.addView(
            card("СПИНЫ", spins.size.toString()),
            LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                setMargins(dp(3), 0, dp(3), 0)
            }
        )

        row1.addView(
            card("СТАВКИ", "%.2f".format(bets)),
            LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                setMargins(dp(3), 0, dp(3), 0)
            }
        )

        content.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        row2.addView(
            card("ВЫИГРЫШИ", "%.2f".format(wins)),
            LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                setMargins(dp(3), 0, dp(3), 0)
            }
        )

        row2.addView(
            card("РЕЗУЛЬТАТ", "%.2f".format(profit)),
            LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                setMargins(dp(3), 0, dp(3), 0)
            }
        )

        content.addView(row2)

        val row3 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        row3.addView(
            card("RTP", "%.2f%%".format(rtp)),
            LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                setMargins(dp(3), 0, dp(3), 0)
            }
        )

        row3.addView(
            card("БОНУСЫ", bonuses.size.toString()),
            LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                setMargins(dp(3), 0, dp(3), 0)
            }
        )

        content.addView(row3)

        section("УПРАВЛЕНИЕ")

        controls()

        section("ПОСЛЕДНИЕ СПИНЫ")

        if (spins.isEmpty()) {
            content.addView(
                label(
                    "Пока нет записанных спинов",
                    14f,
                    muted
                )
            )
        }

        spins.takeLast(5).reversed().forEachIndexed { index, s ->

            content.addView(
                card(
                    "Спин ${spins.size - index}",
                    "Ставка: ${s.bet} | Выигрыш: ${s.win}",
                    "Scatter: ${s.scatter} | x${s.multiplier} | Каскады: ${s.cascades}"
                )
            )
        }
    }

    private fun spinPage() {

        header()

        section("РУЧНОЙ УЧЁТ СПИНОВ")

        val bet = field("Ставка")
        val win = field("Выигрыш")
        val scatter = field("Scatter: нет / 3 / 4 / 5")
        val mult = field("Множитель")
        val cascades = field("Количество каскадов")

        listOf(
            bet,
            win,
            scatter,
            mult,
            cascades
        ).forEach {
            content.addView(it)
        }

        content.addView(
            button("СОХРАНИТЬ СПИН") {

                val b = bet.text.toString().toDoubleOrNull()
                val w = win.text.toString().toDoubleOrNull()

                if (b == null || w == null || b < 0 || w < 0) {

                    Toast.makeText(
                        this,
                        "Проверь ставку и выигрыш",
                        Toast.LENGTH_SHORT
                    ).show()

                    return@button
                }

                spins.add(
                    Spin(
                        b,
                        w,
                        scatter.text.toString().ifBlank { "Нет" },
                        mult.text.toString().toDoubleOrNull() ?: 0.0,
                        cascades.text.toString().toIntOrNull() ?: 0
                    )
                )

                saveData()
                showApp()

                Toast.makeText(
                    this,
                    "Спин сохранён",
                    Toast.LENGTH_SHORT
                ).show()
            }
        )

        section("ИСТОРИЯ СПИНОВ")

        spins.reversed().forEachIndexed { i, s ->

            content.addView(
                card(
                    "Спин ${spins.size - i}",
                    "Ставка ${s.bet} | Выигрыш ${s.win}",
                    "Scatter: ${s.scatter} | x${s.multiplier} | Каскады: ${s.cascades}"
                )
            )
        }
    }

    private fun bonusPage() {

        header()

        section("УЧЁТ БОНУСОВ")

        val type = field("Обычный бонус / Super Bonus")
        val initial = field("Начальные фриспины")
        val extra = field("Дополнительные фриспины")
        val mult = field("Общий множитель")
        val payout = field("Итоговая выплата")
        val cost = field("Стоимость покупки бонуса")

        listOf(
            type,
            initial,
            extra,
            mult,
            payout,
            cost
        ).forEach {
            content.addView(it)
        }

        content.addView(
            button("СОХРАНИТЬ БОНУС") {

                val p = payout.text.toString().toDoubleOrNull()

                if (p == null || p < 0) {

                    Toast.makeText(
                        this,
                        "Укажи выплату",
                        Toast.LENGTH_SHORT
                    ).show()

                    return@button
                }

                val c =
                    cost.text.toString().toDoubleOrNull() ?: 0.0

                if (c < 0) {

                    Toast.makeText(
                        this,
                        "Стоимость не может быть отрицательной",
                        Toast.LENGTH_SHORT
                    ).show()

                    return@button
                }

                bonuses.add(
                    Bonus(
                        type.text.toString().ifBlank { "Обычный бонус" },
                        initial.text.toString().toIntOrNull() ?: 0,
                        extra.text.toString().toIntOrNull() ?: 0,
                        mult.text.toString().toDoubleOrNull() ?: 0.0,
                        p,
                        c
                    )
                )

                saveData()
                showApp()

                Toast.makeText(
                    this,
                    "Бонус сохранён",
                    Toast.LENGTH_SHORT
                ).show()
            }
        )

        section("ИСТОРИЯ БОНУСОВ")

        bonuses.reversed().forEachIndexed { i, b ->

            content.addView(
                card(
                    "${b.type} №${bonuses.size - i}",
                    "Выплата: ${b.payout}",
                    "Фриспины: ${b.initial} + ${b.extra} | x${b.multiplier} | Покупка: ${b.cost}"
                )
            )
        }
    }

    private fun saveData() {

        val s = JSONArray()

        spins.forEach {

            s.put(JSONObject().apply {

                put("bet", it.bet)
                put("win", it.win)
                put("scatter", it.scatter)
                put("multiplier", it.multiplier)
                put("cascades", it.cascades)
            })
        }

        val b = JSONArray()

        bonuses.forEach {

            b.put(JSONObject().apply {

                put("type", it.type)
                put("initial", it.initial)
                put("extra", it.extra)
                put("multiplier", it.multiplier)
                put("payout", it.payout)
                put("cost", it.cost)
            })
        }

        prefs.edit()
            .putString("spins", s.toString())
            .putString("bonuses", b.toString())
            .apply()
    }

    private fun loadData() {

        try {

            val s = JSONArray(
                prefs.getString("spins", "[]")
            )

            for (i in 0 until s.length()) {

                val o = s.getJSONObject(i)

                spins.add(
                    Spin(
                        o.optDouble("bet"),
                        o.optDouble("win"),
                        o.optString("scatter"),
                        o.optDouble("multiplier"),
                        o.optInt("cascades")
                    )
                )
            }

            val b = JSONArray(
                prefs.getString("bonuses", "[]")
            )

            for (i in 0 until b.length()) {

                val o = b.getJSONObject(i)

                bonuses.add(
                    Bonus(
                        o.optString("type"),
                        o.optInt("initial"),
                        o.optInt("extra"),
                        o.optDouble("multiplier"),
                        o.optDouble("payout"),
                        o.optDouble("cost")
                    )
                )
            }

        } catch (e: Exception) {

            android.util.Log.e(
                "OlympusTracker",
                "Data loading error",
                e
            )
        }
    }
}
