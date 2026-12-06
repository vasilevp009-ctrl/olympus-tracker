package com.olympus.tracker

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.os.*
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private val gold = Color.rgb(239, 190, 83)
    private val purple = Color.rgb(105, 65, 165)
    private val dark = Color.rgb(18, 15, 31)
    private val cardColor = Color.rgb(37, 29, 55)
    private val white = Color.WHITE
    private val muted = Color.rgb(190, 180, 205)
    private val green = Color.rgb(76, 230, 130)
    private val red = Color.rgb(255, 95, 95)

    private val prefs by lazy {
        getSharedPreferences("olympus_data", MODE_PRIVATE)
    }

    private val livePrefs by lazy {
        getSharedPreferences("olympus_live", MODE_PRIVATE)
    }

    private val autoPrefs by lazy {
        getSharedPreferences("olympus_auto", MODE_PRIVATE)
    }

    private val storage by lazy {
        SessionStorage(this)
    }

    private var page = "Обзор"
    private var journalTab = "Общая"
    private var period = "День"
    private var selectedSession = 0L

    private lateinit var content: LinearLayout

    private var sessionView: TextView? = null
    private var stateView: TextView? = null
    private var diagnosticView: TextView? = null
    private var totalView: TextView? = null

    private val handler = Handler(Looper.getMainLooper())

    private val updateTask = object : Runnable {
        override fun run() {
            updateLive()
            handler.postDelayed(this, 500L)
        }
    }

    data class Session(
        val id: Long,
        val started: Long,
        val ended: Long?,
        val status: String,
        val mode: String,
        val currency: String?,
        val startBalance: String?,
        val endBalance: String?,
        val deposits: String?,
        val withdrawals: String?,
        val spins: Long
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = dark
        window.navigationBarColor = dark
        window.decorView.systemUiVisibility = 0

        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        }

        showApp()
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(updateTask)
        updateLive()
        handler.post(updateTask)
    }

    override fun onPause() {
        handler.removeCallbacks(updateTask)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(updateTask)
        storage.close()
        super.onDestroy()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun bg(
        color: Int,
        radius: Int = 14,
        stroke: Int = 0
    ): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (stroke != 0) setStroke(dp(1), stroke)
        }
    }

    private fun label(
        value: String,
        size: Float = 15f,
        color: Int = white,
        bold: Boolean = false
    ): TextView {
        return TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(6), dp(5), dp(6), dp(5))
        }
    }

    private fun button(
        value: String,
        action: () -> Unit
    ): Button {
        return Button(this).apply {
            text = value
            textSize = 13f
            isAllCaps = false
            setTextColor(white)
            background = bg(purple, 12, gold)
            setPadding(dp(6), dp(8), dp(6), dp(8))
            setOnClickListener { action() }
        }
    }

    private fun field(hint: String): EditText {
        return EditText(this).apply {
            this.hint = hint
            setSingleLine(true)
            textSize = 15f
            setTextColor(white)
            setHintTextColor(muted)
            background = bg(cardColor, 12, purple)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
    }

    private fun add(view: View) {
        content.addView(
            view,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
        )
    }

    private fun section(value: String) {
        add(label(value, 18f, gold, true))
    }

    private fun note(value: String) {
        add(label(value, 13f, muted))
    }

    private fun card(
        title: String,
        value: String,
        subtitle: String = ""
    ): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg(cardColor, 16, purple)
            setPadding(dp(10), dp(9), dp(10), dp(9))

            addView(label(title, 12f, muted))
            addView(label(value, 21f, gold, true))

            if (subtitle.isNotBlank()) {
                addView(label(subtitle, 12f, muted))
            }
        }
    }

    private fun metric(
        title: String,
        value: String,
        subtitle: String = ""
    ) {
        add(card(title, value, subtitle))
    }

    private fun metricRow(
        a: LinearLayout,
        b: LinearLayout
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        listOf(a, b).forEach {
            row.addView(
                it,
                LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    setMargins(dp(3), 0, dp(3), 0)
                }
            )
        }

        add(row)
    }

    private fun tabs(
        values: List<String>,
        selected: String,
        action: (String) -> Unit
    ): LinearLayout {

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        values.forEach { value ->

            val b = Button(this).apply {
                text = value
                textSize = 11f
                isAllCaps = false
                setPadding(0, 0, 0, 0)
                setTextColor(
                    if (value == selected) gold else white
                )
                background = bg(
                    if (value == selected) purple
                    else cardColor,
                    10
                )
                setOnClickListener { action(value) }
            }

            row.addView(
                b,
                LinearLayout.LayoutParams(
                    0,
                    dp(46),
                    1f
                ).apply {
                    setMargins(dp(2), dp(2), dp(2), dp(2))
                }
            )
        }

        return row
    }

    private fun showApp() {

        sessionView = null
        stateView = null
        diagnosticView = null
        totalView = null

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(dark)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }

        root.setOnApplyWindowInsetsListener { view, insets ->

            if (Build.VERSION.SDK_INT >= 30) {

                val safe = insets.getInsets(
                    WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or
                    WindowInsets.Type.ime()
                )

                view.setPadding(
                    dp(10) + safe.left,
                    dp(8) + safe.top,
                    dp(10) + safe.right,
                    dp(8) + safe.bottom
                )
            }

            insets
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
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

        root.addView(
            tabs(
                listOf("Обзор", "Спины", "Бонусы"),
                page
            ) {
                page = it
                selectedSession = 0L
                showApp()
            }
        )

        root.addView(
            tabs(
                listOf("Журнал", "Аналитика", "Финансы"),
                page
            ) {
                page = it
                selectedSession = 0L
                showApp()
            }
        )

        setContentView(root)
        root.requestApplyInsets()

        header()

        try {

            when (page) {
                "Обзор" -> overview()
                "Спины" -> spinPage()
                "Бонусы" -> bonusPage()
                "Журнал" -> journalPage()
                "Аналитика" -> analyticsPage()
                "Финансы" -> financePage()
            }

        } catch (e: Exception) {

            note(
                "Ошибка чтения данных: " +
                    (e.message ?: "Неизвестная ошибка")
            )

            add(button("Обновить") { showApp() })
        }

        updateLive()
    }

    private fun header() {

        val banner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = bg(
                Color.rgb(43, 27, 68),
                20,
                gold
            )
            setPadding(dp(8), dp(10), dp(8), dp(10))
        }

        banner.addView(
            label("⚡ GATES OF OLYMPUS ⚡", 13f, gold, true)
        )

        banner.addView(
            label("SUPER SCATTER", 12f, gold, true)
        )

        banner.addView(
            label("OLYMPUS TRACKER", 24f, white, true)
        )

        add(banner)
    }

    private fun updateLive() {

        val data = livePrefs.all

        val running = data["running"] as? Boolean ?: false
        val updated = (data["updatedAt"] as? Number)
            ?.toLong() ?: 0L

        val active = running &&
            updated > 0L &&
            SystemClock.elapsedRealtime() - updated in 0L..3000L

        val spins = (data["spins"] as? Number)
            ?.toLong() ?: 0L

        val state = data["state"] as? String ?: "Ожидание"

        sessionView?.text = spins.toString()

        totalView?.text = autoPrefs.getLong(
            "totalSpins", 0L
        ).toString()

        stateView?.text = when {
            active -> "● $state"
            running -> "● Нет новых данных"
            else -> "● Захват остановлен"
        }

        stateView?.setTextColor(
            if (active) green
            else if (running) red
            else muted
        )

        diagnosticView?.text =
            "Кадры: ${data["frames"] ?: 0}\n" +
            "Анализ: ${data["analysis"] ?: 0}\n" +
            "R: ${data["red"] ?: 0}%   " +
            "W: ${data["white"] ?: 0}%\n" +
            "Ошибки: ${data["errors"] ?: 0}\n" +
            "ID сессии: ${data["sessionId"] ?: 0}\n" +
            "Записано в БД: ${data["savedSpins"] ?: 0}\n" +
            "Ошибки БД: ${data["storageErrors"] ?: 0}\n" +
            "${data["lastEvent"] ?: "Нет событий"}"
    }

    private fun overview() {

        section("ТЕКУЩАЯ СЕССИЯ")

        val spinCard = card("РАСПОЗНАНО СПИНОВ", "0")

        sessionView = spinCard.getChildAt(1) as TextView
        sessionView?.setTextColor(green)

        add(spinCard)

        stateView = label("Ожидание", 15f, muted, true)
        add(stateView!!)

        metricRow(
            card("СУММА СТАВОК", "—"),
            card("СУММА ВЫПЛАТ", "—")
        )

        metricRow(
            card("РЕЗУЛЬТАТ", "—"),
            card("RTP", "—")
        )

        metricRow(
            card("БОНУСЫ", "—"),
            card("МНОЖИТЕЛИ", "—")
        )

        note("— означает, что показатель пока не распознан.")

        section("УПРАВЛЕНИЕ")

        add(button("▶ НАЧАТЬ ЗАХВАТ ЭКРАНА") {
            requestCapture()
        })

        add(button("■ ОСТАНОВИТЬ ЗАХВАТ") {
            stopService(
                Intent(this, ScreenCaptureService::class.java)
            )
        })

        add(button("Обновить статистику") {
            showApp()
        })

        note(
            "Подробная история находится в журнале. " +
            "Тестирование распознавания — в деморежиме."
        )
    }

    private fun readSessions(): List<Session> {

        val result = mutableListOf<Session>()

        val sql = """
            SELECT s.id, s.started_at, s.ended_at,
                   s.status, s.mode, s.currency,
                   s.start_balance, s.end_balance,
                   s.deposits, s.withdrawals,
                   (SELECT COUNT(*) FROM spins p
                    WHERE p.session_id = s.id)
            FROM sessions s
            ORDER BY s.id DESC
        """.trimIndent()

        storage.readableDatabase.rawQuery(
            sql, null
        ).use { c ->

            while (c.moveToNext()) {

                result.add(
                    Session(
                        c.getLong(0),
                        c.getLong(1),
                        if (c.isNull(2)) null else c.getLong(2),
                        c.getString(3),
                        c.getString(4),
                        if (c.isNull(5)) null else c.getString(5),
                        if (c.isNull(6)) null else c.getString(6),
                        if (c.isNull(7)) null else c.getString(7),
                        if (c.isNull(8)) null else c.getString(8),
                        if (c.isNull(9)) null else c.getString(9),
                        c.getLong(10)
                    )
                )
            }
        }

        return result
    }

    private fun date(value: Long): String =
        SimpleDateFormat(
            "dd.MM.yyyy HH:mm:ss",
            Locale.getDefault()
        ).format(Date(value))

    private fun duration(ms: Long): String {

        val seconds = ms.coerceAtLeast(0L) / 1000L

        return String.format(
            Locale.US,
            "%02d:%02d:%02d",
            seconds / 3600,
            seconds % 3600 / 60,
            seconds % 60
        )
    }

    private fun status(value: String): String =
        when (value) {
            "active" -> "Не закрыта"
            "completed" -> "Завершена"
            "interrupted" -> "Прервана"
            else -> value
        }

    private fun mode(value: String): String =
        when (value) {
            "demo" -> "Демо"
            "real" -> "Реальные средства"
            else -> "Не определён"
        }

    private fun journalPage() {

        section("ЖУРНАЛ")

        add(
            tabs(
                listOf("Общая", "Сессии", "Диагностика"),
                journalTab
            ) {
                journalTab = it
                selectedSession = 0L
                showApp()
            }
        )

        when (journalTab) {
            "Общая" -> totalPage()
            "Сессии" -> sessionsPage()
            "Диагностика" -> diagnosticsPage()
        }
    }

    private fun totalPage() {

        val totalCard = card("ВСЕГО РАСПОЗНАНО СПИНОВ", "0")

        totalView = totalCard.getChildAt(1) as TextView
        totalView?.setTextColor(green)

        add(totalCard)

        val saved = storage.getTotalSpins()

        metricRow(
            card("СПИНОВ В БАЗЕ", saved.toString()),
            card(
                "СЕССИЙ В БАЗЕ",
                storage.getTotalSessions().toString()
            )
        )

        val total = autoPrefs.getLong("totalSpins", 0L)

        metric(
            "СПИНЫ БЕЗ ПОДРОБНОЙ ИСТОРИИ",
            (total - saved).coerceAtLeast(0L).toString()
        )

        note(
            "Старый накопительный счётчик сохранён. " +
            "Подробная история ведётся с момента " +
            "подключения базы данных."
        )

        section("РУЧНЫЕ ЗАПИСИ")

        val spins = readManual("spins")
        val bonuses = readManual("bonuses")

        metricRow(
            card("РУЧНЫЕ СПИНЫ", spins.length().toString()),
            card("РУЧНЫЕ БОНУСЫ", bonuses.length().toString())
        )

        var bets = 0.0
        var wins = 0.0

        for (i in 0 until spins.length()) {
            val s = spins.getJSONObject(i)
            bets += s.optDouble("bet", 0.0)
            wins += s.optDouble("win", 0.0)
        }

        metricRow(
            card("РУЧНЫЕ СТАВКИ", money(bets)),
            card("РУЧНЫЕ ВЫПЛАТЫ", money(wins))
        )

        metricRow(
            card("РУЧНОЙ РЕЗУЛЬТАТ", money(wins - bets)),
            card(
                "РУЧНОЙ RTP",
                if (bets > 0)
                    money(wins / bets * 100) + "%"
                else "—"
            )
        )

        note("Ручные и автоматические записи не суммируются.")
    }

    private fun sessionsPage() {

        add(button("Обновить список") { showApp() })

        val sessions = readSessions()

        if (selectedSession > 0L) {

            val session = sessions.firstOrNull {
                it.id == selectedSession
            }

            if (session != null) {
                sessionDetails(session)
                return
            }
        }

        if (sessions.isEmpty()) {
            note("Сохранённых сессий пока нет.")
        }

        sessions.forEach { s ->

            val item = card(
                "СЕССИЯ №${s.id} • ${status(s.status)}",
                "${s.spins} спинов",
                "${date(s.started)}\n" +
                "Режим: ${mode(s.mode)}\n" +
                "Нажми для подробной статистики"
            )

            item.setOnClickListener {
                selectedSession = s.id
                showApp()
            }

            add(item)
        }
    }

    private fun sessionDetails(s: Session) {

        add(button("← Все сессии") {
            selectedSession = 0L
            showApp()
        })

        section("СЕССИЯ №${s.id}")

        metric("СТАТУС", status(s.status))
        metric("НАЧАЛО", date(s.started))

        metric(
            "ОКОНЧАНИЕ",
            s.ended?.let { date(it) } ?: "—"
        )

        metric(
            "ПРОДОЛЖИТЕЛЬНОСТЬ",
            s.ended?.let {
                duration(it - s.started)
            } ?: "—"
        )

        metricRow(
            card("СПИНЫ В БАЗЕ", s.spins.toString()),
            card("РЕЖИМ", mode(s.mode))
        )

        metricRow(
            card("НАЧАЛЬНЫЙ БАЛАНС", s.startBalance ?: "—"),
            card("КОНЕЧНЫЙ БАЛАНС", s.endBalance ?: "—")
        )

        metricRow(
            card("СТАВКИ", "—"),
            card("ВЫПЛАТЫ", "—")
        )

        section("ИСТОРИЯ ВРАЩЕНИЙ")

        showStoredSpins(s.id)
    }

    private fun showStoredSpins(sessionId: Long) {

        if (sessionId <= 0L) {
            note("Нет выбранной сессии.")
            return
        }

        storage.readableDatabase.rawQuery(
            """
                SELECT spin_number, ended_at, duration_ms,
                       bet, win, scatter_count,
                       multiplier, cascades
                FROM spins
                WHERE session_id = ?
                ORDER BY spin_number DESC
                LIMIT 200
            """.trimIndent(),
            arrayOf(sessionId.toString())
        ).use { c ->

            if (c.count == 0) {
                note("В этой сессии пока нет записей.")
            }

            while (c.moveToNext()) {

                fun value(index: Int): String =
                    if (c.isNull(index)) "—"
                    else c.getString(index)

                metric(
                    "СПИН №${c.getLong(0)}",
                    date(c.getLong(1)),
                    "Длительность: ${c.getLong(2)} мс\n" +
                    "Ставка: ${value(3)} | Выплата: ${value(4)}\n" +
                    "Scatter: ${value(5)} | x: ${value(6)}\n" +
                    "Каскады: ${value(7)}"
                )
            }
        }

        note("Показано до 200 последних записей сессии.")
    }

    private fun readLog(): String {

        return try {

            val file = File(filesDir, "capture_log.txt")

            if (!file.exists()) {
                "Журнал пока пуст"
            } else {
                file.readLines()
                    .takeLast(150)
                    .joinToString("\n")
                    .ifBlank { "Журнал пока пуст" }
            }

        } catch (e: Exception) {
            "Ошибка чтения: ${e.message}"
        }
    }

    private fun diagnosticsPage() {

        section("ДИАГНОСТИКА ЗАХВАТА")

        diagnosticView = label("", 13f, white)
        add(diagnosticView!!)

        val log = label(readLog(), 11f, white).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            background = bg(cardColor, 12, purple)
        }

        add(button("Обновить журнал") {
            log.text = readLog()
            updateLive()
        })

        add(button("Копировать журнал") {

            val clipboard = getSystemService(
                CLIPBOARD_SERVICE
            ) as android.content.ClipboardManager

            clipboard.setPrimaryClip(
                android.content.ClipData.newPlainText(
                    "Olympus Tracker",
                    readLog()
                )
            )

            toast("Журнал скопирован")
        })

        add(button("Поделиться журналом") {

            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, readLog())
            }

            startActivity(
                Intent.createChooser(intent, "Журнал")
            )
        })

        add(log)
    }

    private fun analyticsPage() {

        section("АНАЛИТИКА")

        add(
            tabs(
                listOf("Час", "День", "Неделя"),
                period
            ) {
                period = it
                showApp()
            }
        )

        add(
            tabs(
                listOf("Месяц", "Год", "Всё время"),
                period
            ) {
                period = it
                showApp()
            }
        )

        val now = System.currentTimeMillis()
        val cal = Calendar.getInstance()

        val count: Int
        val unit: Int
        val step: Int
        val pattern: String

        when (period) {

            "Час" -> {
                count = 6
                unit = Calendar.MINUTE
                step = 10
                pattern = "HH:mm"
                cal.add(unit, -count * step)
            }

            "Неделя" -> {
                count = 7
                unit = Calendar.DAY_OF_YEAR
                step = 1
                pattern = "dd.MM"
                cal.add(unit, -count)
            }

            "Месяц" -> {
                count = 6
                unit = Calendar.DAY_OF_YEAR
                step = 5
                pattern = "dd.MM"
                cal.add(unit, -count * step)
            }

            "Год" -> {
                count = 12
                unit = Calendar.MONTH
                step = 1
                pattern = "MM.yy"
                cal.add(unit, -count)
            }

            "Всё время" -> {

                metric(
                    "СПИНОВ В БАЗЕ",
                    storage.getTotalSpins().toString()
                )

                val sessions = readSessions().take(12).reversed()

                if (sessions.isEmpty()) {
                    note("Недостаточно данных.")
                } else {
                    addChart(
                        sessions.map { "№${it.id}" },
                        sessions.map { it.spins }
                    )
                    note("До 12 последних сессий.")
                }

                analyticsNote()
                return
            }

            else -> {
                count = 6
                unit = Calendar.HOUR_OF_DAY
                step = 4
                pattern = "HH:mm"
                cal.add(unit, -count * step)
            }
        }

        val labels = mutableListOf<String>()
        val values = mutableListOf<Long>()

        val format = SimpleDateFormat(
            pattern, Locale.getDefault()
        )

        for (i in 0 until count) {

            val from = cal.timeInMillis
            labels.add(format.format(Date(from)))

            cal.add(unit, step)

            val to = if (i == count - 1) now + 1L
                     else cal.timeInMillis

            values.add(
                storage.getSpinsForPeriod(from, to)
            )
        }

        metric("СПИНОВ ЗА ПЕРИОД", values.sum().toString())

        section("КОЛИЧЕСТВО ВРАЩЕНИЙ")

        addChart(labels, values)

        note(
            "Интервалы отсчитываются назад от текущего времени."
        )

        analyticsNote()
    }

    private fun analyticsNote() {

        section("ДРУГИЕ ПОКАЗАТЕЛИ")

        note(
            "Ставки, выплаты, Scatter, множители, " +
            "бонусы и каскады: ожидается подключение " +
            "автоматического распознавания."
        )

        note(
            "Графики отражают историю наблюдений, " +
            "а не вероятность будущего выигрыша."
        )
    }

    private fun addChart(
        labels: List<String>,
        values: List<Long>
    ) {

        val chart = object : View(this) {

            private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

            override fun onDraw(canvas: Canvas) {

                super.onDraw(canvas)

                if (values.isEmpty()) return

                val left = dp(32).toFloat()
                val top = dp(24).toFloat()
                val right = width - dp(10).toFloat()
                val bottom = height - dp(36).toFloat()

                val maxValue =
                    (values.maxOrNull() ?: 0L).coerceAtLeast(1L)

                val area = bottom - top
                val slot = (right - left) / values.size

                paint.textSize = dp(10).toFloat()
                paint.strokeWidth = 1f

                for (i in 0..4) {

                    val y = bottom - area * i / 4f

                    paint.color = purple
                    canvas.drawLine(left, y, right, y, paint)

                    paint.color = muted
                    paint.textAlign = Paint.Align.RIGHT

                    canvas.drawText(
                        (maxValue * i / 4L).toString(),
                        left - dp(4),
                        y + dp(3),
                        paint
                    )
                }

                values.forEachIndexed { index, value ->

                    val x = left + index * slot
                    val h = area * value.toFloat() /
                        maxValue.toFloat()

                    paint.color = gold

                    canvas.drawRect(
                        x + slot * 0.18f,
                        bottom - h,
                        x + slot * 0.82f,
                        bottom,
                        paint
                    )

                    paint.textAlign = Paint.Align.CENTER
                    paint.color = white

                    canvas.drawText(
                        value.toString(),
                        x + slot / 2f,
                        bottom - h - dp(5),
                        paint
                    )

                    paint.color = muted
                    paint.textSize = dp(9).toFloat()

                    canvas.drawText(
                        labels[index],
                        x + slot / 2f,
                        bottom + dp(17),
                        paint
                    )

                    paint.textSize = dp(10).toFloat()
                }
            }
        }

        chart.background = bg(cardColor, 12, purple)

        content.addView(
            chart,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(230)
            ).apply {
                bottomMargin = dp(8)
            }
        )
    }

    private fun financePage() {

        section("ФИНАНСОВЫЙ УЧЁТ")

        val sessions = readSessions()

        if (sessions.isEmpty()) {
            note("Сохранённых сессий пока нет.")
        }

        note(
            "Начальный и конечный баланс будут " +
            "распознаваться автоматически после " +
            "подключения финансового распознавания. " +
            "Пока их можно указать вручную."
        )

        sessions.forEach { s ->

            val start = s.startBalance?.toBigDecimalOrNull()
            val end = s.endBalance?.toBigDecimalOrNull()
            val deposits = s.deposits?.toBigDecimalOrNull()
            val withdrawals = s.withdrawals?.toBigDecimalOrNull()

            val result =
                if (
                    start != null &&
                    end != null &&
                    deposits != null &&
                    withdrawals != null
                ) {
                    (end - start - deposits + withdrawals)
                        .toPlainString()
                } else {
                    "—"
                }

            metric(
                "СЕССИЯ №${s.id} • ${mode(s.mode)}",
                "Результат: $result ${s.currency ?: ""}",
                "${date(s.started)}\n" +
                "Начало: ${s.startBalance ?: "—"}\n" +
                "Конец: ${s.endBalance ?: "—"}\n" +
                "Пополнения: ${s.deposits ?: "—"}\n" +
                "Выводы: ${s.withdrawals ?: "—"}"
            )

            add(button("Указать баланс №${s.id}") {
                editFinance(s)
            })
        }

        note(
            "Демо и реальные средства не объединяются. " +
            "Общий финансовый результат пока не рассчитывается."
        )
    }

    private fun editFinance(s: Session) {

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(dark)
        }

        val start = field("Начальный баланс")
        val end = field("Конечный баланс")
        val deposits = field("Пополнения, если нет — 0")
        val withdrawals = field("Выводы, если нет — 0")
        val currency = field("Валюта, например BYN")

        start.setText(s.startBalance ?: "")
        end.setText(s.endBalance ?: "")
        deposits.setText(s.deposits ?: "")
        withdrawals.setText(s.withdrawals ?: "")
        currency.setText(s.currency ?: "")

        val modes = listOf("unknown", "demo", "real")

        val spinner = Spinner(this)

        spinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            listOf(
                "Режим не определён",
                "Демо",
                "Реальные средства"
            )
        )

        spinner.setSelection(
            modes.indexOf(s.mode).coerceAtLeast(0)
        )

        listOf(
            start, end, deposits,
            withdrawals, currency, spinner
        ).forEach { panel.addView(it) }

        val scroll = ScrollView(this)
        scroll.addView(panel)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Финансы сессии №${s.id}")
            .setView(scroll)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить", null)
            .create()

        dialog.setOnShowListener {

            dialog.getButton(
                AlertDialog.BUTTON_POSITIVE
            ).setOnClickListener {

                val fields = listOf(
                    start, end, deposits, withdrawals
                )

                val numbers = fields.map {
                    it.text.toString()
                        .trim()
                        .replace(',', '.')
                }

                val invalid = numbers.any {

                    if (it.isBlank()) {
                        false
                    } else {
                        val n = it.toBigDecimalOrNull()
                        n == null || n.signum() < 0
                    }
                }

                if (invalid) {
                    toast("Проверь денежные значения")
                    return@setOnClickListener
                }

                try {

                    val values =
                        android.content.ContentValues()

                    val keys = listOf(
                        "start_balance",
                        "end_balance",
                        "deposits",
                        "withdrawals"
                    )

                    keys.forEachIndexed { i, key ->

                        if (numbers[i].isBlank()) {
                            values.putNull(key)
                        } else {
                            values.put(
                                key,
                                numbers[i].toBigDecimal()
                                    .toPlainString()
                            )
                        }
                    }

                    val cur = currency.text.toString()
                        .trim().uppercase(Locale.ROOT)

                    if (cur.isBlank()) {
                        values.putNull("currency")
                    } else {
                        values.put("currency", cur)
                    }

                    values.put(
                        "mode",
                        modes[spinner.selectedItemPosition]
                    )

                    storage.writableDatabase.update(
                        "sessions",
                        values,
                        "id = ?",
                        arrayOf(s.id.toString())
                    )

                    dialog.dismiss()
                    showApp()

                } catch (e: Exception) {
                    toast("Ошибка сохранения: ${e.message}")
                }
            }
        }

        dialog.show()
    }

    private fun readManual(key: String): JSONArray {

        return JSONArray(
            prefs.getString(key, "[]") ?: "[]"
        )
    }

    private fun saveManual(
        key: String,
        item: JSONObject
    ) {

        val array = readManual(key)
        array.put(item)

        prefs.edit()
            .putString(key, array.toString())
            .apply()
    }

    private fun number(field: EditText): Double? {

        return field.text.toString()
            .trim()
            .replace(',', '.')
            .toDoubleOrNull()
            ?.takeIf { it.isFinite() && it >= 0.0 }
    }

    private fun money(value: Double): String =
        String.format(Locale.US, "%.2f", value)

    private fun toast(value: String) {
        Toast.makeText(
            this, value, Toast.LENGTH_SHORT
        ).show()
    }

    private fun spinPage() {

        section("СПИНЫ ТЕКУЩЕЙ СЕССИИ")

        val sessionId = livePrefs.getLong("sessionId", 0L)

        add(button("Обновить историю") { showApp() })

        showStoredSpins(sessionId)

        section("РУЧНОЙ УЧЁТ")

        val bet = field("Ставка")
        val win = field("Выигрыш")
        val scatter = field("Scatter")
        val mult = field("Множитель")
        val cascades = field("Количество каскадов")

        listOf(
            bet, win, scatter, mult, cascades
        ).forEach { add(it) }

        add(button("Сохранить ручной спин") {

            val b = number(bet)
            val w = number(win)

            if (b == null || w == null) {
                toast("Проверь ставку и выигрыш")
                return@button
            }

            saveManual(
                "spins",
                JSONObject().apply {
                    put("bet", b)
                    put("win", w)
                    put(
                        "scatter",
                        scatter.text.toString().ifBlank { "Нет" }
                    )
                    put("multiplier", number(mult) ?: 0.0)
                    put(
                        "cascades",
                        (cascades.text.toString()
                            .toIntOrNull() ?: 0).coerceAtLeast(0)
                    )
                }
            )

            showApp()
        })

        section("ИСТОРИЯ РУЧНЫХ СПИНОВ")

        val array = readManual("spins")

        for (i in array.length() - 1 downTo 0) {

            val s = array.getJSONObject(i)

            metric(
                "РУЧНОЙ СПИН №${i + 1}",
                "Ставка: ${s.optDouble("bet", 0.0)}",
                "Выплата: ${s.optDouble("win", 0.0)}\n" +
                "Scatter: ${s.optString("scatter")}\n" +
                "x${s.optDouble("multiplier", 0.0)} | " +
                "Каскады: ${s.optInt("cascades")}"
            )
        }
    }

    private fun bonusPage() {

        section("БОНУСНЫЕ ИГРЫ")

        note(
            "Автоматическое распознавание бонусов " +
            "пока не подключено."
        )

        section("РУЧНОЙ УЧЁТ БОНУСОВ")

        val type = field("Обычный бонус / Super Bonus")
        val initial = field("Начальные фриспины")
        val extra = field("Дополнительные фриспины")
        val mult = field("Общий множитель")
        val payout = field("Итоговая выплата")
        val cost = field("Стоимость покупки бонуса")

        initial.setText("15")
        extra.setText("0")

        listOf(
            type, initial, extra, mult, payout, cost
        ).forEach { add(it) }

        add(button("Сохранить бонус") {

            val p = number(payout)

            val c =
                if (cost.text.toString().isBlank()) 0.0
                else number(cost)

            val a = initial.text.toString().toIntOrNull()
            val e = extra.text.toString().toIntOrNull()

            if (
                p == null || c == null ||
                a == null || e == null ||
                a < 0 || e < 0
            ) {
                toast("Проверь параметры бонуса")
                return@button
            }

            saveManual(
                "bonuses",
                JSONObject().apply {
                    put(
                        "type",
                        type.text.toString()
                            .ifBlank { "Обычный бонус" }
                    )
                    put("initial", a)
                    put("extra", e)
                    put("multiplier", number(mult) ?: 0.0)
                    put("payout", p)
                    put("cost", c)
                }
            )

            showApp()
        })

        section("ИСТОРИЯ РУЧНЫХ БОНУСОВ")

        val array = readManual("bonuses")

        for (i in array.length() - 1 downTo 0) {

            val b = array.getJSONObject(i)

            metric(
                "${b.optString("type")} №${i + 1}",
                "Выплата: ${b.optDouble("payout", 0.0)}",
                "Фриспины: ${b.optInt("initial")} + " +
                "${b.optInt("extra")}\n" +
                "Множитель: x${b.optDouble("multiplier", 0.0)}\n" +
                "Стоимость: ${b.optDouble("cost", 0.0)}"
            )
        }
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

        val manager = getSystemService(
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
            requestCode, permissions, grantResults
        )

        if (requestCode == 701) {

            if (
                grantResults.firstOrNull() ==
                PackageManager.PERMISSION_GRANTED
            ) {
                openCaptureConsent()
            } else {
                toast("Разреши уведомления")
            }
        }
    }

    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {

        super.onActivityResult(
            requestCode, resultCode, data
        )

        if (requestCode != 702) return

        if (resultCode != RESULT_OK || data == null) {
            toast("Захват отменён")
            return
        }

        val intent = Intent(
            this,
            ScreenCaptureService::class.java
        ).apply {
            putExtra("resultCode", resultCode)
            putExtra("data", data)
        }

        try {

            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }

        } catch (e: Exception) {
            toast("Не удалось запустить захват")
        }
    }
}
