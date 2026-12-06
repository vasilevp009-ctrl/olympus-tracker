package com.olympus.tracker

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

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
        // Future migrations will preserve existing data.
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

    fun saveSpin(
        sessionId: Long,
        spinNumber: Long,
        duration: Long,
        endedAt: Long = System.currentTimeMillis()
    ): Long {

        require(sessionId > 0L)
        require(spinNumber > 0L)
        require(duration >= 0L)

        val db = writableDatabase

        db.beginTransaction()

        try {

            val values = ContentValues().apply {
                put("session_id", sessionId)
                put("spin_number", spinNumber)
                put("started_at", endedAt - duration)
                put("ended_at", endedAt)
                put("duration_ms", duration)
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

            db.setTransactionSuccessful()

            return id

        } finally {
            db.endTransaction()
        }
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
