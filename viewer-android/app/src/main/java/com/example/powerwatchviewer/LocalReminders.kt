package com.example.powerwatchviewer

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.*
import java.time.Instant

class PowerWatchApp: Application() {
    override fun onCreate(){super.onCreate();PushNotifications.prepare(this);BackgroundSync.schedule(this);BackgroundSync.enqueue(this)}
}
object LocalReminders {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private fun prefs(c: Context)=c.getSharedPreferences("local-reminders",Context.MODE_PRIVATE)
    fun enabled(c: Context)=prefs(c).getBoolean("enabled",true)
    fun exact(c: Context)=Build.VERSION.SDK_INT<31||c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    fun pending(c: Context): List<CachedReminder> = runCatching {JSONArray(prefs(c).getString("pending","[]")).objects().map(CachedReminder::from)}.getOrDefault(emptyList())
    private fun intent(c: Context,r: CachedReminder)=PendingIntent.getBroadcast(c,0,Intent(c,ReminderReceiver::class.java).setAction("com.example.powerwatchviewer.REMINDER").setData(Uri.parse("powerwatch://reminder/"+Uri.encode(r.id))),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    @Synchronized fun clear(c: Context) {
        val alarms=c.getSystemService(AlarmManager::class.java)
        pending(c).forEach {val p=intent(c,it);alarms.cancel(p);p.cancel()}
        prefs(c).edit().putString("pending","[]").commit()
    }
    fun setEnabled(c: Context,value: Boolean){prefs(c).edit().putBoolean("enabled",value).commit();rebuild(c);BackgroundSync.enqueue(c)}
    fun rebuildAsync(c: Context){val app=c.applicationContext;scope.launch {rebuild(app)}}
    @Synchronized fun rebuild(c: Context) {
        clear(c)
        val repo=Repository(c);if(!enabled(c)||!repo.connected)return
        val preferences=repo.cached("/v1/viewer/preferences")?.optJSONObject("preferences")
        val flags=preferences?.keys()?.asSequence()?.associateWith {preferences.optBoolean(it,true)}?:emptyMap()
        val reminders=cachedReminders(repo.cached("/v1/schedule"),repo.cached("/v1/status"),flags,System.currentTimeMillis()).filterNot {PushNotifications.seen(c,it.id)}
        prefs(c).edit().putString("pending",JSONArray(reminders.map {it.json()}).toString()).commit()
        val alarms=c.getSystemService(AlarmManager::class.java)
        reminders.forEach {r->
            try {if(exact(c))alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,r.at,intent(c,r)) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,r.at,intent(c,r))}
            catch(_: SecurityException){alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,r.at,intent(c,r))}
        }
    }
    @Synchronized fun cancel(c: Context,id: String) {
        val all=pending(c);all.find {it.id==id}?.let {r->c.getSystemService(AlarmManager::class.java).cancel(intent(c,r))}
        prefs(c).edit().putString("pending",JSONArray(all.filterNot {it.id==id}.map {it.json()}).toString()).commit()
    }
    suspend fun deliver(c: Context,id: String,now: Long=System.currentTimeMillis()): Boolean {
        val r=pending(c).find {it.id==id}?:return false
        cancel(c,id)
        val grace=if(r.kind=="soon-end")5*60_000L else 15*60_000L
        if(now<r.at||now>=r.at+grace||!enabled(c))return false
        val repo=Repository(c);if(!repo.connected)return false
        refreshBeforeDelivery(repo)
        return showAllowed(c,repo,r,id)
    }
    private suspend fun refreshBeforeDelivery(repo: Repository) {
        // A failed status read must not prevent a successful schedule cancellation read.
        runCatching {repo.request("/v1/status",timeoutMillis=2500)}
        runCatching {repo.request("/v1/schedule",timeoutMillis=2500)}
    }
    private fun showAllowed(c: Context,repo: Repository,r: CachedReminder,id: String,expiry: String?=null): Boolean {
        if(!enabled(c)||!repo.connected)return false
        val preferences=repo.cached("/v1/viewer/preferences")?.optJSONObject("preferences")
        val flags=preferences?.keys()?.asSequence()?.filter {preferences.opt(it) is Boolean}?.associateWith {preferences.getBoolean(it)}?:emptyMap()
        if(!reminderAllowed(r,repo.cached("/v1/schedule"),repo.cached("/v1/status"),flags,System.currentTimeMillis()))return false
        val boundary=if(r.kind=="hour-start")r.start else r.end
        val grace=if(r.kind=="soon-end")5*60_000L else 15*60_000L
        return PushNotifications.show(c,mapOf("event_id" to id,"dedupe_id" to id,"title" to localReminderTitle(r),"body" to localReminderBody(r,System.currentTimeMillis()),"screen" to "forecast","date" to Instant.ofEpochMilli(boundary).atZone(Kyiv).toLocalDate().toString(),"expires_at" to (expiry?:Instant.ofEpochMilli(r.at+grace).toString())))
    }
    suspend fun deliverCloud(c: Context,data: Map<String,String>): Boolean {
        val start=data["start_utc"]?.let {runCatching {Instant.parse(it).toEpochMilli()}.getOrNull()}?:return false
        val end=data["end_utc"]?.let {runCatching {Instant.parse(it).toEpochMilli()}.getOrNull()}?:return false
        val group=data["group"]?:return false;val kind=data["kind"]?:return false
        if(kind !in listOf("hour-start","hour-end","soon-end"))return false
        if(data["category"]!=if(kind=="hour-start")"planned_start" else "planned_end")return false
        val id="plan:$group:$start:$end:$kind"
        if(data["dedupe_id"]!=id||PushNotifications.seen(c,id))return false
        val repo=Repository(c);if(!enabled(c)||!repo.connected)return false
        refreshBeforeDelivery(repo)
        return showAllowed(c,repo,CachedReminder(id,System.currentTimeMillis(),start,end,kind,group),id,data["expires_at"])
    }
}
class ReminderReceiver: BroadcastReceiver() {
    override fun onReceive(context: Context,intent: Intent){val id=intent.data?.lastPathSegment?:return;val result=goAsync();CoroutineScope(Dispatchers.IO).launch {try{LocalReminders.deliver(context.applicationContext,id)}finally{result.finish()}}}
}
class ReminderRestoreReceiver: BroadcastReceiver() {
    override fun onReceive(context: Context,intent: Intent){val result=goAsync();CoroutineScope(Dispatchers.IO).launch {try{LocalReminders.rebuild(context.applicationContext);BackgroundSync.enqueue(context)}finally{result.finish()}}}
}
