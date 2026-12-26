package com.example.powerwatchviewer

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

class MainActivity: ComponentActivity() {
    private lateinit var model: ViewerModel
    private val tab=mutableStateOf("today")
    private val navigationRequest=mutableLongStateOf(0L)
    private val navigationChange=mutableStateOf<String?>(null)
    private fun readNavigation(intent: Intent) {
        PushNotifications.fromIntent(this,intent)
        navigationChange.value=intent.getStringExtra("change_id")?.takeIf {it.matches(Regex("[a-zA-Z0-9-]{1,80}"))}
        tab.value = if (navigationChange.value != null) "changes" else "today"
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        model=ViewModelProvider(this)[ViewerModel::class.java]
        readNavigation(intent)
        if(savedInstanceState==null&&(intent.hasExtra("screen")||intent.hasExtra("change_id")))navigationRequest.longValue=1
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            ViewerScreen(state, model, tab.value, navigationRequest.longValue, navigationChange.value)
        }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { while(true) { model.refresh();delay(60_000) } } }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent);setIntent(intent);readNavigation(intent);navigationRequest.longValue++;model.refresh() }
}
