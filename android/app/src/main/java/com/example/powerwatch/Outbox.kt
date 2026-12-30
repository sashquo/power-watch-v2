package com.example.powerwatch

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

internal data class PendingEvent(val id: String, val payload: String)

internal class Outbox(private val context: Context, name: String = "powerwatch_outbox.db") :
    SQLiteOpenHelper(context, name, null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE outbox (id TEXT PRIMARY KEY, payload TEXT NOT NULL, created_at INTEGER NOT NULL)")
        onUpgrade(db, 1, 2)
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE outbox ADD COLUMN origin TEXT")
            db.execSQL("ALTER TABLE outbox ADD COLUMN rejected TEXT")
            db.execSQL("CREATE INDEX idx_outbox_delivery ON outbox(origin, rejected)")
            db.execSQL("DROP INDEX IF EXISTS idx_outbox_created")
        }
    }

    fun bindUnassigned(origin: String) {
        writableDatabase.execSQL("UPDATE outbox SET origin=? WHERE origin IS NULL", arrayOf(origin))
    }

    fun add(event: PendingEvent, origin: String? = SensorConfig.originOf(Settings.url(context))) {
        val content = ContentValues().apply {
            put("id", event.id); put("payload", event.payload)
            put("origin", origin)
            put("created_at", System.currentTimeMillis())
        }
        val db = writableDatabase
        val row = db.insertWithOnConflict("outbox", null, content, SQLiteDatabase.CONFLICT_IGNORE)
        if (row == -1L) {
            val existing = db.rawQuery("SELECT payload FROM outbox WHERE id = ?", arrayOf(event.id)).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
            check(existing == event.payload) { "Could not store the complete event" }
        }
    }
    fun read(limit: Int = 50, origin: String? = null): List<PendingEvent> {
        val rows = mutableListOf<PendingEvent>()
        // rowid preserves insertion order even when the phone's wall clock is corrected.
        val filter = if (origin == null) "" else " AND origin=?"
        val args = listOfNotNull(origin, limit.toString()).toTypedArray()
        readableDatabase.rawQuery("SELECT id,payload FROM outbox WHERE rejected IS NULL$filter ORDER BY rowid LIMIT ?", args).use { c ->
            while (c.moveToNext()) rows += PendingEvent(c.getString(0),c.getString(1))
        }
        return rows
    }
    fun quarantine(event: PendingEvent, reason: String) {
        val values = ContentValues().apply { put("rejected", reason) }
        check(writableDatabase.update("outbox", values, "id=? AND payload=?", arrayOf(event.id, event.payload)) == 1)
    }

    fun rejectedCount(): Long = readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM outbox WHERE rejected IS NOT NULL", null
    ).use { it.moveToFirst(); it.getLong(0) }

    fun remove(events: List<PendingEvent>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            events.forEach { db.delete("outbox", "id=?", arrayOf(it.id)) }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun count(): Long {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM outbox WHERE rejected IS NULL", null).use { c ->
            return if(c.moveToFirst()) c.getLong(0) else 0L
        }
    }
    fun hasPending(origin: String? = null): Boolean {
        val filter = if (origin == null) "" else " AND origin=?"
        return readableDatabase.rawQuery("SELECT 1 FROM outbox WHERE rejected IS NULL$filter LIMIT 1",
            origin?.let { arrayOf(it) }).use { it.moveToFirst() }
    }
}
