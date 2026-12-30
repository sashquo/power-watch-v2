package com.example.powerwatch

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import java.time.Instant
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val connectionWorker = Executors.newSingleThreadExecutor()
    private lateinit var screen: SensorScreen
    private lateinit var network: SensorNetwork
    private lateinit var outbox: Outbox
    @Volatile private var configured = false
    private var visible = false
    private var refreshing = false
    private var saving = false
    private var ecoFlowSetup: EcoFlowSetup? = null
    private var pendingBlePermission: (() -> Unit)? = null
    @Volatile private var starting = false
    @Volatile private var manualTappedAt: Instant? = null
    private val tick = object : Runnable {
        override fun run() {
            if (!visible) return
            refresh()
            ui.postDelayed(this, 1_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        network = SensorNetwork(this)
        outbox = Outbox(this)
        val background = android.graphics.Color.rgb(6, 7, 10)
        if (Build.VERSION.SDK_INT < 35) {
            window.statusBarColor = background
            window.navigationBarColor = background
        }
        screen = SensorScreen(
            context = this,
            serverUrl = Settings.url(this).ifBlank { SensorConfig.DEFAULT_SERVER },
            onSend = ::sendNow,
            onMonitor = ::setMonitoring,
            onSaveConnection = ::saveConnection,
            onImport = ::chooseConfig,
            onBatterySettings = {
                runCatching {
                    startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }.onFailure { screen.showConnectionMessage("Android не відкрив налаштування батареї.") }
            },
            onGridSensing = ::setGridSensing,
            onEcoFlow = { ecoFlowSetup = EcoFlowSetup(this, ::refresh).apply { show() } }
        )
        setContentView(screen)
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.setSystemBarsAppearance(
                0,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        }
    }

    override fun onResume() {
        super.onResume()
        visible = true
        io.execute {
            configured = Settings.connection(this) != null
            ui.post {
                if (!visible) return@post
                if (Settings.enabled(this) && !MonitorService.monitoringActive) startMonitor()
                if (Settings.prefs(this).getBoolean(EcoFlowMonitorService.ENABLED,false)) {
                    EcoFlowMonitorService.start(this)
                }
                refresh()
            }
        }
        ui.post(tick)
    }

    override fun onPause() {
        visible = false
        ui.removeCallbacks(tick)
        super.onPause()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        io.execute { outbox.close() }
        io.shutdown()
        connectionWorker.shutdown()
        super.onDestroy()
    }

    private fun setMonitoring(enable: Boolean) {
        if (enable && !configured && Settings.url(this).isBlank()) {
            screen.showConnection(message = "Спершу збережи адресу та ключ сервера.")
            return
        }
        val preferences = Settings.prefs(this)
        if (!enable) {
            preferences.edit().putBoolean("enabled", false).remove("monitor_issue").apply()
            stopService(Intent(this, MonitorService::class.java))
        } else {
            preferences.edit().putBoolean("enabled", true).apply()
            startMonitor()
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATIONS_REQUEST)
        }
        refresh()
    }

    private fun setGridSensing(enabled: Boolean) {
        val description = if (enabled) "Підтверди, що зарядка Pixel підключена до міської лінії поза резервом."
            else "Події міської мережі та їх надсилання призупиняться. Збережені записи залишаться в черзі."
        android.app.AlertDialog.Builder(this)
            .setTitle(if (enabled) "Увімкнути датчик мережі?" else "Pixel живиться від резерву?")
            .setMessage(description)
            .setNegativeButton("Скасувати", null)
            .setPositiveButton("Підтвердити") { _, _ ->
                io.execute {
                    val saved = Settings.setGridSensing(this, enabled)
                    ui.post {
                        if (isDestroyed) return@post
                        if (!saved) android.widget.Toast.makeText(this, "Не вдалося зберегти режим живлення.",
                            android.widget.Toast.LENGTH_LONG).show()
                        refresh()
                    }
                }
            }.show()
    }

    internal fun withEcoFlowPermission(action: () -> Unit) {
        val missing = EcoFlowBle.requiredPermissions().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) action()
        else {
            pendingBlePermission = action
            requestPermissions(missing.toTypedArray(), ECOFLOW_BLE_REQUEST)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if (requestCode != ECOFLOW_BLE_REQUEST) return
        val action = pendingBlePermission
        pendingBlePermission = null
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) action?.invoke()
        else {
            Settings.prefs(this).edit().putString(EcoFlowMonitorService.STATUS,"Потрібен дозвіл на Bluetooth").apply()
            ecoFlowSetup?.refresh()
            refresh()
        }
    }

    internal fun saveEcoFlowRelay(source: String, token: String) {
        val selection = EcoFlowRelay.selectionRevision(this)
        io.execute {
            val stored = runCatching { EcoFlowRelay.configure(this, source, token, selection) }.isSuccess
            if (selection != EcoFlowRelay.selectionRevision(this)) return@execute
            Settings.prefs(this).edit().putString(EcoFlowMonitorService.DELIVERY,
                if (stored) "Ключ телеметрії збережено" else "Перевір назву джерела та ключ телеметрії").apply()
            ui.post {
                if (!isDestroyed) {
                    ecoFlowSetup?.refresh()
                    if (stored && visible && Settings.prefs(this).contains(EcoFlowMonitorService.ADDRESS)) {
                        EcoFlowUploadJob.resume(this)
                        EcoFlowMonitorService.start(this, once = true)
                    }
                    refresh()
                }
            }
        }
    }

    private fun startMonitor(action: String? = null): Boolean {
        if (action == null) starting = true
        return runCatching {
            checkNotNull(startForegroundService(Intent(this, MonitorService::class.java).setAction(action)))
            if (action == null) ui.postDelayed({ starting = false; if (visible) refresh() }, 3_000)
            true
        }.getOrElse {
            starting = false
            Settings.prefs(this).edit().putString("monitor_issue", "Android не дозволив запустити службу.").apply()
            false
        }
    }

    private fun sendNow() {
        if (!Settings.gridSensing(this)) return
        if (manualTappedAt != null || MonitorService.manualInProgress) return
        manualTappedAt = Instant.now()
        val preferences = Settings.prefs(this)
        if (!startMonitor(MonitorService.SEND_NOW)) {
            preferences.edit().putString("manual_status", "failed")
                .putString("manual_message", "Android не дозволив запустити надсилання.")
                .putString("manual_finished_at", Instant.now().toString()).apply()
            manualTappedAt = null
        }
        ui.postDelayed({
            if (!MonitorService.manualInProgress) {
                manualTappedAt = null
                refresh()
            }
        }, 10_000)
        refresh()
    }

    private fun saveConnection(url: String, key: String) {
        if (saving) return
        val previous = Settings.url(this)
        if (previous.isNotBlank() && SensorConfig.originOf(url) != null && !SensorConfig.sameOrigin(previous, url)) {
            android.app.AlertDialog.Builder(this)
                .setTitle("Змінити сервер?")
                .setMessage("Нові записи підуть на ${SensorConfig.originOf(url)}. Попередні залишаться прив’язані до старого сервера.")
                .setNegativeButton("Скасувати", null)
                .setPositiveButton("Перевірити") { _, _ -> verifyConnection(url, key) }
                .show()
        } else verifyConnection(url, key)
    }

    private fun verifyConnection(url: String, key: String) {
        if (saving) return
        saving = true
        screen.showConnectionMessage("Перевіряємо підключення…")
        connectionWorker.execute {
            val result = try {
                Settings.verifyConnection(this, url, key)
            } catch (error: IllegalArgumentException) {
                Settings.Verification(false, error.message ?: "Перевір адресу й ключ.")
            } catch (error: java.io.IOException) {
                Settings.Verification(false, SensorTransport.failureMessage(error))
            } catch (_: Exception) {
                Settings.Verification(false, "Не вдалося зберегти підключення.")
            }
            configured = Settings.connection(this) != null
            ui.post {
                saving = false
                if (isDestroyed) return@post
                screen.showConnectionMessage(result.message, saved = result.saved)
                if (result.saved && visible && Settings.enabled(this)) startMonitor()
                refresh()
            }
        }
    }

    private fun chooseConfig() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "text/plain"
            addCategory(Intent.CATEGORY_OPENABLE)
        }, IMPORT_REQUEST)
    }

    @Deprecated("Android Activity callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode != IMPORT_REQUEST || resultCode != RESULT_OK) return
        io.execute {
            val result = runCatching {
                val bytes = contentResolver.openInputStream(uri)?.use { input ->
                    val buffer = ByteArray(8_193)
                    var size = 0
                    while (size < buffer.size) {
                        val read = input.read(buffer, size, buffer.size - size)
                        if (read <= 0) break
                        size += read
                    }
                    buffer.copyOf(size)
                } ?: error("Не вдалося відкрити файл.")
                SensorConfig.fromFile(bytes.toString(Charsets.UTF_8))
            }
            ui.post {
                if (isDestroyed) return@post
                result.onSuccess {
                    screen.showConnection(it.url, it.token, "Файл прочитано. Збережи, щоб застосувати.")
                }.onFailure {
                    screen.showConnection(message = (it as? IllegalArgumentException)?.message
                        ?: "Не вдалося прочитати файл налаштувань.")
                }
            }
        }
    }

    private fun refresh() {
        if (refreshing || io.isShutdown || !visible) return
        refreshing = true
        io.execute {
            val preferences = Settings.prefs(this)
            val active = MonitorService.monitoringActive
            val enabled = Settings.enabled(this)
            val gridSensing = Settings.gridSensing(this)
            val reading = sensorReading(this)
            val lastCapture = preferences.getString("last_measured_at", null)
                ?: preferences.getString("last_capture", null)?.substringAfter(" · ")
            val networkStatus = network.snapshot()
            val power = getSystemService(PowerManager::class.java)
            val notices = getSystemService(NotificationManager::class.java)
            val channelBlocked = notices.getNotificationChannel("power_watch")
                ?.importance == NotificationManager.IMPORTANCE_NONE
            val lastManual = preferences.getString("manual_status", "")
            val tappedAt = manualTappedAt
            val finishedAt = runCatching { Instant.parse(preferences.getString("manual_finished_at", "")) }.getOrNull()
            val finishedSinceTap = tappedAt != null && finishedAt != null && finishedAt >= tappedAt
            val waiting = MonitorService.manualInProgress || tappedAt != null && !finishedSinceTap
            val details = preferences.getString("capture_issue", null) ?: when {
                waiting && !MonitorService.manualInProgress -> "Готуємо нове спостереження…"
                lastManual == "sending" && !waiting -> "Відправку було перервано. Перевір чергу."
                lastManual == "sending" -> preferences.getString("manual_message", "")
                (lastManual == "failed" || lastManual == "queued") &&
                    showManualResult(finishedAt, preferences.getString("last_sent", null)) ->
                    preferences.getString("manual_message", "")
                lastManual == "sent" && finishedSinceTap -> preferences.getString("manual_message", "")
                else -> preferences.getString("report", "Сервер ще не підтвердив записи.")
            }
            val bootAt = timeLabel(preferences.getString("boot_requested_at", null))
            val boot = when (preferences.getString("boot_status", "")) {
                "failed" -> "Помилка автозапуску · ${bootAt}"
                "requested" -> "Спрацьовування ще не підтверджено · ${bootAt}"
                "running" -> "Автозапуск підтверджено · ${bootAt}"
                else -> "Ще немає запису про автозапуск"
            }
            val state = SensorScreenState(
                monitoringEnabled = enabled,
                monitoringActive = active,
                power = if (gridSensing) reading?.state ?: "UNKNOWN" else "UNKNOWN",
                batteryPercent = reading?.percent,
                network = when {
                    networkStatus.captivePortal -> "${networkStatus.transport.label} · потрібен вхід"
                    networkStatus.hasRoute && !networkStatus.validated ->
                        "${networkStatus.transport.label} · інтернет не підтверджено"
                    else -> networkStatus.transport.label
                },
                pending = runCatching { outbox.count().coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }
                    .getOrNull(),
                measuredAt = if (gridSensing) timeLabel(lastCapture) else "—",
                acknowledgedAt = timeLabel(preferences.getString("last_sent", null)),
                lastAttemptAt = timeLabel(preferences.getString("last_attempt", null)),
                delivery = details.orEmpty() + runCatching {
                    val rejected = outbox.rejectedCount()
                    if (rejected > 0) " Відкладено для перевірки: $rejected. Перевір дату й час." else ""
                }.getOrDefault(""),
                sending = waiting,
                configured = configured,
                powerSource = reading?.source ?: "—",
                batteryOptimization = if (power.isIgnoringBatteryOptimizations(packageName)) "Виняток дозволено"
                    else if (power.isPowerSaveMode) "Енергозбереження увімкнено" else "Звичайний режим Android",
                notificationAccess = if (notices.areNotificationsEnabled() && !channelBlocked) "Дозволено" else "Вимкнено",
                bootStatus = boot,
                monitoringStatus = preferences.getString("monitor_issue", null) ?: if (starting && !active) "Запускається…" else null,
                gridSensing = gridSensing,
                ecoFlowStatus = ecoFlowSummary()
            )
            ui.post {
                refreshing = false
                if (finishedSinceTap && manualTappedAt == tappedAt) manualTappedAt = null
                if (visible && !isDestroyed) {
                    screen.render(state)
                    ecoFlowSetup?.refresh()
                }
            }
        }
    }

    internal fun ecoFlowSummary(): String {
        val prefs = Settings.prefs(this)
        val status = prefs.getString(EcoFlowMonitorService.STATUS, "Станцію ще не вибрано").orEmpty()
        val observed = prefs.getLong(EcoFlowMonitorService.OBSERVED, 0)
        val percent = prefs.getInt(EcoFlowMonitorService.PERCENT,-1)
        return stationSummary(status, observed, percent, System.currentTimeMillis())
    }

    private companion object {
        const val IMPORT_REQUEST = 201
        const val NOTIFICATIONS_REQUEST = 101
        const val ECOFLOW_BLE_REQUEST = 102
    }
}
