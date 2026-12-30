package com.example.powerwatchviewer

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.json.JSONArray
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

internal fun studioGesture(selector: String, x1: Float=.5f, x2: Float=x1, slide: Int=0) {
    val inst = InstrumentationRegistry.getInstrumentation()
    val box=JSONArray(studioEval("(()=>{const b=document.querySelector('$selector').getBoundingClientRect();return [b.x,b.y,b.width,b.height,devicePixelRatio]})()"))
    val origin = IntArray(2)
    inst.runOnMainSync { studioView()!!.getLocationOnScreen(origin) }
    val scale=box.getDouble(4).toFloat()
    val time=SystemClock.uptimeMillis()
    val steps = if(slide==0 && x1==x2) 1 else 16
    for(i in 0..steps) {
        val action=when(i){0->MotionEvent.ACTION_DOWN;steps->MotionEvent.ACTION_UP;else->MotionEvent.ACTION_MOVE}
        val p=i.toFloat()/steps
        val x=origin[0]+(box.getDouble(0)+box.getDouble(2)*(x1+p*(x2-x1))).toFloat()*scale
        val y=origin[1]+(box.getDouble(1)+box.getDouble(3)*.5+p*slide).toFloat()*scale
        val e=MotionEvent.obtain(time,SystemClock.uptimeMillis(),action,x,y,0)
        e.source=InputDevice.SOURCE_TOUCHSCREEN
        check(inst.uiAutomation.injectInputEvent(e,true))
        e.recycle()
        Thread.sleep(14)
    }
    Thread.sleep(360)
}
