package io.github.rgoogoonani.wgclient.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Plain SQLite: three small tables, no annotation processing. Every write
 * bumps [changes] so repositories can re-query reactively.
 */
class Db(context: Context, name: String? = "wgclient.db") : SQLiteOpenHelper(context, name, null, VERSION) {

    private val _changes = MutableStateFlow(0L)
    val changes: StateFlow<Long> = _changes.asStateFlow()

    fun touch() = _changes.update { it + 1 }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE configs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                protocol TEXT NOT NULL,
                body TEXT NOT NULL,
                username TEXT,
                password TEXT,
                created INTEGER NOT NULL,
                sort INTEGER NOT NULL DEFAULT 0,
                favorite INTEGER NOT NULL DEFAULT 0,
                subscription_id INTEGER REFERENCES subscriptions(id) ON DELETE SET NULL,
                cap_bytes INTEGER,
                last_ms REAL,
                last_jitter REAL,
                last_loss REAL,
                last_at INTEGER,
                last_error TEXT
            )"""
        )
        db.execSQL(
            """CREATE TABLE subscriptions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                url TEXT NOT NULL UNIQUE,
                updated_at INTEGER,
                last_error TEXT
            )"""
        )
        db.execSQL(
            """CREATE TABLE usage (
                config_id INTEGER NOT NULL REFERENCES configs(id) ON DELETE CASCADE,
                bucket INTEGER NOT NULL,
                rx INTEGER NOT NULL,
                tx INTEGER NOT NULL,
                PRIMARY KEY (config_id, bucket)
            ) WITHOUT ROWID"""
        )
        db.execSQL(
            """CREATE TABLE usage_daily (
                config_id INTEGER NOT NULL REFERENCES configs(id) ON DELETE CASCADE,
                day INTEGER NOT NULL,
                rx INTEGER NOT NULL,
                tx INTEGER NOT NULL,
                PRIMARY KEY (config_id, day)
            ) WITHOUT ROWID"""
        )
        db.execSQL("CREATE INDEX usage_bucket ON usage(bucket)")
        db.execSQL("CREATE INDEX usage_daily_day ON usage_daily(day)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Version 1 is the first schema; future migrations go here, step by step.
    }

    inline fun <T> write(block: SQLiteDatabase.() -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val r = db.block()
            db.setTransactionSuccessful()
            return r
        } finally {
            db.endTransaction()
            touch()
        }
    }

    companion object {
        const val VERSION = 1
    }
}

internal fun Cursor.str(col: String): String? = getColumnIndexOrThrow(col).let { if (isNull(it)) null else getString(it) }
internal fun Cursor.long(col: String): Long? = getColumnIndexOrThrow(col).let { if (isNull(it)) null else getLong(it) }
internal fun Cursor.dbl(col: String): Double? = getColumnIndexOrThrow(col).let { if (isNull(it)) null else getDouble(it) }

internal inline fun <T> Cursor.mapAll(f: (Cursor) -> T): List<T> = use {
    val out = ArrayList<T>(count)
    while (moveToNext()) out += f(this)
    out
}

internal fun values(vararg pairs: Pair<String, Any?>) = ContentValues().apply {
    for ((k, v) in pairs) when (v) {
        null -> putNull(k)
        is String -> put(k, v)
        is Long -> put(k, v)
        is Int -> put(k, v)
        is Double -> put(k, v)
        is Boolean -> put(k, if (v) 1 else 0)
        else -> error("unsupported $k")
    }
}
