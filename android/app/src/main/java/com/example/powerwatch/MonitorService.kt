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
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Dedicated foreground monitor. Real Pixel 3 / Android 15 tests remain required. */
class MonitorService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val networkExecutor = Executors.newSingleThreadExecutor()
    private val syncing = AtomicBoolean(false)
    private lateinit var outbox: Outbox
    private val detector=PowerDetector()
    private var wakeLock: PowerManager.WakeLock?=null
    private var failures=0
    private var nextRetry=0L
    private var lastHeartbeatAt: Long = 0L
    @Volatile private var active = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_POWER_CONNECTED || intent.action == Intent.ACTION_POWER_DISCONNECTED || intent.action == Intent.ACTION_BATTERY_CHANGED) {
                observe()
            }
        }
    }
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        outbox = Outbox(this)
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.enabled(this) || Settings.url(this).isBlank()) {
            stopSelf(); return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("power_watch", "Power Watch", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this,"power_watch")
            .setContentTitle("Power Watch")
            .setContentText("Спостереження за живленням розетки")
            .setSmallIcon(android.R.drawable.ic_lock_idle_charging)
            .setContentIntent(PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1001,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else startForeground(1001,notification)
        if (!active) {
            active = true
            wakeLock=(getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"PowerWatch:monitor").apply { setReferenceCounted(false);acquire(60*60_000L) }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
                addAction(Intent.ACTION_BATTERY_CHANGED)
            }
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED)
            else registerReceiver(receiver,filter)
            observe()
            handler.post(tick)
        }
        // Saving corrected settings must not wait for backoff from an earlier wrong key/URL.
        networkExecutor.execute { failures=0;nextRetry=0;flush() }
        return START_STICKY
    }

    private data class Battery(val plugged: Int, val level: Int) {
        val on: Boolean get() = plugged != 0
    }
    private fun battery(): Battery? {
        val intent = registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL,-1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE,100)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED,-1)
        if (plugged < 0 || level < 0 || scale <= 0) return null
        return Battery(plugged, ((level.toDouble()/scale)*100).toInt().coerceIn(0,100))
    }
    private fun observe() {
        val reading = battery() ?: return
        val event=detector.observe(reading.on,SystemClock.elapsedRealtime(),System.currentTimeMillis())
        if(event!=null) {
            Settings.prefs(this).edit().putString("last_confirmed",if (reading.on) "POWER_ON" else "POWER_OFF").apply()
            save(event.kind,reading,event.observedAt)
            lastHeartbeatAt=SystemClock.elapsedRealtime()
        }
        if(reading.on!=detector.confirmed)handler.postDelayed({if(active)observe()},12000)
    }
    private fun save(kind: String, b: Battery, timestamp: Long) {
        val uuid = UUID.randomUUID().toString()
        val payload = JSONObject().apply {
            put("event_id",uuid)
            put("device_id",Settings.id(this@MonitorService))
            put("kind",kind)
            put("state",if (b.on) "POWER_ON" else "POWER_OFF")
            put("observed_at",Instant.ofEpochMilli(timestamp).toString())
            put("battery_percent",b.level)
            put("plugged",b.plugged)
        }.toString()
        executor.execute { outbox.add(PendingEvent(uuid,payload));Settings.captured(this,kind,Instant.ofEpochMilli(timestamp).toString());if(active)flushAsync() }
    }
    private val tick = object : Runnable {
        override fun run() {
            if (!active) return
            observe()
            val now = SystemClock.elapsedRealtime()
            Settings.prefs(this@MonitorService).edit().putLong("last_tick",System.currentTimeMillis()).apply()
            wakeLock?.acquire(60*60_000L)
            if (now - lastHeartbeatAt >= 5 * 60_000) {
                battery()?.let { if(it.on==detector.confirmed) { save("heartbeat",it,System.currentTimeMillis());lastHeartbeatAt=now } }
            }
            flushAsync()
            handler.postDelayed(this,30_000)
        }
    }
    private fun flushAsync() {
        if (!syncing.compareAndSet(false,true)) return
        networkExecutor.execute { try { flush() } finally { syncing.set(false) } }
    }
    private fun flush() {
        if(SystemClock.elapsedRealtime()<nextRetry)return
        try {
            val batch=outbox.read(50)
            if(batch.isEmpty())return
            val array=JSONArray()
            batch.forEach { array.put(JSONObject(it.payload)) }
            val body=JSONObject().put("events",array).toString()
            Settings.prefs(this).edit().putString("last_attempt",Instant.now().toString()).apply()
            val response=SensorTransport.post(Settings.url(this),Settings.token(this),body)
            if(response.status in 200..299) {
                if(response.accepted!=batch.size)throw IllegalStateException("Unexpected ack")
                outbox.remove(batch)
                Settings.setReport(this,"Sent ${batch.size} events at ${Instant.now()}")
                Settings.prefs(this).edit().putString("last_sent",Instant.now().toString()).apply()
                failures=0;nextRetry=0
                if(active&&outbox.count()>0)networkExecutor.execute { flush() }
            } else {
                Settings.setReport(this,SensorTransport.httpMessage(response.status))
                retryLater()
            }
        } catch(e: Exception) {
            Settings.setReport(this,SensorTransport.failureMessage(e))
            retryLater()
        }
    }
    private fun retryLater() { failures=(failures+1).coerceAtMost(6);nextRetry=SystemClock.elapsedRealtime()+minOf(15*60_000L,15_000L*(1L shl failures))+(0..5000).random() }
    override fun onDestroy() {
        active = false
        handler.removeCallbacksAndMessages(null)
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        if(wakeLock?.isHeld==true)wakeLock?.release()
        networkExecutor.shutdown()
        executor.execute { networkExecutor.awaitTermination(30,java.util.concurrent.TimeUnit.SECONDS);outbox.close() }
        executor.shutdown()
        super.onDestroy()
    }
}
