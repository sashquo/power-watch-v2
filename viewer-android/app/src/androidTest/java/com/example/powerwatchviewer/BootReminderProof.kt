package com.example.powerwatchviewer

import android.Manifest
import android.app.NotificationManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Opt-in two-stage proof: host actually reboots the emulator between these methods. */
@RunWith(AndroidJUnit4::class)
class BootReminderProof {
    @get:Rule val permission=GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    @Test fun prepareCachedScheduleForActualReboot() {
        val c=InstrumentationRegistry.getInstrumentation().targetContext;val dir=c.getExternalFilesDir(null)!!
        org.junit.Assume.assumeTrue(File(dir,"boot-proof-opt-in").exists())
        val now=System.currentTimeMillis();localFixture(c,now+62*60000,now+3*3600000);LocalReminders.rebuild(c)
        assertTrue(LocalReminders.exact(c));val r=LocalReminders.pending(c).first {it.kind=="hour-start"}
        File(dir,"boot-proof-pending.json").writeText(JSONObject().put("id",r.id).put("at",r.at).put("prepared_at",now).put("source","TEST cached schedule").toString())
    }
    @Test fun assertAlarmDeliveredAfterActualOfflineReboot() {
        val c=InstrumentationRegistry.getInstrumentation().targetContext;val dir=c.getExternalFilesDir(null)!!;val file=File(dir,"boot-proof-pending.json")
        org.junit.Assume.assumeTrue(file.exists());val pending=JSONObject(file.readText());val id=pending.getString("id")
        val manager=c.getSystemService(NotificationManager::class.java)
        try {assertTrue("Wait until scheduled alarm before invoking this stage",System.currentTimeMillis()>=pending.getLong("at"));val active=manager.activeNotifications.single {it.tag==id};assertTrue(active.notification.extras.getString("android.title")!!.startsWith("🔴 Вимкнуть о "));assertTrue(PushNotifications.seen(c,id));assertTrue(android.os.SystemClock.elapsedRealtime()<5*60000)
            File(dir,"boot-proof-result.json").writeText(JSONObject().put("result","PASS").put("tested_at",java.time.Instant.now().toString()).put("real_emulator_reboot",true).put("notification_active",true).put("activity_launched",false).put("source","TEST cached schedule, not an official plan").toString(2))
        }finally{manager.cancel(id,0);c.getSharedPreferences("push-seen",0).edit().remove(id).commit();clearLocalFixture(c);file.delete();File(dir,"boot-proof-opt-in").delete()}
    }
}
