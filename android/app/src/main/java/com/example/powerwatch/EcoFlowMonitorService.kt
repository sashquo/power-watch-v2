package com.example.powerwatch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.time.Instant
import java.util.concurrent.Executors

class EcoFlowMonitorService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val disk = Executors.newSingleThreadExecutor()
    private lateinit var ble: EcoFlowBle
    private lateinit var relay: EcoFlowRelay
    private var busy = false
    private var relayFlushPending = false
    private var networkWatch: AutoCloseable? = null
    private var latestStartId = 0
    private var readingAddress: String? = null
    private var closing = false
    private val poll = Runnable { measure() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ble = EcoFlowBle(this)
        relay = EcoFlowRelay(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val prefs = Settings.prefs(this)
        val continuous = prefs.getBoolean(ENABLED, false)
        if ((!continuous && intent?.action != READ_ONCE) || prefs.getString(ADDRESS, null) == null) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (EcoFlowBle.requiredPermissions().any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
            prefs.edit().putString(STATUS, "Потрібен дозвіл на Bluetooth").apply()
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        try {
            val channel = "ecoflow_sensor"
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channel, "Телеметрія EcoFlow", NotificationManager.IMPORTANCE_LOW)
            )
            val notification = Notification.Builder(this, channel)
                .setContentTitle("Power Watch · EcoFlow").setContentText("Читання заряду через Bluetooth")
                .setSmallIcon(R.drawable.ic_power).setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE)).build()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(1002, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else startForeground(1002, notification)
        } catch (_: RuntimeException) {
            prefs.edit().putString(STATUS, "Android не дозволив фонове читання EcoFlow").apply()
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (networkWatch == null && continuous) {
            networkWatch = SensorNetwork(this).watch { handler.post { if (!closing) flush() } }
        }
        if (busy && readingAddress != prefs.getString(ADDRESS, null)) {
            ble.cancel()
            busy = false
        }
        handler.removeCallbacks(poll)
        measure()
        return if (continuous) START_STICKY else START_NOT_STICKY
    }

    private fun measure() {
        if (closing || busy) return
        val prefs = Settings.prefs(this)
        val address = prefs.getString(ADDRESS, null) ?: return
        if (prefs.getBoolean(ENABLED,false)) flush()
        val selection = EcoFlowRelay.selectionRevision(this)
        val source = EcoFlowRelay.activeSource(this)
        readingAddress = address
        busy = true
        prefs.edit().putString(STATUS, "Читаємо EcoFlow…").apply()
        ble.readBattery(address) { result ->
            busy = false
            if (closing || address != prefs.getString(ADDRESS, null) ||
                selection != EcoFlowRelay.selectionRevision(this)) return@readBattery
            when (result) {
                is EcoFlowBle.BatteryResult.Level -> {
                    prefs.edit().putInt(PERCENT, result.percent)
                        .putLong(OBSERVED, result.observedAt.toEpochMilli())
                        .putString(STATUS, CHARGE_READ).apply()
                    disk.execute {
                        val message = runCatching {
                            relay.enqueueAndFlush(source, result.percent, result.observedAt.toEpochMilli())
                        }.getOrDefault("Не вдалося зберегти або надіслати замір")
                        handler.post {
                            if (!closing && selection == EcoFlowRelay.selectionRevision(this)) {
                                prefs.edit().putString(DELIVERY, message).apply()
                                if (!prefs.getBoolean(ENABLED, false) && !busy) stopSelfResult(latestStartId)
                            }
                        }
                    }
                }
                is EcoFlowBle.BatteryResult.Unavailable -> {
                    val stopPolling = result.reason in setOf(
                        EcoFlowBle.Failure.BATTERY_SERVICE_MISSING, EcoFlowBle.Failure.ACCESS_DENIED,
                        EcoFlowBle.Failure.PERMISSION, EcoFlowBle.Failure.UNSUPPORTED, EcoFlowBle.Failure.INVALID_DEVICE
                    )
                    val edit = prefs.edit().putString(STATUS, ecoFlowFailureText(result.reason))
                    if (stopPolling) edit.putBoolean(ENABLED,false)
                    edit.apply()
                    if (!prefs.getBoolean(ENABLED, false)) stopSelfResult(latestStartId)
                }
            }
            if (prefs.getBoolean(ENABLED, false)) handler.postDelayed(poll, POLL_INTERVAL)
        }
    }

    private fun flush() {
        if (relayFlushPending) return
        val selection = EcoFlowRelay.selectionRevision(this)
        relayFlushPending = true
        disk.execute {
            val status = runCatching { relay.flush() }.getOrNull()
            handler.post {
                relayFlushPending = false
                if (!closing && status != null && selection == EcoFlowRelay.selectionRevision(this)) {
                    Settings.prefs(this).edit().putString(DELIVERY, status).apply()
                }
            }
        }
    }

    override fun onDestroy() {
        closing = true
        handler.removeCallbacksAndMessages(null)
        ble.cancel()
        runCatching { networkWatch?.close() }
        disk.execute { relay.close() }
        disk.shutdown()
        super.onDestroy()
    }

    companion object {
        const val SELECTION = "ecoflow_ble_selection"
        const val ENABLED = "ecoflow_ble_enabled"
        const val ADDRESS = "ecoflow_ble_address"
        const val LABEL = "ecoflow_ble_label"
        const val PERCENT = "ecoflow_ble_percent"
        const val OBSERVED = "ecoflow_ble_observed"
        const val STATUS = "ecoflow_ble_status"
        const val DELIVERY = "ecoflow_ble_delivery"
        const val READ_ONCE = "com.example.powerwatch.ecoflow.READ_ONCE"
        const val CHARGE_READ = "Заряд зчитано"
        const val FRESH_MS = 5 * 60_000L
        private const val POLL_INTERVAL = 60_000L

        fun start(context: Context, once: Boolean = false): Boolean = runCatching {
            val intent = Intent(context, EcoFlowMonitorService::class.java)
            if (once) intent.action = READ_ONCE
            checkNotNull(context.startForegroundService(intent))
        }.onFailure {
            Settings.prefs(context).edit().putString(STATUS,
                "Android не дозволив запустити читання · ${timeLabel(Instant.now().toString())}")
                .putLong("ecoflow_start_failed_at", System.currentTimeMillis()).apply()
        }.isSuccess

        fun stop(context: Context) {
            EcoFlowUploadJob.pause(context)
            context.stopService(Intent(context, EcoFlowMonitorService::class.java))
        }

    }
}

internal fun ecoFlowFailureText(reason: EcoFlowBle.Failure): String = when (reason) {
    EcoFlowBle.Failure.UNSUPPORTED -> "Android не підтримує BLE на цьому пристрої"
    EcoFlowBle.Failure.PERMISSION -> "Потрібен дозвіл на Bluetooth"
    EcoFlowBle.Failure.BLUETOOTH_OFF -> "Увімкни Bluetooth"
    EcoFlowBle.Failure.SCAN_FAILED -> "Не вдалося запустити пошук EcoFlow"
    EcoFlowBle.Failure.INVALID_DEVICE -> "Вибери станцію ще раз"
    EcoFlowBle.Failure.CONNECT_FAILED -> "Не вдалося з’єднатися зі станцією"
    EcoFlowBle.Failure.BATTERY_SERVICE_MISSING -> "Станція не відкрила стандартний Bluetooth-показник заряду"
    EcoFlowBle.Failure.ACCESS_DENIED -> "Станція не дозволила читати заряд через Bluetooth"
    EcoFlowBle.Failure.READ_FAILED, EcoFlowBle.Failure.INVALID_VALUE -> "Не вдалося прочитати заряд станції"
    EcoFlowBle.Failure.TIMEOUT -> "Станція не відповіла вчасно"
}
