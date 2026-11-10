package com.example.powerwatch

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

internal data class PendingEvent(val id: String, val payload: String)

internal class Outbox(context: Context) : SQLiteOpenHelper(context, "powerwatch_outbox.db", null, 1) {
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
        writableDatabase.insertWithOnConflict("outbox", null, content, SQLiteDatabase.CONFLICT_IGNORE)
    }
    fun read(limit: Int = 50): List<PendingEvent> {
        val rows = mutableListOf<PendingEvent>()
        readableDatabase.rawQuery("SELECT id,payload FROM outbox ORDER BY created_at,id LIMIT ?", arrayOf(limit.toString())).use { c ->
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
}
