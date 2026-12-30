package com.example.powerwatchviewer

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.Instant

class StudioProofTest {
    @get:Rule val compose = createComposeRule()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val files by lazy { File(inst.targetContext.filesDir,"v17").apply { mkdirs() } }

    private fun capture(name: String) {
        Thread.sleep(800)
        val web = IntArray(2)
        var width = 0
        var height = 0
        inst.runOnMainSync {
            val page = checkNotNull(studioView())
            page.getLocationOnScreen(web)
            width = page.width
            height = page.height
        }
        val screen = checkNotNull(inst.uiAutomation.takeScreenshot())
        val image = Bitmap.createBitmap(screen,web[0],web[1],width,height)
        File(files,"$width-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
        image.recycle()
        screen.recycle()
    }

    private fun gesture(selector: String, x1: Float=.5f, x2: Float=x1, slide: Int=0) {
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

    @Test fun compareSourceAndViewer() {
        val assets = inst.context.assets
        assumeTrue("Optional comparison requires the local ZIP and recording",
            assets.list("")?.contains("fixture.json")==true)
        fun file(name: String) = assets.open(name).bufferedReader().use { JSONObject(it.readText()) }
        val reference = mutableStateOf(true)
        val payload = mutableStateOf(file("fixture.json").toString())
        var refreshCount = 0
        var lastAction = ""
        var originalBoxes = ""
        compose.setContent {
            Box(Modifier.fillMaxSize().systemBarsPadding()) {
                if(reference.value) {
                    AndroidView(modifier=Modifier.fillMaxSize(),
                        factory={ StudioSurface(it,assets,"reference") },
                        onRelease={ it.destroy() },update={})
                } else {
                    StudioDashboard(payload.value,0,{ lastAction=it }, {refreshCount++})
                }
            }
        }
        for (key in listOf("original","viewer")) {
            compose.runOnIdle { reference.value=key=="original" }
            compose.waitForIdle()
            waitStudio("!!document.querySelector('.plot') && document.fonts.status==='loaded'")
            Thread.sleep(1600)
            assertEquals("Світла немає",studioEval("document.querySelector('h1').innerText"))
            assertEquals("true",studioEval("document.documentElement.scrollWidth<=innerWidth"))
            val geometry=studioEval("""JSON.stringify({width:innerWidth,height:innerHeight,
                webgl:!!document.querySelector('#bg').getContext('webgl'),
                reduce:matchMedia('(prefers-reduced-motion:reduce)').matches,
                boxes:[...document.querySelectorAll('summary,h1,.eta,.dial,.battery,.instrument,.plot,.events,.row,.stats,.ch,.palettes,footer')].map(el=>{
                  const {x,y,width,height}=el.getBoundingClientRect();return [el.className||el.tagName,x,y,width,height]})})""")
            File(files,studioEval("innerWidth")+"-"+key+".json").writeText(geometry)
            // The event pair now precedes the instrument. Preserve v17 component
            // dimensions independently of the intentional vertical reordering.
            val boxes=studioEval("""JSON.stringify(['.dial','.battery','.instrument','.plot'].map(s=>{
                const r=document.querySelector(s).getBoundingClientRect()
                return [s,r.x,r.width,s==='.instrument'?0:r.height]
            }))""")
            if (key=="original") originalBoxes = boxes else {
                // The dial is capped at its original width. The rest of the
                // interface now uses 14px side margins even on a wide Pixel.
                val old=JSONArray(originalBoxes)
                val current=JSONArray(boxes)
                for (i in 0 until old.length()) {
                    val src=old.getJSONArray(i)
                    val dst=current.getJSONArray(i)
                    assertTrue(dst.getDouble(2)>=src.getDouble(2)-1)
                    if (i<2) assertEquals(src.getDouble(2)/src.getDouble(3),dst.getDouble(2)/dst.getDouble(3),.015)
                }
                assertEquals("true",studioEval("Math.abs(document.querySelector('.instrument').getBoundingClientRect().width-(innerWidth-28))<1"))
                assertEquals("2",studioEval("document.querySelectorAll('.upcoming .ev').length"))
                assertEquals("true",studioEval("document.querySelector('.events').getBoundingClientRect().bottom<=document.querySelector('.instrument').getBoundingClientRect().top"))
            }
            capture("$key-top")
            studioEval("window.scrollTo(0,document.querySelector('.instrument').offsetTop-20)")
            capture("$key-chart")
            studioEval("window.scrollTo(0,document.body.scrollHeight)")
            capture("$key-end")
            studioEval("window.scrollTo(0,0)")
        }
        // Real motion events, not DOM click() calls.
        gesture(".scene")
        assertEquals("plan",lastAction)
        gesture(".scene",slide=-220)
        waitStudio("scrollY > 0")
        studioEval("document.querySelector('.instrument').scrollIntoView()")
        Thread.sleep(400)
        gesture(".tabs button:last-child")
        waitStudio("document.querySelector('.tabs button:last-child').getAttribute('aria-pressed')==='true'")
        gesture(".plot input",.2f,.78f)
        waitStudio("!!document.querySelector('.chartHead output')")
        capture("touch")
        studioEval("window.scrollTo(0,0)")
        waitStudio("scrollY === 0")
        Thread.sleep(450)
        gesture(".scene",slide=140)
        waitStudio("scrollY === 0")
        assertEquals(1,refreshCount)
        assertEquals("0",studioEval("document.querySelectorAll('.simulator,summary,#load,.modes,.availability').length"))
        assertEquals("false",studioEval("document.body.innerText.includes('Симуляція')"))
        // Re-project the original capture time and its timeout through the production Kotlin adapter.
        val recording=file("replay.json")
        val at=Instant.parse(recording.getString("as_of"))
        val model=studioDay(ViewerState(connected=true),at.toEpochMilli()).put("palette",3)
        compose.runOnIdle { payload.value=model.put("energy",projectStudioEnergy(recording,at)).toString() }
        compose.waitForIdle()
        waitStudio("document.querySelector('.battery strong').textContent.includes('45')")
        assertEquals("Немає даних",studioEval("document.querySelector('h1').innerText"))
        assertTrue(studioEval("document.querySelector('.readings').innerText").contains("218"))
        // Reset the battery tab selected by the touch test before checking CDC gaps.
        studioEval("document.querySelector('.tabs button:first-child').click()")
        waitStudio("document.querySelector('.curve').getAttribute('d').split('M').length-1===2")
        assertEquals("0",studioEval("document.querySelectorAll('.forecast').length"))
        assertEquals("0",studioEval("document.querySelectorAll('.instrument time,.sample-line,.supply').length"))
        assertEquals("19:18:00",studioEval("document.querySelector('footer time').innerText"))
        capture("recorded")
        val idle=projectStudioEnergy(recording,at)
        val reading=idle.getJSONObject("current").put("battery_direction",0)
            .put("battery_soc_pct",100).put("output_total_w",0).put("input_total_w",0)
        compose.runOnIdle { payload.value=model.put("energy",idle).toString() }
        compose.waitForIdle()
        waitStudio("document.querySelector('.battery').innerText.includes('Повний заряд') && document.querySelectorAll('.readings strong').length===2")
        reading.put("output_total_w",125)
        compose.runOnIdle { payload.value=model.put("energy",idle).toString() }
        compose.waitForIdle()
        waitStudio("document.querySelector('.readings').innerText.includes('125')")
        assertEquals(1,refreshCount)
        compose.runOnIdle { payload.value=model.put("energy",projectStudioEnergy(recording,at.plusSeconds(180))).toString() }
        compose.waitForIdle()
        waitStudio("document.querySelector('.battery strong').textContent==='—' && !document.querySelector('.instrument')")
        capture("stale")
        studioEval("document.querySelector('footer').scrollIntoView()")
        Thread.sleep(400)
        gesture("footer")
        assertEquals("radius",lastAction)
    }
}
