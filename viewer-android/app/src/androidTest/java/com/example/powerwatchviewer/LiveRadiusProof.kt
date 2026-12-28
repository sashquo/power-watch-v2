package com.example.powerwatchviewer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveRadiusProof {
    @Test fun garminSdkAcceptsAnActualViewerSchedule() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveRadius") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("Viewer must already have a private session", Repository(context).connected)
        val prefs = RadiusSync.prefs(context)
        val prior = prefs.getString("sent_at", null)
        prefs.edit().putBoolean("enabled", true).apply()
        RadiusSync.enqueue(context, manual = true)

        val accepted = withTimeoutOrNull(45_000) {
            while (prefs.getString("status", null) == "Оновлюю графік…") delay(400)
            prefs.getString("sent_at", null)?.let { it != prior } == true
        }
        assertTrue(
            "Expected new Garmin Connect SDK acceptance. Status: ${prefs.getString("status", null)}",
            accepted == true
        )
    }
}
