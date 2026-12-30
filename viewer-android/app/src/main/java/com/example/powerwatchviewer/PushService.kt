package com.example.powerwatchviewer

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.*
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object PushSupport {
    fun available(context: Context): Boolean = FirebaseApp.getApps(context).isNotEmpty() && GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)==ConnectionResult.SUCCESS
    fun register(context: Context) {
        if (available(context)) BackgroundSync.enqueue(context.applicationContext)
    }
    suspend fun acquire(context: Context): String {
        check(available(context)) { "push_unavailable" }
        val token=withTimeout(20000) {suspendCancellableCoroutine<String> { c->
            FirebaseMessaging.getInstance().token.addOnSuccessListener { if(c.isActive)c.resume(it) }.addOnFailureListener { if(c.isActive)c.resumeWithException(it) }
        } }
        return token
    }
}
object BackgroundSync {
    private val constraints=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    fun schedule(context: Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("viewer-sync",ExistingPeriodicWorkPolicy.KEEP,PeriodicWorkRequestBuilder<SyncWorker>(15,TimeUnit.MINUTES).setConstraints(constraints).build())
    }
    fun enqueue(context: Context) { WorkManager.getInstance(context).enqueueUniqueWork("push-registration",ExistingWorkPolicy.KEEP,OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(constraints).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build()) }
    fun planned(context: Context,data: Map<String,String>) {
        val id=data["dedupe_id"]?.takeIf{it.length in 1..256}?:return
        WorkManager.getInstance(context).enqueueUniqueWork("planned-notification:$id",ExistingWorkPolicy.KEEP,OneTimeWorkRequestBuilder<PlannedPushWorker>().setInputData(workDataOf("payload" to JSONObject(data).toString())).setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build())
    }
}
class PlannedPushWorker(context: Context,params: WorkerParameters): CoroutineWorker(context,params) {
    override suspend fun doWork(): Result {
        val payload=runCatching {JSONObject(inputData.getString("payload")?:"")}.getOrNull()?:return Result.failure()
        val data=payload.keys().asSequence().associateWith {payload.optString(it)}
        val expiry=data["expires_at"]?.let {runCatching {java.time.Instant.parse(it).toEpochMilli()}.getOrNull()}?:return Result.success()
        if(expiry<=System.currentTimeMillis())return Result.success()
        LocalReminders.deliverCloud(applicationContext,data)
        return Result.success()
    }
}
class SyncWorker(context: Context, params: WorkerParameters): CoroutineWorker(context,params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        val repo = Repository(app)
        val session = repo.vault.session()?.takeIf { it.valid() } ?: return Result.success()
        fun stillCurrent() = repo.connected && session.matches(repo.server, repo.vault.get("session"))
        var retry = false
        suspend fun attempt(action: suspend () -> Unit) {
            if (!stillCurrent()) return
            try { action() }
            catch (e: TimeoutCancellationException) { retry = true }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { retry = true }
        }
        // The status and schedule are useful without Firebase or a working token registration.
        attempt {
            val status = repo.request("/v1/status", origin = session.origin, token = session.token)
            val plan = RadiusSync.fetchScheduleAfterStatus(app, repo)
            repo.reconcileStatus(status, plan)
            if (stillCurrent()) RadiusSync.enqueue(app)
        }
        var preferences: JSONObject? = null
        attempt { preferences = repo.request("/v1/viewer/preferences", origin = session.origin, token = session.token) }
        LocalReminders.rebuild(app)
        attempt {
            if (PushSupport.available(app)) {
                val token = PushSupport.acquire(app)
                val local = LocalReminders.enabled(app)
                val registration = JSONObject().put("token", token).put("local_reminders", local)
                val signature = registration.toString()
                if (repo.vault.get("push-registration") != signature || preferences?.opt("push_registered") == false) {
                    repo.request("/v1/viewer/push-token", "POST", registration, session.origin, session.token)
                    if (stillCurrent()) repo.vault.put("push-registration", signature)
                }
            }
        }
        return if (retry && stillCurrent()) Result.retry() else Result.success()
    }
}
class PushService: FirebaseMessagingService() {
    override fun onNewToken(token: String) { BackgroundSync.enqueue(this) }
    override fun onMessageReceived(message: RemoteMessage) {
        if(message.data["category"]?.startsWith("planned")==true||message.data["dedupe_id"]?.startsWith("plan:")==true)BackgroundSync.planned(this,message.data)
        else if (Repository(this).connected) PushNotifications.show(this,message.data)
        BackgroundSync.enqueue(this)
    }
    override fun onDeletedMessages(){BackgroundSync.enqueue(this)}
}
object PushNotifications {
    fun enabled(context: Context): Boolean {
        val manager=context.getSystemService(NotificationManager::class.java)
        return manager.areNotificationsEnabled()&&(Build.VERSION.SDK_INT<33||context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED)&&manager.getNotificationChannel("power-events")?.importance!=NotificationManager.IMPORTANCE_NONE
    }
    fun prepare(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("power-events","Світло та нагадування",NotificationManager.IMPORTANCE_HIGH))
    }
    fun seen(context: Context,id: String)=context.getSharedPreferences("push-seen",0).contains(id)
    @Synchronized fun show(context: Context,data: Map<String,String>): Boolean {
        val expiry=data["expires_at"]?.takeIf {it.isNotBlank()}?.let {runCatching {java.time.Instant.parse(it).toEpochMilli()}.getOrNull()}
        if (data.containsKey("expires_at") && (expiry == null || expiry <= System.currentTimeMillis())) return false
        val id=(data["dedupe_id"]?:data["event_id"])?.takeIf { it.length in 1..256 }?:return false
        val seen=context.getSharedPreferences("push-seen",Context.MODE_PRIVATE)
        if(seen.contains(id))return false
        if(Build.VERSION.SDK_INT>=33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)return false
        val manager=context.getSystemService(NotificationManager::class.java)
        if(!manager.areNotificationsEnabled())return false
        prepare(context)
        if(manager.getNotificationChannel("power-events")?.importance==NotificationManager.IMPORTANCE_NONE)return false
        val screen=data["screen"].takeIf { it in listOf("today","forecast","history") } ?: "today"
        val intent=Intent(context,MainActivity::class.java).putExtra("screen",screen).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        data["change_id"]?.takeIf {it.matches(Regex("[a-zA-Z0-9-]{1,80}"))}?.let {intent.putExtra("change_id",it)}
        data["date"]?.takeIf { runCatching { java.time.LocalDate.parse(it) }.isSuccess }?.let { intent.putExtra("date",it) }
        val pending=PendingIntent.getActivity(context,id.hashCode(),intent,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        LocalReminders.cancel(context,id)
        manager.notify(id,0,Notification.Builder(context,"power-events").setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(data["title"] ?: "Power Watch").setContentText(notificationBody(data["body"] ?: "Нова подія"))
            .setStyle(Notification.BigTextStyle().bigText(notificationBody(data["body"] ?: "Нова подія"))).setContentIntent(pending).setOnlyAlertOnce(true).setAutoCancel(true).build())
        val now = System.currentTimeMillis()
        val editor = seen.edit().putLong(id, now)
        seen.all.filter { (_, value) -> (value as? Long ?: 0) < now - 7*86400_000L }
            .keys.filterNot { it == id }.forEach { editor.remove(it) }
        // Complete the durable dedupe write before a receiver or worker finishes.
        if (!editor.commit()) seen.edit().putLong(id, now).apply()
        return true
    }
}
fun notificationBody(value: String): String = value.replace(Regex("[\\p{So}\\p{Sk}\\uFE0F\\u200D]"),"").trim()
