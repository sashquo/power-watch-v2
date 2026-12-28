package com.example.powerwatch

/** Debounce uses monotonic time; event time is the first stable observation's wall time. */
internal class PowerDetector(private val debounceMs: Long=12_000) {
    data class Event(val kind: String,val on: Boolean,val observedAt: Long)
    var confirmed: Boolean?=null; private set
    private var pending: Boolean?=null
    private var pendingElapsed=0L
    private var pendingWall=0L
    fun reset() {
        confirmed = null
        pending = null
        pendingElapsed = 0L
        pendingWall = 0L
    }
    fun confirmationDelay(elapsed: Long): Long =
        (debounceMs - (elapsed - pendingElapsed)).coerceAtLeast(1L)
    fun observe(on: Boolean,elapsed: Long,wall: Long): Event? {
        if(confirmed==null) { confirmed=on;return Event("startup",on,wall) }
        if(on==confirmed) { pending=null;return null }
        if(pending!=on) { pending=on;pendingElapsed=elapsed;pendingWall=wall;return null }
        if(elapsed-pendingElapsed<debounceMs)return null
        confirmed=on;pending=null;return Event("transition",on,pendingWall)
    }
}
