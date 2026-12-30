package com.example.powerwatch

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner

class LabRunner : AndroidJUnitRunner() {
    override fun onCreate(arguments: Bundle?) {
        check(targetContext.packageName == "com.example.powerwatch.lab")
        check(targetContext.checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_DENIED)
        check(Build.MODEL.contains("sdk_gphone") || Build.HARDWARE in setOf("goldfish", "ranchu")) {
            "Use a disposable Android emulator for Sensor instrumentation."
        }
        super.onCreate(arguments)
    }
}

internal fun Settings.configure(ctx: Context, url: String, token: String, enabled: Boolean = true) {
    check(ctx.packageName == "com.example.powerwatch.lab")
    check(verifyConnection(ctx, url, token) { SensorReply(422, null, "invalid_events") }.saved)
    check(prefs(ctx).edit().putBoolean("enabled", enabled).commit())
}
