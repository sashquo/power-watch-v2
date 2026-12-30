package com.example.powerwatch

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

internal fun kyivZone(resolve: (String) -> ZoneId = ZoneId::of): ZoneId =
    runCatching { resolve("Europe/Kyiv") }.getOrNull()
        ?: runCatching { resolve("Europe/Kiev") }.getOrNull() ?: ZoneOffset.UTC

private val displayZone = kyivZone()
private val displayTime = DateTimeFormatter.ofPattern("dd.MM · HH:mm:ss")

internal fun timeLabel(iso: String?): String =
    iso?.let {
        runCatching {
            Instant.parse(it).atZone(displayZone).format(displayTime) +
                if (displayZone == ZoneOffset.UTC) " UTC" else ""
        }.getOrNull()
    } ?: "—"

internal fun showManualResult(finished: Instant?, sent: String?): Boolean {
    val lastAck = runCatching { Instant.parse(sent) }.getOrNull() ?: return true
    return finished != null && finished >= lastAck
}

internal fun stationSummary(status: String, observed: Long, percent: Int, now: Long): String {
    if (percent !in 0..100 || observed <= 0) return status
    val reading = "$percent% · ${timeLabel(Instant.ofEpochMilli(observed).toString())}"
    return when {
        status != EcoFlowMonitorService.CHARGE_READ -> "$status · останній замір $reading"
        now < observed -> "Перевір час телефона · останній замір $reading"
        now - observed > EcoFlowMonitorService.FRESH_MS -> "Дані застаріли · останній замір $reading"
        else -> reading
    }
}
