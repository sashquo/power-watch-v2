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
            val boxes = JSONObject(geometry).getJSONArray("boxes").toString()
            if (key=="original") originalBoxes = boxes else assertEquals(originalBoxes,boxes)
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
        gesture("summary")
        waitStudio("document.querySelector('details').open && !!document.querySelector('#load')")
        gesture("#load",.3f,.6f)
        waitStudio("document.querySelector('#load').value !== '420'")
        gesture(".availability label:first-child input")
        waitStudio("document.querySelector('.battery strong').textContent==='—'")
        gesture(".availability label:first-child input")
        gesture(".availability label:last-child input")
        waitStudio("!document.querySelector('.events') && document.querySelector('.instrument')")
        gesture(".availability label:last-child input")
        gesture(".modes button:nth-child(2)")
        waitStudio("document.querySelector('.app .studio').dataset.mode==='1'")
        capture("charging")
        gesture(".modes button:nth-child(3)")
        waitStudio("document.querySelector('.battery').innerText.includes('Очікування')")
        gesture(".modes button:last-child")
        waitStudio("document.querySelector('.battery').innerText.includes('Повний заряд')")
        gesture("summary")
        waitStudio("!document.querySelector('details').open && !!document.querySelector('.plot')")
        // Re-project the original capture time and its timeout through the production Kotlin adapter.
        val recording=file("replay.json")
        val at=Instant.parse(recording.getString("as_of"))
        val model=studioDay(ViewerState(connected=true),at.toEpochMilli()).put("palette",3)
        compose.runOnIdle { payload.value=model.put("energy",projectStudioEnergy(recording,at)).toString() }
        compose.waitForIdle()
        waitStudio("document.querySelector('.battery strong').textContent.includes('45')")
        assertEquals("Немає даних",studioEval("document.querySelector('h1').innerText"))
        assertTrue(studioEval("document.querySelector('.readings').innerText").contains("218"))
        assertEquals("2",studioEval("document.querySelector('.curve').getAttribute('d').split('M').length-1"))
        assertEquals("0",studioEval("document.querySelectorAll('.forecast').length"))
        capture("recorded")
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
