package com.example.powerwatch

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private val diagnostics = java.util.concurrent.Executors.newSingleThreadExecutor()
    private lateinit var urlField: EditText
    private lateinit var tokenField: EditText
    private lateinit var statusField: TextView
    private val refreshHandler=android.os.Handler(android.os.Looper.getMainLooper())
    private val refreshTick=object: Runnable { override fun run() { refreshStatus();refreshHandler.postDelayed(this,5000) } }
    private fun refreshStatus() {
        if(diagnostics.isShutdown)return
        diagnostics.execute {
            val p=Settings.prefs(this);val key=Settings.token(this)
            val active=Settings.enabled(this)&&System.currentTimeMillis()-p.getLong("last_tick",0)<60_000
            val id=runCatching { SensorConfig.checked(Settings.url(this),key).keyId }.getOrDefault("невірний формат")
            val queued=Outbox(this).use { it.count() }
            val report="Sensor 0.2.1 · ${Settings.id(this)}\nМонітор: ${if(active)"працює" else "зупинено / не підтверджено"}\nЖивлення: ${p.getString("last_confirmed","UNKNOWN")}\nЧерга: $queued\nКлюч: ${key.length} символів · ID $id\nПеревірка: ${p.getString("probe_status","ще не виконана")}\nОстання спроба: ${p.getString("last_attempt","ще немає")}\nОстання доставка: ${p.getString("last_sent","ще немає")}\nНадсилання: ${Settings.report(this)}\nОстання подія: ${p.getString("last_capture","ще немає")}"
            runOnUiThread { if(!isDestroyed)statusField.text=report }
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 24)
        }
        fun heading(text: String) = root.addView(TextView(this).apply { this.text = text; textSize = 18f })
        heading("Power Watch Sensor · 0.2.1")
        heading("Зарядка лише від контрольованої розетки. Потрібен незалежний інтернет.")
        val url = EditText(this).apply {
            hint = "https://YOUR-WORKER.workers.dev"
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setText(Settings.url(this@MainActivity).ifBlank { SensorConfig.DEFAULT_SERVER })
        }
        val token = EditText(this).apply {
            hint = "DEVICE_TOKEN — 64 символи"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
            setText(Settings.token(this@MainActivity))
        }
        root.addView(url)
        root.addView(token)
        val status = TextView(this).apply { text = "ID: ${Settings.id(this@MainActivity)}\nEnabled: ${Settings.enabled(this@MainActivity)}\n${Settings.report(this@MainActivity)}" }
        urlField=url;tokenField=token;statusField=status
        root.addView(status)
        root.addView(Button(this).apply {
            text="Імпортувати SENSOR_PRIVATE.txt"
            setOnClickListener { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type="text/plain";addCategory(Intent.CATEGORY_OPENABLE) },201) }
        })
        root.addView(Button(this).apply {
            text="Вставити точну адресу Power Watch"
            setOnClickListener { url.setText(SensorConfig.DEFAULT_SERVER) }
        })
        root.addView(Button(this).apply {
            text="Зберегти й перевірити з’єднання"
            setOnClickListener {
                val config=runCatching { SensorConfig.checked(url.text.toString(),token.text.toString()) }.getOrElse { status.text=it.message;return@setOnClickListener }
                val enabled=Settings.enabled(this@MainActivity)
                runCatching { Settings.configure(this@MainActivity,config.url,config.token,enabled) }.onFailure { status.text="Не збережено ключ: ${it.javaClass.simpleName}";return@setOnClickListener }
                Settings.prefs(this@MainActivity).edit().putString("probe_status","Перевіряємо HTTPS та ключ…").apply()
                diagnostics.execute {
                    val stored=SensorConfig(config.url,Settings.token(this@MainActivity))
                    val result=try { SensorTransport.probe(stored) }catch(error: Exception){SensorTransport.failureMessage(error)}
                    Settings.prefs(this@MainActivity).edit().putString("probe_status",result).apply()
                    if(enabled&&result.startsWith("З’єднання працює"))runOnUiThread { if(!isDestroyed)startForegroundService(Intent(this@MainActivity,MonitorService::class.java)) }
                    refreshStatus()
                }
            }
        })
        root.addView(Button(this).apply {
            text = "Зберегти та почати моніторинг"
            setOnClickListener {
                val config=runCatching { SensorConfig.checked(url.text.toString(),token.text.toString()) }.getOrElse { status.text=it.message;return@setOnClickListener }
                runCatching { Settings.configure(this@MainActivity,config.url,config.token) }.onFailure { status.text="Не збережено ключ: ${it.javaClass.simpleName}";return@setOnClickListener }
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
                }
                startForegroundService(Intent(this@MainActivity, MonitorService::class.java))
                status.text = "Моніторинг активовано. Перевір постійну нотифікацію."
            }
        })
        root.addView(Button(this).apply {
            text = "Налаштування роботи без енергозбереження"
            setOnClickListener { startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        })
        root.addView(Button(this).apply {
            text = "Зупинити моніторинг"
            setOnClickListener {
                Settings.prefs(this@MainActivity).edit().putBoolean("enabled",false).apply()
                stopService(Intent(this@MainActivity,MonitorService::class.java))
                status.text = "Моніторинг зупинено"
            }
        })
        root.addView(Button(this).apply {
            text = "Оновити стан"
            setOnClickListener { refreshStatus() }
        })
        setContentView(ScrollView(this).apply { addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT)) })
    }
    @Deprecated("Android Activity callback")
    override fun onActivityResult(requestCode: Int,resultCode: Int,data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=201||resultCode!=RESULT_OK)return
        val uri=data?.data?:return
        val config=runCatching {
            contentResolver.openInputStream(uri).use { input ->
                require(input!=null);val out=java.io.ByteArrayOutputStream();val buf=ByteArray(1024)
                while(out.size()<=8192) { val n=input.read(buf,0,minOf(buf.size,8193-out.size()));if(n<0)break;out.write(buf,0,n) }
                SensorConfig.fromFile(out.toString("UTF-8"))
            }
        }.getOrElse { statusField.text=it.message;return }
        urlField.setText(config.url);tokenField.setText(config.token)
        statusField.text="Імпортовано налаштування Sensor. ID ключа: ${config.keyId}. Натисніть «Зберегти й перевірити з’єднання»."
    }
    override fun onResume() { super.onResume();refreshHandler.post(refreshTick) }
    override fun onPause() { refreshHandler.removeCallbacks(refreshTick);super.onPause() }
    override fun onDestroy() { diagnostics.shutdown();super.onDestroy() }
}
