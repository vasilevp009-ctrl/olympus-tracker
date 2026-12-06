package com.olympus.tracker

import android.app.Activity
import android.app.AlertDialog
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.content.Intent
import android.content.pm.PackageManager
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
import java.io.File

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
    private val green = Color.rgb(76, 230, 130)
    private val red = Color.rgb(255, 95, 95)

    private val prefs by lazy {
        getSharedPreferences(
            "olympus_data",
            MODE_PRIVATE
        )
    }

    private val livePrefs by lazy {
        getSharedPreferences(
            "olympus_live",
            MODE_PRIVATE
        )
    }

    private val autoPrefs by lazy {
        getSharedPreferences(
            "olympus_auto",
            MODE_PRIVATE
        )
    }

    private val handler =
        Handler(Looper.getMainLooper())

    private var totalView: TextView? = null
    private var sessionView: TextView? = null
    private var stateView: TextView? = null
    private var framesView: TextView? = null
    private var analysisView: TextView? = null
    private var errorsView: TextView? = null
    private var eventView: TextView? = null
    private var colorsView: TextView? = null

    private val updateTask =
        object : Runnable {

            override fun run() {

                updateAutomaticStats()

                handler.postDelayed(
                    this,
                    500L
                )
            }
        }

    override fun onCreate(
        savedInstanceState: Bundle?
    ) {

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

    override fun onResume() {

        super.onResume()

        handler.removeCallbacks(updateTask)

        updateAutomaticStats()

        handler.post(updateTask)
    }

    override fun onPause() {

        handler.removeCallbacks(updateTask)

        super.onPause()
    }

    override fun onDestroy() {

        handler.removeCallbacks(updateTask)

        super.onDestroy()
    }

    private fun dp(v: Int): Int {

        return (
            v * resources.displayMetrics.density
        ).toInt()
    }

    private fun background(
        color: Int,
        radius: Int = 16,
        stroke: Int = 0
    ): GradientDrawable {

        return GradientDrawable().apply {

            setColor(color)

            cornerRadius = dp(radius).toFloat()

            if (stroke != 0) {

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

            setPadding(
                dp(6),
                dp(5),
                dp(6),
                dp(5)
            )
        }
    }

    private fun field(
        hint: String
    ): EditText {

        return EditText(this).apply {

            this.hint = hint

            textSize = 15f

            setSingleLine(true)

            setTextColor(white)

            setHintTextColor(muted)

            setPadding(
                dp(12),
                dp(8),
                dp(12),
                dp(8)
            )

            background = background(
                cardColor,
                12,
                purple
            )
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

            background = background(
                purple,
                14,
                gold
            )

            setPadding(
                dp(10),
                dp(8),
                dp(10),
                dp(8)
            )

            setOnClickListener {
                action()
            }
        }
    }

    private fun section(text: String) {

        content.addView(
            label(
                text,
                19f,
                gold,
                true
            )
        )
    }

    private fun card(
        title: String,
        value: String,
        subtitle: String = ""
    ): LinearLayout {

        val box = LinearLayout(this).apply {

            orientation = LinearLayout.VERTICAL

            background = background(
                cardColor,
                16,
                purple
            )

            setPadding(
                dp(12),
                dp(10),
                dp(12),
                dp(10)
            )

            minimumHeight = dp(90)
        }

        box.addView(
            label(title, 12f, muted)
        )

        box.addView(
            label(value, 21f, gold, true)
        )

        if (subtitle.isNotBlank()) {

            box.addView(
                label(subtitle, 11f, muted)
            )
        }

        return box
    }

    private fun metricRow(
        first: LinearLayout,
        second: LinearLayout
    ) {

        val row = LinearLayout(this).apply {

            orientation = LinearLayout.HORIZONTAL
        }

        listOf(first, second).forEach {

            row.addView(

                it,

                LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {

                    setMargins(
                        dp(3),
                        0,
                        dp(3),
                        0
                    )
                }
            )
        }

        content.addView(row)
    }

    private fun updateAutomaticStats() {

        val data = livePrefs.all

        val total = autoPrefs.getLong(
            "totalSpins",
            0L
        )

        val session =
            (data["spins"] as? Number)
                ?.toLong() ?: 0L

        val frames =
            (data["frames"] as? Number)
                ?.toLong() ?: 0L

        val analysis =
            (data["analysis"] as? Number)
                ?.toLong() ?: 0L

        val errors =
            (data["errors"] as? Number)
                ?.toLong() ?: 0L

        val r =
            (data["red"] as? Number)
                ?.toInt() ?: 0

        val w =
            (data["white"] as? Number)
                ?.toInt() ?: 0

        val updatedAt =
            (data["updatedAt"] as? Number)
                ?.toLong() ?: 0L

        val running =
            data["running"] as? Boolean
                ?: false

        val age =
            SystemClock.elapsedRealtime() -
                updatedAt

        val active =
            running &&
                updatedAt > 0L &&
                age in 0L..3000L

        val state =
            data["state"] as? String
                ?: "ОЖИДАНИЕ ДАННЫХ"

        val event =
            data["lastEvent"] as? String
                ?: "Нет событий"

        totalView?.text =
            total.toString()

        sessionView?.text =
            session.toString()

        framesView?.text =
            "Кадры: $frames"

        analysisView?.text =
            "Анализ: $analysis"

        errorsView?.text =
            "Ошибки: $errors"

        errorsView?.setTextColor(
            if (errors == 0L) green
            else red
        )

        colorsView?.text =
            "R: $r%    W: $w%"

        eventView?.text =
            "Последнее событие: $event"

        stateView?.text = when {

            active -> "● $state"

            running -> "● Нет новых данных"

            else -> "● Захват остановлен"
        }

        stateView?.setTextColor(

            when {

                !running -> muted

                !active -> red

                state == "ОЖИДАНИЕ" -> green

                state == "ВРАЩЕНИЕ" -> red

                else -> gold
            }
        )
    }

    private fun automaticStats() {

        section("АВТОМАТИЧЕСКИЙ УЧЁТ")

        val totalCard = card(
            "ВСЕГО РАСПОЗНАНО",
            "0"
        )

        val sessionCard = card(
            "ТЕКУЩАЯ СЕССИЯ",
            "0"
        )

        totalView =
            totalCard.getChildAt(1) as TextView

        sessionView =
            sessionCard.getChildAt(1) as TextView

        totalView?.setTextColor(green)

        sessionView?.setTextColor(green)

        metricRow(
            totalCard,
            sessionCard
        )

        val panel = LinearLayout(this).apply {

            orientation = LinearLayout.VERTICAL

            background = background(
                cardColor,
                16,
                purple
            )

            setPadding(
                dp(10),
                dp(8),
                dp(10),
                dp(8)
            )
        }

        stateView = label(
            "Ожидание данных",
            16f,
            gold,
            true
        )

        framesView = label(
            "Кадры: 0",
            13f,
            muted
        )

        analysisView = label(
            "Анализ: 0",
            13f,
            muted
        )

        colorsView = label(
            "R: 0%    W: 0%",
            13f,
            muted
        )

        errorsView = label(
            "Ошибки: 0",
            13f,
            green
        )

        eventView = label(
            "Нет событий",
            13f,
            white
        )

        listOf(
            stateView,
            framesView,
            analysisView,
            colorsView,
            errorsView,
            eventView
        ).forEach {

            it?.let { view ->

                panel.addView(view)
            }
        }

        content.addView(panel)

        content.addView(

            label(
                "Автоматические спины пока учитываются отдельно. " +
                "Ставки, выплаты и бонусы автоматически не распознаются.",
                12f,
                muted
            )
        )

        updateAutomaticStats()
    }

    private fun requestCapture() {

        if (
            Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(
                android.Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {

            requestPermissions(

                arrayOf(
                    android.Manifest.permission.POST_NOTIFICATIONS
                ),

                701
            )

            return
        }

        openCaptureConsent()
    }

    private fun openCaptureConsent() {

        val manager =
            getSystemService(
                MediaProjectionManager::class.java
            )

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

        super.onActivityResult(
            requestCode,
            resultCode,
            data
        )

        if (requestCode != 702) return

        if (
            resultCode != RESULT_OK ||
            data == null
        ) {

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

            putExtra(
                "resultCode",
                resultCode
            )

            putExtra(
                "data",
                data
            )
        }

        try {

            if (Build.VERSION.SDK_INT >= 26) {

                startForegroundService(
                    serviceIntent
                )

            } else {

                startService(
                    serviceIntent
                )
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

        totalView = null
        sessionView = null
        stateView = null
        framesView = null
        analysisView = null
        errorsView = null
        colorsView = null
        eventView = null

        val root = LinearLayout(this).apply {

            orientation = LinearLayout.VERTICAL

            setBackgroundColor(dark)

            setPadding(
                dp(12),
                dp(8),
                dp(12),
                dp(8)
            )
        }

        root.setOnApplyWindowInsetsListener {

            view, insets ->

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

        content = LinearLayout(this).apply {

            orientation = LinearLayout.VERTICAL
        }

        scroll.addView(content)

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

            "Журнал" -> logPage()
        }

        val footer = LinearLayout(this).apply {

            orientation = LinearLayout.HORIZONTAL

            gravity = Gravity.CENTER

            setPadding(
                0,
                dp(5),
                0,
                0
            )
        }

        listOf(
            "Обзор",
            "Спины",
            "Бонусы",
            "Журнал"
        ).forEach { tab ->

            val b = Button(this).apply {

                text = tab

                textSize = 11f

                isAllCaps = false

                setPadding(0, 0, 0, 0)

                setTextColor(

                    if (page == tab) gold
                    else white
                )

                background = background(

                    if (page == tab) purple
                    else cardColor,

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

                    setMargins(
                        dp(3),
                        0,
                        dp(3),
                        0
                    )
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

        updateAutomaticStats()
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

            setPadding(
                dp(12),
                dp(14),
                dp(12),
                dp(14)
            )
        }

        banner.addView(

            label(
                "⚡ GATES OF OLYMPUS ⚡",
                14f,
                gold,
                true
            )
        )

        banner.addView(

            label(
                "SUPER SCATTER",
                13f,
                gold,
                true
            )
        )

        banner.addView(

            label(
                "OLYMPUS",
                30f,
                gold,
                true
            )
        )

        banner.addView(

            label(
                "TRACKER",
                20f,
                white,
                true
            )
        )

        banner.addView(

            label(
                "СТАТИСТИКА ИГРЫ • ТЕСТОВАЯ ВЕРСИЯ",
                10f,
                muted
            )
        )

        content.addView(banner)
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

                    Intent(
                        this,
                        ScreenCaptureService::class.java
                    )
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

                    try {

                        startService(

                            Intent(
                                this,
                                OverlayService::class.java
                            )
                        )

                    } catch (e: Exception) {

                        Toast.makeText(
                            this,
                            "Не удалось открыть окно",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        )

        content.addView(

            button("ЗАКРЫТЬ ПЛАВАЮЩЕЕ ОКНО") {

                stopService(

                    Intent(
                        this,
                        OverlayService::class.java
                    )
                )
            }
        )
    }

    private fun overview() {

        header()

        automaticStats()

        section("УПРАВЛЕНИЕ")

        controls()

        section("РУЧНАЯ СТАТИСТИКА")

        val bets =
            spins.sumOf { it.bet }

        val wins =
            spins.sumOf { it.win }

        val profit =
            wins - bets

        val rtp =
            if (bets > 0)
                wins / bets * 100
            else 0.0

        metricRow(

            card(
                "РУЧНЫЕ СПИНЫ",
                spins.size.toString()
            ),

            card(
                "СТАВКИ",
                "%.2f".format(bets)
            )
        )

        metricRow(

            card(
                "ВЫИГРЫШИ",
                "%.2f".format(wins)
            ),

            card(
                "РЕЗУЛЬТАТ",
                "%.2f".format(profit)
            )
        )

        metricRow(

            card(
                "RTP РУЧНЫХ СПИНОВ",

                if (bets > 0)
                    "%.2f%%".format(rtp)
                else
                    "—"
            ),

            card(
                "РУЧНЫЕ БОНУСЫ",
                bonuses.size.toString()
            )
        )

        section("ПОСЛЕДНИЕ РУЧНЫЕ СПИНЫ")

        if (spins.isEmpty()) {

            content.addView(

                label(
                    "Пока нет ручных записей",
                    14f,
                    muted
                )
            )
        }

        spins.takeLast(5)
            .reversed()
            .forEachIndexed { index, s ->

                content.addView(

                    card(

                        "Спин ${spins.size - index}",

                        "Ставка: ${s.bet} | Выигрыш: ${s.win}",

                        "Scatter: ${s.scatter} | " +
                        "x${s.multiplier} | " +
                        "Каскады: ${s.cascades}"
                    )
                )
            }
    }

    private fun spinPage() {

        header()

        automaticStats()

        section("РУЧНОЙ УЧЁТ СПИНОВ")

        val bet = field("Ставка")

        val win = field("Выигрыш")

        val scatter =
            field("Scatter: нет / 3 / 4 / 5")

        val mult =
            field("Множитель")

        val cascades =
            field("Количество каскадов")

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

                val b = bet.text.toString()
                    .replace(',', '.')
                    .toDoubleOrNull()

                val w = win.text.toString()
                    .replace(',', '.')
                    .toDoubleOrNull()

                if (
                    b == null ||
                    w == null ||
                    !b.isFinite() ||
                    !w.isFinite() ||
                    b < 0 ||
                    w < 0
                ) {

                    Toast.makeText(
                        this,
                        "Проверь ставку и выигрыш",
                        Toast.LENGTH_SHORT
                    ).show()

                    return@button
                }

                val m = mult.text.toString()
                    .replace(',', '.')
                    .toDoubleOrNull()
                    ?.takeIf {
                        it.isFinite() && it >= 0
                    } ?: 0.0

                spins.add(

                    Spin(

                        b,

                        w,

                        scatter.text.toString()
                            .ifBlank { "Нет" },

                        m,

                        (
                            cascades.text.toString()
                                .toIntOrNull() ?: 0
                        ).coerceAtLeast(0)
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

        section("ИСТОРИЯ РУЧНЫХ СПИНОВ")

        spins.reversed()
            .forEachIndexed { i, s ->

                content.addView(

                    card(

                        "Спин ${spins.size - i}",

                        "Ставка ${s.bet} | Выигрыш ${s.win}",

                        "Scatter: ${s.scatter} | " +
                        "x${s.multiplier} | " +
                        "Каскады: ${s.cascades}"
                    )
                )
            }
    }

    private fun bonusPage() {

        header()

        section("БОНУСНЫЕ ИГРЫ")

        content.addView(

            card(

                "АВТОМАТИЧЕСКОЕ РАСПОЗНАВАНИЕ",

                "В разработке",

                "Начальные 15 фриспинов и повторные " +
                "начисления по 5 пока учитываются вручную."
            )
        )

        section("РУЧНОЙ УЧЁТ БОНУСОВ")

        val type =
            field("Обычный бонус / Super Bonus")

        val initial =
            field("Начальные фриспины")

        val extra =
            field("Всего дополнительных фриспинов")

        val mult =
            field("Общий множитель")

        val payout =
            field("Итоговая выплата")

        val cost =
            field("Стоимость покупки бонуса")

        initial.setText("15")

        extra.setText("0")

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

                val p = payout.text.toString()
                    .replace(',', '.')
                    .toDoubleOrNull()

                val c = cost.text.toString()
                    .replace(',', '.')
                    .toDoubleOrNull() ?: 0.0

                if (
                    p == null ||
                    !p.isFinite() ||
                    !c.isFinite() ||
                    p < 0 ||
                    c < 0
                ) {

                    Toast.makeText(
                        this,
                        "Проверь выплату и стоимость",
                        Toast.LENGTH_SHORT
                    ).show()

                    return@button
                }

                val start =
                    initial.text.toString()
                        .toIntOrNull()

                val additional =
                    extra.text.toString()
                        .toIntOrNull()

                if (
                    start == null ||
                    additional == null ||
                    start < 0 ||
                    additional < 0
                ) {

                    Toast.makeText(
                        this,
                        "Проверь количество вращений",
                        Toast.LENGTH_SHORT
                    ).show()

                    return@button
                }

                val m = mult.text.toString()
                    .replace(',', '.')
                    .toDoubleOrNull()
                    ?.takeIf {
                        it.isFinite() && it >= 0
                    } ?: 0.0

                bonuses.add(

                    Bonus(

                        type.text.toString()
                            .ifBlank {
                                "Обычный бонус"
                            },

                        start,

                        additional,

                        m,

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

        bonuses.reversed()
            .forEachIndexed { i, b ->

                content.addView(

                    card(

                        "${b.type} №${bonuses.size - i}",

                        "Выплата: ${b.payout}",

                        "Фриспины: ${b.initial} + ${b.extra} | " +
                        "x${b.multiplier} | " +
                        "Покупка: ${b.cost}"
                    )
                )
            }
    }

    private fun readLog(): String {

        return try {

            val file = File(
                filesDir,
                "capture_log.txt"
            )

            if (!file.exists()) {

                "Журнал пока пуст"

            } else {

                file.readLines()
                    .takeLast(150)
                    .joinToString("\n")
                    .ifBlank {
                        "Журнал пока пуст"
                    }
            }

        } catch (e: Exception) {

            "Ошибка чтения журнала: ${e.message}"
        }
    }

    private fun logPage() {

        header()

        section("ДИАГНОСТИЧЕСКИЙ ЖУРНАЛ")

        automaticStats()

        val logText = label(

            readLog(),

            11f,

            white
        ).apply {

            typeface = Typeface.MONOSPACE

            setTextIsSelectable(true)

            background = background(
                cardColor,
                12,
                purple
            )

            setPadding(
                dp(10),
                dp(10),
                dp(10),
                dp(10)
            )
        }

        content.addView(

            button("ОБНОВИТЬ ЖУРНАЛ") {

                logText.text = readLog()
            }
        )

        content.addView(

            button("КОПИРОВАТЬ ЖУРНАЛ") {

                val clipboard =
                    getSystemService(
                        CLIPBOARD_SERVICE
                    ) as android.content.ClipboardManager

                clipboard.setPrimaryClip(

                    android.content.ClipData.newPlainText(

                        "Olympus Tracker",

                        readLog()
                    )
                )

                Toast.makeText(
                    this,
                    "Журнал скопирован",
                    Toast.LENGTH_SHORT
                ).show()
            }
        )

        content.addView(

            button("ПОДЕЛИТЬСЯ ЖУРНАЛОМ") {

                val intent = Intent(
                    Intent.ACTION_SEND
                ).apply {

                    type = "text/plain"

                    putExtra(
                        Intent.EXTRA_TEXT,
                        readLog()
                    )
                }

                startActivity(

                    Intent.createChooser(
                        intent,
                        "Журнал Olympus Tracker"
                    )
                )
            }
        )

        content.addView(

            label(

                "Последние 150 строк диагностического журнала",

                12f,

                muted
            )
        )

        content.addView(logText)
    }

    private fun saveData() {

        val s = JSONArray()

        spins.forEach {

            s.put(

                JSONObject().apply {

                    put("bet", it.bet)

                    put("win", it.win)

                    put("scatter", it.scatter)

                    put("multiplier", it.multiplier)

                    put("cascades", it.cascades)
                }
            )
        }

        val b = JSONArray()

        bonuses.forEach {

            b.put(

                JSONObject().apply {

                    put("type", it.type)

                    put("initial", it.initial)

                    put("extra", it.extra)

                    put("multiplier", it.multiplier)

                    put("payout", it.payout)

                    put("cost", it.cost)
                }
            )
        }

        prefs.edit()

            .putString(
                "spins",
                s.toString()
            )

            .putString(
                "bonuses",
                b.toString()
            )

            .apply()
    }

    private fun loadData() {

        spins.clear()

        bonuses.clear()

        try {

            val s = JSONArray(

                prefs.getString(
                    "spins",
                    "[]"
                )
            )

            for (i in 0 until s.length()) {

                val o = s.getJSONObject(i)

                spins.add(

                    Spin(

                        o.optDouble("bet", 0.0),

                        o.optDouble("win", 0.0),

                        o.optString("scatter"),

                        o.optDouble("multiplier", 0.0),

                        o.optInt("cascades")
                    )
                )
            }

            val b = JSONArray(

                prefs.getString(
                    "bonuses",
                    "[]"
                )
            )

            for (i in 0 until b.length()) {

                val o = b.getJSONObject(i)

                bonuses.add(

                    Bonus(

                        o.optString("type"),

                        o.optInt("initial"),

                        o.optInt("extra"),

                        o.optDouble("multiplier", 0.0),

                        o.optDouble("payout", 0.0),

                        o.optDouble("cost", 0.0)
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
