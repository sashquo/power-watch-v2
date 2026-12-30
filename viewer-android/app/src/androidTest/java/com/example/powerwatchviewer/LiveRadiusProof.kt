package com.example.powerwatchviewer

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveRadiusProof {
    @Test fun garminSdkAcceptsAnActualViewerSchedule() = runBlocking {
        val context = proofContext("liveRadius")
        assertTrue("Viewer must already have a private session", Repository(context).connected)
        val prefs = RadiusSync.prefs(context)
        val prior = prefs.getString("sent_at", null)
        val enabled = prefs.getBoolean("enabled", false)
        val work = androidx.work.WorkManager.getInstance(context)
        prefs.edit().putBoolean("enabled", true).apply()
        try {
            val id = requireNotNull(RadiusSync.enqueue(context, manual = true))
            val accepted = withTimeoutOrNull(45_000) {
                var state: androidx.work.WorkInfo.State?
                do {
                    delay(300)
                    state = work.getWorkInfoById(id).get(2, java.util.concurrent.TimeUnit.SECONDS)?.state
                } while (state?.isFinished != true)
                state == androidx.work.WorkInfo.State.SUCCEEDED &&
                    prefs.getString("sent_at", null)?.let { it != prior } == true
            }
            if (accepted == null) work.cancelWorkById(id)
            assertTrue("Expected new Garmin Connect SDK acceptance", accepted == true)
        } finally {
            prefs.edit().putBoolean("enabled", enabled).apply()
        }
    }
}
