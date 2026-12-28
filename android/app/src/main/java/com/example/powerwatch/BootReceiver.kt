package com.example.powerwatch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.Instant
import android.util.Log

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> MonitorService.FROM_BOOT
            Intent.ACTION_MY_PACKAGE_REPLACED -> MonitorService.FROM_UPDATE
            else -> return
        }
        if (Settings.prefs(context).getBoolean(EcoFlowMonitorService.ENABLED, false)) {
            EcoFlowMonitorService.start(context)
        }
        if (!Settings.enabled(context)) return
        try {
            Settings.prefs(context).edit().putString("boot_requested_at", Instant.now().toString())
                .putString("boot_status", "requested").apply()
            context.startForegroundService(Intent(context, MonitorService::class.java).setAction(action))
        } catch (e: Exception) {
            // Android 15/LineageOS may restrict background FGS starts: must test on-device.
            Log.e("PowerWatch", "FGS boot start failed: ${e.javaClass.simpleName}")
            Settings.prefs(context).edit().putString("boot_status", "failed").apply()
        }
    }
}
