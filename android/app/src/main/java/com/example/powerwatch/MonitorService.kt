package com.example.powerwatch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import java.time.Instant
import java.util.concurrent.Executors

class MonitorService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val captureWorker = Executors.newSingleThreadExecutor()
    private val deliveryWorker = Executors.newSingleThreadExecutor()
    private val detector = PowerDetector()
    private lateinit var captureOutbox: Outbox
    private lateinit var journal: CaptureJournal
    private lateinit var deliveryOutbox: Outbox
    private lateinit var delivery: SensorDelivery
    private var routeWatch: AutoCloseable? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var monitoring = false
    private var receiverRegistered = false
    private var lastWakeRenewal = 0L
    @Volatile private var closing = false

    private var manualRequested = false
    private var manualCapturePending = false
    private var manualId: String? = null
    private var flushRunning = false
    private var flushAgain = false
    private var forceAgain = false
    private var latestStartId = 0
    private var lastCaptureElapsed = 0L
    private var gridRevision: Long? = null
    private val gridRoleListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Settings.GRID_SENSING && !closing) {
            getSystemService(NotificationManager::class.java).notify(1001, monitorNotification())
            if (refreshGridRole() && monitoring) observePower()
        }
    }
    private val settle = Runnable { observePower() }
    private val manualSettleTimeout = Runnable {
        if (manualRequested && manualId == null) finishManual("failed", "Не вдалося отримати стабільне показання живлення.")
    }
    private val retry = Runnable { requestFlush() }
    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            observePower()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        captureOutbox = Outbox(this)
        journal = CaptureJournal(this, captureOutbox::add)
        deliveryOutbox = Outbox(this)
        delivery = SensorDelivery(this, deliveryOutbox, canContinue = { !closing && Settings.gridSensing(this) })
        val preferences = Settings.prefs(this)
        preferences.registerOnSharedPreferenceChangeListener(gridRoleListener)
        if (preferences.getString("manual_status", null) == "sending") {
            setManualStatus("failed", "Попереднє надсилання перервано. Перевір чергу.")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val enabled = Settings.enabled(this)
        val manual = intent?.action == SEND_NOW
        if (!enabled && !manual) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        try {
            promote()
        } catch (_: RuntimeException) {
            Settings.prefs(this).edit().putString("monitor_issue", "Android не дозволив запустити моніторинг.")
                .apply()
            if (intent?.action == FROM_BOOT || intent?.action == FROM_UPDATE) setBootStatus("failed")
            if (manual) setManualStatus("failed", "Android не дозволив запустити відправку.")
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        Settings.prefs(this).edit().remove("monitor_issue").apply()
        val wasMonitoring = monitoring
        if (enabled && !monitoring) startMonitoring()
        if (intent?.action == FROM_BOOT || intent?.action == FROM_UPDATE) setBootStatus("running")
        if (manual) requestManualCapture()
        else if (wasMonitoring) requestFlush(force = true)
        return if (enabled) START_STICKY else START_NOT_STICKY
    }

    private fun promote() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("power_watch", "Моніторинг живлення", NotificationManager.IMPORTANCE_LOW)
        )
        val notification = monitorNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1001, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else startForeground(1001, notification)
    }

    private fun monitorNotification(): Notification =
        Notification.Builder(this, "power_watch")
            .setContentTitle("Power Watch Sensor")
            .setContentText(if (Settings.gridSensing(this)) "Спостереження за живленням" else GRID_PAUSED)
            .setSmallIcon(R.drawable.ic_power)
            .setContentIntent(PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            ))
            .setOngoing(true).build()

    private fun startMonitoring() {
        monitoring = true
        monitoringActive = true
        if (wakeLock?.isHeld == true) wakeLock?.release()
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PowerWatch:monitor")
            .apply { setReferenceCounted(false) }
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED).apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(powerReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(powerReceiver, filter)
        receiverRegistered = true
        routeWatch = SensorNetwork(this).watch {
            handler.post { if (monitoring && !closing) requestFlush(force = true) }
        }
        tick.run()
    }

    private fun observePower() {
        if (!monitoring || closing) return
        handler.removeCallbacks(settle)
        if (!refreshGridRole()) return
        holdForMonitoring()
        val reading = sensorReading(this) ?: return
        val elapsed = SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        detector.observe(reading.on, elapsed, wall)?.let {
            persist(it.kind, reading, it.observedAt)
            lastCaptureElapsed = elapsed
        }
        if (reading.on != detector.confirmed) {
            // A repeated battery broadcast must not move the existing debounce deadline.
            handler.postDelayed(settle, detector.confirmationDelay(elapsed))
            return
        }
        if (manualRequested && !manualCapturePending && manualId == null) {
            lastCaptureElapsed = elapsed
            persist("heartbeat", reading, wall, manual = true)
        } else if (elapsed - lastCaptureElapsed >= HEARTBEAT_INTERVAL) {
            lastCaptureElapsed = elapsed
            persist("heartbeat", reading, wall)
        }
    }

    // Maintain heartbeat continuity on a dedicated outlet. A periodic Handler alone
    // can sleep through an outage. Never hold this lease in reserve mode.
    private fun holdForMonitoring() {
        val lock = wakeLock ?: return
        val now = SystemClock.elapsedRealtime()
        if (!lock.isHeld || now - lastWakeRenewal >= SERVICE_WAKE_TIMEOUT / 2) {
            lock.acquire(SERVICE_WAKE_TIMEOUT)
            lastWakeRenewal = now
        }
    }

    private fun recoverCaptures() {
        if (!journal.hasPending) return
        val revision = gridRevision ?: return
        captureWorker.execute {
            val replayed = runCatching {
                Settings.captureIfGridSensing(this, revision) { check(journal.drain()) }
            }.getOrDefault(false)
            if (replayed) {
                Settings.prefs(this).edit().remove("capture_issue").apply()
                handler.post { if (!closing) requestFlush() }
            }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!monitoring || closing) return
            if (refreshGridRole()) {
                recoverCaptures()
                observePower()
                requestFlush()
            }
            handler.postDelayed(this, TICK_INTERVAL)
        }
    }

    private fun requestManualCapture() {
        if (manualRequested) return
        if (!refreshGridRole()) {
            finishManual("failed", GRID_PAUSED)
            return
        }
        manualRequested = true
        manualInProgress = true
        setManualStatus("sending", "Зберігаємо нове спостереження…")
        handler.postDelayed(manualSettleTimeout, TICK_INTERVAL)
        if (!monitoring && wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PowerWatch:send")
                .apply { setReferenceCounted(false); acquire(SERVICE_WAKE_TIMEOUT) }
        }
        val reading = sensorReading(this)
        if (reading == null) {
            finishManual("failed", "Android не повернув показання живлення. Спробуй ще раз.")
        } else if (monitoring) {
            observePower()
        } else {
            // An isolated sample after monitoring was stopped is a new baseline.
            persist("startup", reading, System.currentTimeMillis(), manual = true)
        }
    }

    private fun persist(kind: String, reading: SensorReading, wall: Long, manual: Boolean = false) {
        val observedRevision = gridRevision ?: return
        val eventId = java.util.UUID.randomUUID().toString()
        val origin = SensorConfig.originOf(Settings.url(this))
        if (manual) {
            handler.removeCallbacks(manualSettleTimeout)
            manualCapturePending = true
            manualId = eventId
        }
        captureWorker.execute {
            val capture = runCatching {
                Settings.captureIfGridSensing(this, observedRevision) {
                    val event = newSensorEvent(Settings.id(this), kind, reading, wall, eventId)
                    check(journal.save(event, origin))
                    Settings.capturedReading(this, kind, Instant.ofEpochMilli(wall).toString(), reading)
                }
            }
            val saved = capture.getOrNull() == true
            if (capture.isFailure) Settings.prefs(this).edit()
                .putString("capture_issue", "Не вдалося зберегти спостереження. Перевір вільне місце.").apply()
            handler.post {
                if (!closing) {
                    if (capture.isFailure && !journal.hasPending && observedRevision == gridRevision) {
                        // Storage could not even stage the event. Resume with a new baseline.
                        detector.reset()
                        lastCaptureElapsed = 0L
                    }
                    val stillManual = manual && manualId == eventId
                    if (stillManual) manualCapturePending = false
                    if (stillManual && !saved) finishManual("failed", "Не вдалося зберегти спостереження.")
                    if (saved) {
                        if (stillManual) setManualStatus("sending", "Спостереження в черзі. Чекаємо відповідь сервера…")
                        requestFlush(force = stillManual)
                    }
                }
            }
        }
    }

    private fun requestFlush(force: Boolean = false) {
        if (closing || !monitoring && !manualRequested || !refreshGridRole()) return
        if (flushRunning) {
            flushAgain = true
            forceAgain = forceAgain || force
            return
        }
        handler.removeCallbacks(retry)
        flushRunning = true
        // An earlier flush can finish while this manual sample is still being written.
        val requestedId = manualId
        deliveryWorker.execute {
            val result = delivery.flush(force)
            handler.post { if (!closing) onDelivery(result, requestedId) }
        }
    }

    private fun onDelivery(result: DeliveryResult, requestedId: String?) {
        flushRunning = false
        if (!refreshGridRole()) return
        val runAgain = flushAgain || result.outcome == DeliveryOutcome.SENT && result.morePending
        val force = forceAgain
        flushAgain = false
        forceAgain = false

        val sample = manualId
        if (sample != null && sample in result.rejectedIds) {
            finishManual("failed", "Сервер відхилив спостереження. Його збережено для перевірки.")
        } else if (sample != null && sample in result.acknowledgedIds) {
            finishManual("sent", "Сервер підтвердив нове спостереження.")
        } else if (sample != null && sample == requestedId && !manualCapturePending && !force &&
            !(result.outcome == DeliveryOutcome.SENT && result.morePending)) {
            finishManual("queued", result.message ?: "Спостереження залишилося в черзі.")
        }
        if (runAgain) requestFlush(force)
        else if (monitoring) result.retryAtElapsed?.let {
            handler.postDelayed(retry, (it - SystemClock.elapsedRealtime()).coerceAtLeast(100L))
        }
    }

    private fun finishManual(status: String, message: String) {
        manualRequested = false
        manualInProgress = false
        handler.removeCallbacks(manualSettleTimeout)
        manualCapturePending = false
        manualId = null
        setManualStatus(status, message)
        if (!monitoring) stopSelfResult(latestStartId)
    }

    private fun setManualStatus(status: String, message: String) {
        val edit = Settings.prefs(this).edit().putString("manual_status", status).putString("manual_message", message)
        if (status != "sending") edit.putString("manual_finished_at", Instant.now().toString())
        edit.apply()
    }

    private fun setBootStatus(status: String) {
        Settings.prefs(this).edit().putString("boot_status", status).apply()
    }

    private fun refreshGridRole(): Boolean {
        val (enabled, revision) = Settings.gridSensingState(this)
        if (gridRevision != revision) {
            gridRevision = revision
            handler.removeCallbacks(settle)
            handler.removeCallbacks(retry)
            detector.reset()
            lastCaptureElapsed = 0L
            flushAgain = false
            forceAgain = false
            if (!enabled && wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
            if (manualRequested) finishManual("failed", GRID_PAUSED)
        }
        return enabled
    }

    override fun onDestroy() {
        closing = true
        monitoring = false
        monitoringActive = false
        manualInProgress = false
        handler.removeCallbacksAndMessages(null)
        Settings.prefs(this).unregisterOnSharedPreferenceChangeListener(gridRoleListener)
        if (manualRequested) setManualStatus("failed", "Надсилання перервано. Перевір чергу.")
        runCatching { routeWatch?.close() }
        if (receiverRegistered) unregisterReceiver(powerReceiver)
        if (wakeLock?.isHeld == true) wakeLock?.release()
        captureWorker.execute { captureOutbox.close() }
        deliveryWorker.execute { deliveryOutbox.close() }
        captureWorker.shutdown()
        deliveryWorker.shutdown()
        super.onDestroy()
    }

    companion object {
        const val SEND_NOW = "com.example.powerwatch.SEND_NOW"
        const val FROM_BOOT = "com.example.powerwatch.FROM_BOOT"
        const val FROM_UPDATE = "com.example.powerwatch.FROM_UPDATE"
        private const val TICK_INTERVAL = 30_000L
        private const val HEARTBEAT_INTERVAL = 300_000L
        private const val SERVICE_WAKE_TIMEOUT = 120_000L
        private const val GRID_PAUSED = "Дані міської мережі призупинено: телефон живиться від резерву."
        @Volatile internal var monitoringActive = false
            private set
        @Volatile internal var manualInProgress = false
            private set
    }
}
