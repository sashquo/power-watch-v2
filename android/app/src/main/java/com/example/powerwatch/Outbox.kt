package com.example.powerwatch

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

internal data class PendingEvent(val id: String, val payload: String)

internal class Outbox(context: Context, name: String = "powerwatch_outbox.db") :
    SQLiteOpenHelper(context, name, null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE outbox (id TEXT PRIMARY KEY, payload TEXT NOT NULL, created_at INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX idx_outbox_created ON outbox(created_at)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    fun add(event: PendingEvent) {
        val content = ContentValues().apply {
            put("id", event.id); put("payload", event.payload)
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
    fun read(limit: Int = 50): List<PendingEvent> {
        val rows = mutableListOf<PendingEvent>()
        // rowid preserves insertion order even when the phone's wall clock is corrected.
        readableDatabase.rawQuery("SELECT id,payload FROM outbox ORDER BY rowid LIMIT ?", arrayOf(limit.toString())).use { c ->
            while (c.moveToNext()) rows += PendingEvent(c.getString(0),c.getString(1))
        }
        return rows
    }
    fun remove(events: List<PendingEvent>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            events.forEach { db.delete("outbox", "id=?", arrayOf(it.id)) }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun count(): Long {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM outbox", null).use { c ->
            return if(c.moveToFirst()) c.getLong(0) else 0L
        }
    }
    fun hasPending(): Boolean = readableDatabase.rawQuery("SELECT 1 FROM outbox LIMIT 1", null).use {
        it.moveToFirst()
    }
}
