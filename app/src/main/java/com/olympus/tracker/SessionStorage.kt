
package com.olympus.tracker

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.math.BigDecimal

class SessionStorage(context: Context) :
    SQLiteOpenHelper(
        context.applicationContext,
        "olympus_sessions.db",
        null,
        1
    ) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {

        db.execSQL("""
            CREATE TABLE sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                started_at INTEGER NOT NULL,
                ended_at INTEGER,
                last_activity_at INTEGER NOT NULL,
                status TEXT NOT NULL DEFAULT 'active',
                mode TEXT NOT NULL DEFAULT 'unknown',
                currency TEXT,
                start_balance TEXT,
                end_balance TEXT,
                deposits TEXT,
                withdrawals TEXT
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE spins (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL,
                spin_number INTEGER NOT NULL,
                started_at INTEGER NOT NULL,
                ended_at INTEGER NOT NULL,
                duration_ms INTEGER NOT NULL,
                bet TEXT,
                win TEXT,
                balance_before TEXT,
                balance_after TEXT,
                scatter_count INTEGER,
                cascades INTEGER,
                multiplier TEXT,
                is_free_spin INTEGER,
                UNIQUE(session_id, spin_number),
                FOREIGN KEY(session_id)
                    REFERENCES sessions(id)
                    ON DELETE CASCADE
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE bonuses (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL,
                started_at INTEGER NOT NULL,
                ended_at INTEGER,
                bonus_type TEXT,
                initial_spins INTEGER,
                extra_spins INTEGER,
                completed_spins INTEGER,
                multiplier TEXT,
                payout TEXT,
                purchase_cost TEXT,
                FOREIGN KEY(session_id)
                    REFERENCES sessions(id)
                    ON DELETE CASCADE
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE multipliers (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                spin_id INTEGER NOT NULL,
                detected_at INTEGER NOT NULL,
                value TEXT NOT NULL,
                FOREIGN KEY(spin_id)
                    REFERENCES spins(id)
                    ON DELETE CASCADE
            )
        """.trimIndent())

        db.execSQL("""
            CREATE INDEX idx_spins_time
            ON spins(ended_at)
        """.trimIndent())

        db.execSQL("""
            CREATE INDEX idx_spins_session
            ON spins(session_id)
        """.trimIndent())

        db.execSQL("""
            CREATE INDEX idx_sessions_time
            ON sessions(started_at)
        """.trimIndent())

        db.execSQL("""
            CREATE INDEX idx_bonuses_session
            ON bonuses(session_id)
        """.trimIndent())

        db.execSQL("""
            CREATE INDEX idx_multipliers_spin
            ON multipliers(spin_id)
        """.trimIndent())
    }

    override fun onUpgrade(
        db: SQLiteDatabase,
        oldVersion: Int,
        newVersion: Int
    ) {
        // Existing database is preserved.
    }

    fun startSession(
        mode: String = "unknown"
    ): Long {

        require(
            mode in setOf("demo", "real", "unknown")
        )

        val db = writableDatabase
        val now = System.currentTimeMillis()

        db.beginTransaction()

        try {

            db.execSQL("""
                UPDATE sessions
                SET status = 'interrupted',
                    ended_at = last_activity_at
                WHERE status = 'active'
            """.trimIndent())

            val values = ContentValues().apply {
                put("started_at", now)
                put("last_activity_at", now)
                put("status", "active")
                put("mode", mode)
            }

            val id = db.insertOrThrow(
                "sessions",
                null,
                values
            )

            db.setTransactionSuccessful()

            return id

        } finally {
            db.endTransaction()
        }
    }

    // V68: financial fields are optional.
    // Old saveSpin calls remain compatible.

    fun saveSpin(
        sessionId: Long,
        spinNumber: Long,
        duration: Long,
        endedAt: Long = System.currentTimeMillis(),
        bet: BigDecimal? = null,
        win: BigDecimal? = null,
        balanceBefore: BigDecimal? = null,
        balanceAfter: BigDecimal? = null,
        currency: String? = null
    ): Long {

        require(sessionId > 0L)
        require(spinNumber > 0L)
        require(duration >= 0L)

        val db = writableDatabase

        db.beginTransaction()

        try {

            checkCurrency(
                db,
                sessionId,
                currency
            )

            val values = ContentValues().apply {
                put("session_id", sessionId)
                put("spin_number", spinNumber)
                put("started_at", endedAt - duration)
                put("ended_at", endedAt)
                put("duration_ms", duration)

                putMoney("bet", bet)
                putMoney("win", win)
                putMoney("balance_before", balanceBefore)
                putMoney("balance_after", balanceAfter)
            }

            val id = db.insertOrThrow(
                "spins",
                null,
                values
            )

            val activity = ContentValues().apply {
                put("last_activity_at", endedAt)
            }

            val updated = db.update(
                "sessions",
                activity,
                "id = ? AND status = ?",
                arrayOf(
                    sessionId.toString(),
                    "active"
                )
            )

            check(updated == 1) {
                "Session is not active"
            }

            refreshSessionBalances(
                db,
                sessionId
            )

            db.setTransactionSuccessful()

            return id

        } finally {
            db.endTransaction()
        }
    }

    // V68: allows delayed OCR results to be
    // attached to an existing spin by its ID.

    fun updateSpinFinance(
        sessionId: Long,
        spinId: Long,
        bet: BigDecimal? = null,
        win: BigDecimal? = null,
        balanceBefore: BigDecimal? = null,
        balanceAfter: BigDecimal? = null,
        currency: String? = null
    ): Boolean {

        require(sessionId > 0L)
        require(spinId > 0L)

        val values = ContentValues().apply {
            putMoney("bet", bet)
            putMoney("win", win)
            putMoney("balance_before", balanceBefore)
            putMoney("balance_after", balanceAfter)
        }

        if (values.size() == 0) {
            return false
        }

        val db = writableDatabase

        db.beginTransaction()

        try {

            checkCurrency(
                db,
                sessionId,
                currency
            )

            val updated = db.update(
                "spins",
                values,
                "id = ? AND session_id = ?",
                arrayOf(
                    spinId.toString(),
                    sessionId.toString()
                )
            )

            if (updated != 1) {
                return false
            }

            refreshSessionBalances(
                db,
                sessionId
            )

            db.setTransactionSuccessful()

            return true

        } finally {
            db.endTransaction()
        }
    }

    private fun ContentValues.putMoney(
        column: String,
        value: BigDecimal?
    ) {

        if (
            value != null &&
            value >= BigDecimal.ZERO
        ) {
            put(
                column,
                value.toPlainString()
            )
        }
    }

    private fun checkCurrency(
        db: SQLiteDatabase,
        sessionId: Long,
        currency: String?
    ) {

        if (currency.isNullOrBlank()) {
            return
        }

        val existing = db.rawQuery(
            "SELECT currency FROM sessions WHERE id = ?",
            arrayOf(sessionId.toString())
        ).use { cursor ->

            check(cursor.moveToFirst()) {
                "Session not found"
            }

            cursor.getString(0)
        }

        check(
            existing == null ||
                existing == currency
        ) {
            "Currency conflict"
        }

        if (existing == null) {

            val values = ContentValues().apply {
                put("currency", currency)
            }

            db.update(
                "sessions",
                values,
                "id = ?",
                arrayOf(sessionId.toString())
            )
        }
    }

    private fun refreshSessionBalances(
        db: SQLiteDatabase,
        sessionId: Long
    ) {

        val args = arrayOf(
            sessionId.toString()
        )

        val startBalance = db.rawQuery(
            """
                SELECT balance_before
                FROM spins
                WHERE session_id = ?
                ORDER BY spin_number ASC
                LIMIT 1
            """.trimIndent(),
            args
        ).use { cursor ->

            if (cursor.moveToFirst()) {
                cursor.getString(0)
            } else {
                null
            }
        }

        val endBalance = db.rawQuery(
            """
                SELECT balance_after
                FROM spins
                WHERE session_id = ?
                ORDER BY spin_number DESC
                LIMIT 1
            """.trimIndent(),
            args
        ).use { cursor ->

            if (cursor.moveToFirst()) {
                cursor.getString(0)
            } else {
                null
            }
        }

        val values = ContentValues().apply {
            put("start_balance", startBalance)
            put("end_balance", endBalance)
        }

        db.update(
            "sessions",
            values,
            "id = ?",
            args
        )
    }

    fun finishSession(
        sessionId: Long
    ) {

        if (sessionId <= 0L) return

        val now = System.currentTimeMillis()

        val values = ContentValues().apply {
            put("ended_at", now)
            put("last_activity_at", now)
            put("status", "completed")
        }

        writableDatabase.update(
            "sessions",
            values,
            "id = ? AND status = ?",
            arrayOf(
                sessionId.toString(),
                "active"
            )
        )
    }

    fun getTotalSpins(): Long {

        return readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM spins",
            null
        ).use { cursor ->

            if (cursor.moveToFirst()) {
                cursor.getLong(0)
            } else {
                0L
            }
        }
    }

    fun getTotalSessions(): Long {

        return readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM sessions",
            null
        ).use { cursor ->

            if (cursor.moveToFirst()) {
                cursor.getLong(0)
            } else {
                0L
            }
        }
    }

    fun getSessionSpins(
        sessionId: Long
    ): Long {

        return readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM spins WHERE session_id = ?",
            arrayOf(sessionId.toString())
        ).use { cursor ->

            if (cursor.moveToFirst()) {
                cursor.getLong(0)
            } else {
                0L
            }
        }
    }

    fun getSpinsForPeriod(
        from: Long,
        to: Long
    ): Long {

        return readableDatabase.rawQuery(
            """
                SELECT COUNT(*) FROM spins
                WHERE ended_at >= ?
                AND ended_at < ?
            """.trimIndent(),
            arrayOf(
                from.toString(),
                to.toString()
            )
        ).use { cursor ->

            if (cursor.moveToFirst()) {
                cursor.getLong(0)
            } else {
                0L
            }
        }
    }
}
