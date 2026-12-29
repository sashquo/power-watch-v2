package com.example.powerwatchviewer

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.AssetManager
import android.net.Uri
import android.view.MotionEvent
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.json.JSONObject
import java.io.ByteArrayInputStream

private const val ORIGIN = "https://appassets.androidplatform.net/v17/"
private val assetName = Regex("[a-z0-9-]+[.](html|js|css|svg|woff2)")
private val action = Regex("plan|radius|palette/[0-4]|sensor/[0-9]{1,15}|change/[a-zA-Z0-9-]{1,80}")

/** Local assets only. No JS interface, network, arbitrary URLs or session cookies. */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
internal class StudioSurface(
    context: Context,
    private val files: AssetManager = context.assets,
    private val folder: String = "v17"
) : WebView(context) {
    var onAction: (String) -> Unit = {}
    var refresh: () -> Unit = {}
    private var ready = false
    private var model: String? = null
    private var receiver: WebMessagePort? = null
    private var pullY = Float.NaN
    private var pullX = 0f
    // Intercept only vertical swipes that began at the top, never a scrub or a mid-page scroll.
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val density = resources.displayMetrics.density
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pullY = if (scrollY <= 0) event.rawY else Float.NaN
                pullX = event.rawX
            }
            MotionEvent.ACTION_MOVE -> if (scrollY>0 || kotlin.math.abs(event.rawX - pullX)>28*density) pullY=Float.NaN
            MotionEvent.ACTION_UP -> {
                if (event.rawY-pullY>88*density && scrollY<=0) refresh()
                pullY=Float.NaN
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> pullY=Float.NaN
        }
        return super.dispatchTouchEvent(event)
    }

    init {
        setBackgroundColor(0xff06070a.toInt())
        settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            setGeolocationEnabled(false)
            javaScriptCanOpenWindowsAutomatically = false
            useWideViewPort = true
            setSupportZoom(false)
        }
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                fun denied() = WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden",
                    emptyMap(), ByteArrayInputStream(byteArrayOf()))
                val name = request.url.toString().removePrefix(ORIGIN)
                if (request.method != "GET" || !assetName.matches(name)) return denied()
                val type = when (name.substringAfterLast('.')) {
                    "html" -> "text/html"
                    "css" -> "text/css"
                    "js" -> "application/javascript"
                    "woff2" -> "font/woff2"
                    else -> "image/svg+xml"
                }
                return try {
                    WebResourceResponse(type, if (type=="font/woff2") null else "UTF-8", files.open("$folder/$name"))
                } catch (_: java.io.IOException) { denied() }
            }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun onPageFinished(view: WebView, url: String) {
                if (url == ORIGIN+"index.html") {
                    val ports = createWebMessageChannel()
                    receiver?.close()
                    receiver = ports[0]
                    ports[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                        override fun onMessage(port: WebMessagePort, message: WebMessage) {
                            val path = message.data ?: return
                            if (action.matches(path)) onAction(path)
                        }
                    })
                    postWebMessage(WebMessage("studio", arrayOf(ports[1])), Uri.parse("https://appassets.androidplatform.net"))
                    ready = true
                    render()
                }
            }
        }
        loadUrl(ORIGIN+"index.html")
    }

    fun update(json: String) {
        if (json == model) return
        model = json
        render()
    }

    private fun render() {
        val data = model ?: return
        if (ready) evaluateJavascript("window.renderStudio(JSON.parse(" + JSONObject.quote(data) + "))", null)
    }

    fun leaveSimulation() {
        evaluateJavascript("document.querySelector('details')?.removeAttribute('open')", null)
    }

    override fun destroy() {
        receiver?.close()
        super.destroy()
    }
}

@Composable
internal fun StudioDashboard(
    data: String, requestTop: Long, onAction: (String) -> Unit, refresh: () -> Unit
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var surface by remember { mutableStateOf<StudioSurface?>(null) }
    DisposableEffect(lifecycle, surface) {
        val page = surface
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> { page?.leaveSimulation(); page?.onPause() }
                Lifecycle.Event.ON_RESUME -> page?.onResume()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(requestTop, surface) {
        if (requestTop>0) { surface?.leaveSimulation(); surface?.evaluateJavascript("window.scrollTo(0,0)", null) }
    }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context -> StudioSurface(context).also { surface=it } },
        onRelease = { it.stopLoading(); it.destroy() },
        update = { page ->
            page.onAction = onAction
            page.refresh = refresh
            page.update(data)
        }
    )
}
