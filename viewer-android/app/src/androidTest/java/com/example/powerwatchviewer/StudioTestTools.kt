package com.example.powerwatchviewer

import android.view.View
import android.view.ViewGroup
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.json.JSONTokener
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal fun studioView(): StudioSurface? {
    fun find(view: View): StudioSurface? {
        if (view is StudioSurface) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
        return null
    }
    val activities = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
    return activities.firstNotNullOfOrNull { find(it.window.decorView) }
}

internal fun studioEval(script: String): String {
    val latch = CountDownLatch(1)
    var result = ""
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val view = studioView()
        if (view == null) latch.countDown()
        else view.evaluateJavascript(script) {
            result = if (it==null || it=="null") "" else JSONTokener(it).nextValue().toString()
            latch.countDown()
        }
    }
    check(latch.await(10, TimeUnit.SECONDS)) { "Renderer not responding" }
    return result
}

internal fun waitStudio(expression: String = "!!document.querySelector('.app')") {
    repeat(100) {
        if (studioEval("Boolean($expression)") == "true") return
        Thread.sleep(80)
    }
    val context = studioEval("document.querySelector('.app')?.innerText?.slice(0,350)")
    error("Studio condition failed: $expression. Rendered: $context")
}
