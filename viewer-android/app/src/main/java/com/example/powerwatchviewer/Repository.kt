package com.example.powerwatchviewer

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.net.URI
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

fun validServer(value: String): Boolean = try {
    val u = URI(value)
    u.scheme == "https" && !u.host.isNullOrBlank() && u.userInfo == null && u.query == null && u.fragment == null && (u.path.isNullOrBlank() || u.path == "/")
} catch (_: Exception) { false }
class ApiException(val status: Int): Exception("HTTP $status")
class Repository(private val context: Context) {
    companion object { private val cacheLock=Any() }
    val vault = Vault(context)
    private val prefs = context.getSharedPreferences("viewer", Context.MODE_PRIVATE)
    private val cache = File(context.filesDir, "api-cache").apply { mkdirs() }
    private val historyDir=File(context.filesDir,"change-history").apply {mkdirs()}
    val server: String get() = prefs.getString("server", "https://power-watch.power-watch-worker.workers.dev") ?: ""
    private val selection: String get() = prefs.getString("schedule-selection", "default") ?: "default"
    internal val radiusSelection: String get() = selection
    internal val radiusSessionExpiresAt: String? get() = prefs.getString("expires", null)
    val connected: Boolean get() = server.isNotBlank() && vault.get("session").isNotBlank()
    private val installId: String get() = prefs.getString("install", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("install", it).commit() }
    private fun file(path: String,origin: String=server,token: String=vault.get("session"),group: String=selection): AtomicFile {
        val digest = MessageDigest.getInstance("SHA-256").digest((origin+"|"+token+"|"+group+"|"+path).toByteArray()).joinToString("") { "%02x".format(it) }
        return AtomicFile(File(cache, digest))
    }
    fun cached(path: String): JSONObject? = synchronized(cacheLock) {
        try { JSONObject(String(file(path).readFully(), Charsets.UTF_8)) } catch (_: Exception) {
            // Retain offline data when upgrading from the original, unscoped cache.
            if(selection!="default")return@synchronized null
            runCatching {
                val digest=MessageDigest.getInstance("SHA-256").digest((server+"|"+vault.get("session")+"|"+path).toByteArray()).joinToString("") { "%02x".format(it) }
                JSONObject(String(AtomicFile(File(cache,digest)).readFully(),Charsets.UTF_8)).also { save(path,it) }
            }.getOrNull()
        }
    }
    private fun historyFile(origin: String=server,token: String=vault.get("session"),group: String=selection): AtomicFile {
        val scope=if(group=="default")BuildConfig.DEFAULT_GROUP else group
        val digest=MessageDigest.getInstance("SHA-256").digest((origin+"|"+token+"|"+scope).toByteArray()).joinToString(""){"%02x".format(it)}
        return AtomicFile(File(historyDir,digest))
    }
    fun changeHistory(): List<JSONObject> = synchronized(cacheLock) {runCatching {JSONObject(String(historyFile().readFully(),Charsets.UTF_8)).getJSONArray("changes").objects()}.getOrDefault(emptyList())}
    internal fun rememberChanges(data: JSONObject,origin: String=server,token: String=vault.get("session"),group: String=selection)=synchronized(cacheLock) {
        if(origin!=server||token!=vault.get("session")||group!=selection)return@synchronized
        val incoming=data.optJSONArray("changes")?.objects()?:data.optJSONObject("change")?.let {listOf(it)}?:emptyList()
        if(incoming.isEmpty())return@synchronized
        val merged=(incoming+changeHistory()).distinctBy {it.optString("id")}.sortedWith(compareByDescending<JSONObject>{it.optString("detected_at")}.thenByDescending{it.optString("id")})
        val target=historyFile(origin,token,group);val stream=target.startWrite()
        try{stream.write(JSONObject().put("changes",JSONArray(merged)).toString().toByteArray());target.finishWrite(stream)}catch(e: Exception){target.failWrite(stream);throw e}
    }
    internal fun save(path: String, data: JSONObject,origin: String=server,token: String=vault.get("session"),group: String=selection) = synchronized(cacheLock) {
        if(origin!=server||token!=vault.get("session")||group!=selection)return@synchronized
        val f = file(path,origin,token,group); val stream = f.startWrite()
        try { stream.write(data.toString().toByteArray()); f.finishWrite(stream) } catch (e: Exception) { f.failWrite(stream); throw e }
        cache.listFiles()?.sortedByDescending { it.lastModified() }?.drop(100)?.forEach { it.delete() }
    }
    suspend fun request(path: String, method: String = "GET", data: JSONObject? = null, origin: String = server, token: String = vault.get("session"), timeoutMillis: Int = 15000, cacheResponse: Boolean = true): JSONObject = withContext(Dispatchers.IO) {
        check(validServer(origin)) { "Потрібна HTTPS адреса сервера" }
        val requestSelection=selection
        val c = URL(origin.trimEnd('/') + path).openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false
            if (!cacheResponse) c.useCaches = false
            c.connectTimeout = minOf(12000,timeoutMillis); c.readTimeout = timeoutMillis; c.requestMethod = method
            c.setRequestProperty("Accept", "application/json")
            if(token.isNotBlank()) c.setRequestProperty("Authorization", "Bearer $token")
            if(data != null) { c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(data.toString().toByteArray()) } }
            if(c.responseCode !in 200..299) throw ApiException(c.responseCode)
            val result = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            if(method == "GET" && cacheResponse) {save(path, result,origin,token,requestSelection);if(path.startsWith("/v1/changes"))rememberChanges(result,origin,token,requestSelection)}
            if(method=="GET"&&path in listOf("/v1/status","/v1/schedule","/v1/viewer/preferences")&&origin==server&&token==vault.get("session")&&requestSelection==selection)LocalReminders.rebuild(context)
            result
        } finally { c.disconnect() }
    }
    suspend fun pair(origin: String, code: String) {
        val result = request("/v1/viewer/pair", "POST", JSONObject().put("code", code.trim()).put("installation_id", installId), origin, "")
        val token = result.getString("token"); require(token.length == 64)
        withContext(Dispatchers.IO) {
            RadiusSync.reset(context)
            LocalReminders.clear(context);vault.put("session", token); cache.listFiles()?.forEach { it.delete() };historyDir.listFiles()?.forEach {it.delete()}
            prefs.edit().putString("server", origin.trimEnd('/')).putString("expires", result.getString("expires_at")).remove("synced").commit()
        }
    }
    suspend fun disconnect() {
        request("/v1/viewer/session", "DELETE")
        withContext(Dispatchers.IO) { LocalReminders.clear(context);vault.remove("session");vault.remove("location"); cache.listFiles()?.forEach { it.delete() };historyDir.listFiles()?.forEach {it.delete()}; prefs.edit().remove("server").remove("synced").remove("schedule-selection").commit() }
    }
    fun syncTime(): String? = prefs.getString("synced", null)
    fun markSync(iso: String) { prefs.edit().putString("synced", iso).apply() }
    fun selectGroup(group: String) {
        LocalReminders.clear(context)
        synchronized(cacheLock) {
        if (group != selection) RadiusSync.reset(context)
        prefs.edit().putString("schedule-selection",group).remove("synced").commit()
        cache.listFiles()?.forEach { it.delete() }
        }
    }
    fun diagnostic(): String = "Power Watch Viewer ${BuildConfig.VERSION_NAME}\nAPI v1\nLast sync: ${syncTime() ?: "none"}\nSession configured: $connected\nFirebase: ${PushSupport.available(context)}\nNo addresses, credentials, push tokens or event history included."
}
