package com.example.powerwatch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED || !Settings.enabled(context)) return
        if (Settings.url(context).isBlank() || Settings.token(context).isBlank()) return
        try {
            context.startForegroundService(Intent(context,MonitorService::class.java))
        } catch (e: Exception) {
            // Android 15/LineageOS may restrict background FGS starts: must test on-device.
            Log.e("PowerWatch", "FGS boot start failed: ${e.javaClass.simpleName}")
            Settings.setReport(context, "Boot start failed: ${e.javaClass.simpleName}")
        }
    }
}
