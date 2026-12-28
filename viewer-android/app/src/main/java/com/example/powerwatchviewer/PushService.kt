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
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    fun available(context: Context): Boolean = FirebaseApp.getApps(context).isNotEmpty() && GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)==ConnectionResult.SUCCESS
    fun register(context: Context) {
        if(!available(context)) return
        val app=context.applicationContext
        scope.launch {try{runCatching {acquire(app)}}finally{BackgroundSync.enqueue(app)} }
    }
    suspend fun acquire(context: Context): String {
        check(available(context)) { "push_unavailable" }
        val token=withTimeout(20000) {suspendCancellableCoroutine<String> { c->
            FirebaseMessaging.getInstance().token.addOnSuccessListener { if(c.isActive)c.resume(it) }.addOnFailureListener { if(c.isActive)c.resumeWithException(it) }
        } }
        withContext(Dispatchers.IO){Repository(context).vault.put("push",token)}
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
        val repo=Repository(applicationContext); if(!repo.connected)return Result.success()
        return try {
            val push=if(PushSupport.available(applicationContext))PushSupport.acquire(applicationContext) else repo.vault.get("push")
            if(push.isNotBlank())repo.request("/v1/viewer/push-token","POST",JSONObject().put("token",push).put("local_reminders",LocalReminders.enabled(applicationContext)))
            repo.request("/v1/status")
            RadiusSync.fetchScheduleAfterStatus(applicationContext, repo)
            RadiusSync.enqueue(applicationContext)
            repo.request("/v1/viewer/preferences")
            LocalReminders.rebuild(applicationContext)
            // A background status refresh does not mark cached analytics as freshly synchronized.
            Result.success()
        } catch(e: ApiException) { if(e.status==401)Result.failure() else Result.retry() } catch(_: Exception) { Result.retry() }
    }
}
class PushService: FirebaseMessagingService() {
    override fun onNewToken(token: String) { Repository(this).vault.put("push",token);BackgroundSync.enqueue(this) }
    override fun onMessageReceived(message: RemoteMessage) {
        if(message.data["category"]?.startsWith("planned")==true||message.data["dedupe_id"]?.startsWith("plan:")==true)BackgroundSync.planned(this,message.data)
        else PushNotifications.show(this,message.data)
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
    fun record(context: Context,id: String){context.getSharedPreferences("push-seen",0).edit().putLong(id,System.currentTimeMillis()).commit()}
    fun fromIntent(context: Context,intent: Intent) {
        val id=intent.getStringExtra("dedupe_id")?:intent.getStringExtra("event_id")?:return
        if(id.length in 1..256){record(context,id);LocalReminders.cancel(context,id)}
    }
    @Synchronized fun show(context: Context,data: Map<String,String>): Boolean {
        val expiry=data["expires_at"]?.takeIf {it.isNotBlank()}?.let {runCatching {java.time.Instant.parse(it).toEpochMilli()}.getOrNull()}
        if(expiry!=null&&expiry<=System.currentTimeMillis())return false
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
        seen.edit().putLong(id,System.currentTimeMillis()).commit()
        val old=System.currentTimeMillis()-7*86400_000L
        seen.all.filter { (_,v)->(v as? Long ?: 0)<old }.keys.forEach { seen.edit().remove(it).apply() }
        return true
    }
}
fun notificationBody(value: String): String = value.replace(Regex("[\\p{So}\\p{Sk}\\uFE0F\\u200D]"),"").trim()
