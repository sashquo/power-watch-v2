package com.example.powerwatchviewer

import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in fixture only: never pair a production session for an APK storage upgrade check. */
class UpgradeProof060 {
    @Test fun encryptedSessionSettingsAndOfflineCacheSurviveInstallOver051() {
        val stage=InstrumentationRegistry.getArguments().getString("upgrade060")
        assumeTrue(stage in listOf("prepare","verify"))
        val c=InstrumentationRegistry.getInstrumentation().targetContext
        val repo=Repository(c)
        val version=c.packageManager.getPackageInfo(c.packageName,0).versionName
        if(stage=="prepare") {
            assertEquals("0.5.1",version)
            c.getSharedPreferences("viewer",0).edit().putString("server","https://example.invalid").putString("schedule-selection","default").commit()
            repo.vault.put("session","TEST-UPGRADE-060")
            repo.save("/TEST-upgrade",JSONObject().put("TEST",42))
            repo.rememberChanges(JSONObject().put("changes",org.json.JSONArray().put(JSONObject().put("id","TEST-upgrade-change").put("detected_at","2026-11-03T00:00:00Z").put("days",org.json.JSONArray()))))
        } else {
            assertEquals("0.6.0",version);assertEquals("TEST-UPGRADE-060",repo.vault.get("session"))
            assertEquals("https://example.invalid",repo.server);assertEquals(42,repo.cached("/TEST-upgrade")!!.getInt("TEST"))
            assertTrue(repo.changeHistory().any {it.optString("id")=="TEST-upgrade-change"})
            repo.vault.remove("session")
            c.getSharedPreferences("viewer",0).edit().clear().commit()
        }
    }
}
