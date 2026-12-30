package com.example.powerwatch

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Fallback for a failed outbox insert. Called under the capture/role lock.
 * Never let a later ON overtake a failed OFF. A crash after insertion but before
 * clearing the journal replays the original UUID and payload, which are idempotent.
 */
internal class CaptureJournal(context: Context, private val insert: (PendingEvent, String?) -> Unit) {
    private val prefs = context.getSharedPreferences("sensor_capture_recovery", Context.MODE_PRIVATE)
    val hasPending: Boolean get() = prefs.contains(EVENTS)

    fun save(event: PendingEvent, origin: String?): Boolean {
        if (drain() && runCatching { insert(event, origin) }.isSuccess) return true
        val rows = pending()
        rows.put(JSONObject().put("id", event.id).put("payload", event.payload).put("origin", origin))
        // Failed commits retain the in-process copy. The caller must report the storage fault either way.
        prefs.edit().putString(EVENTS, rows.toString()).commit()
        return false
    }

    fun drain(): Boolean {
        if (!hasPending) return true
        val rows = pending()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val event = PendingEvent(row.getString("id"), row.getString("payload"))
            val origin = row.opt("origin") as? String
            if (runCatching { insert(event, origin) }.isFailure) return false
        }
        return prefs.edit().remove(EVENTS).commit()
    }

    private fun pending() = JSONArray(prefs.getString(EVENTS, "[]"))
    private companion object { const val EVENTS = "events" }
}
