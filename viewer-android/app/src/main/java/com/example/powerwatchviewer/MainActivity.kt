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
    private val homeRequest = mutableLongStateOf(0L)

    private fun handleNotification(intent: Intent) {
        PushNotifications.fromIntent(this,intent)
        if (intent.hasExtra("screen") || intent.hasExtra("change_id")) homeRequest.longValue++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        model=ViewModelProvider(this)[ViewerModel::class.java]
        if (savedInstanceState == null) handleNotification(intent) else PushNotifications.fromIntent(this, intent)
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            ViewerScreen(state, model, homeRequest.longValue)
        }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { while(true) { model.refresh();delay(60_000) } } }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotification(intent)
        model.refresh()
    }
}
