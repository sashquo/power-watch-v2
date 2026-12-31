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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

fun validServer(value: String): Boolean = try {
    val u = URI(value)
    u.scheme == "https" && !u.host.isNullOrBlank() && u.userInfo == null && u.query == null && u.fragment == null && (u.path.isNullOrBlank() || u.path == "/")
} catch (_: Exception) { false }
class ApiException(val status: Int): Exception("HTTP $status")
class Repository(private val context: Context) {
    companion object {
        private val cacheLock = Any()
        private val sessionLock = Any()
        private val gridGeneration = java.util.concurrent.atomic.AtomicLong()
        private val orderedReads = listOf("/v1/status", "/v1/schedule", "/v1/viewer/preferences").associateWith { Mutex() }
    }
    val vault = Vault(context)
    private val prefs = context.getSharedPreferences("viewer", Context.MODE_PRIVATE)
    private val cache = File(context.filesDir, "api-cache").apply { mkdirs() }
    private val historyDir=File(context.filesDir,"change-history").apply {mkdirs()}
    val server: String get() = vault.session()?.origin ?: prefs.getString("server", "https://power-watch.power-watch-worker.workers.dev") ?: ""
    private val selection: String get() = prefs.getString("schedule-selection", "default") ?: "default"
    internal val radiusSelection: String get() = selection
    internal val radiusSessionExpiresAt: String? get() = vault.session()?.expires
    val connected: Boolean get() = vault.session()?.valid() == true
    internal val configured: Boolean get() = vault.session() != null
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
        val existing = changeHistory()
        val byId = existing.associateBy { it.optString("id") }
        if (incoming.all { byId[it.optString("id")]?.toString() == it.toString() }) return@synchronized
        val merged=(incoming+existing).distinctBy {it.optString("id")}.sortedWith(compareByDescending<JSONObject>{it.optString("detected_at")}.thenByDescending{it.optString("id")})
        val target=historyFile(origin,token,group);val stream=target.startWrite()
        try{stream.write(JSONObject().put("changes",JSONArray(merged)).toString().toByteArray());target.finishWrite(stream)}catch(e: Exception){target.failWrite(stream);throw e}
    }
    internal fun save(path: String, data: JSONObject,origin: String=server,token: String=vault.get("session"),group: String=selection) = synchronized(cacheLock) {
        if(origin!=server||token!=vault.get("session")||group!=selection)return@synchronized
        val f = file(path,origin,token,group); val stream = f.startWrite()
        try { stream.write(data.toString().toByteArray()); f.finishWrite(stream) } catch (e: Exception) { f.failWrite(stream); throw e }
        if (path == "/v1/status" || path == "/v1/schedule") gridGeneration.incrementAndGet()
        cache.listFiles()?.sortedByDescending { it.lastModified() }?.drop(100)?.forEach { it.delete() }
    }
    internal fun gridVersion() = gridGeneration.get()

    internal fun <T> withSession(token: String, action: () -> T): T? = synchronized(sessionLock) {
        val current = vault.session()
        if (current?.token == token && current.valid()) action() else null
    }

    private fun reject(origin: String, token: String) = synchronized(sessionLock) {
        val current = vault.session() ?: return@synchronized
        if (!current.matches(origin, token) || current.revoked) return@synchronized
        vault.saveSession(ViewerSession(origin, token, current.expires, revoked = true))
        LocalReminders.clear(context)
        RadiusSync.reset(context)
    }

    suspend fun request(path: String, method: String = "GET", data: JSONObject? = null, origin: String = server, token: String = vault.get("session"), timeoutMillis: Int = 15000,
        cacheResponse: Boolean = true, checkSchedule: Boolean = false): JSONObject = withContext(Dispatchers.IO) {
        require(!checkSchedule || (path == "/v1/schedule" && method == "GET"))
        // Serialise competing reads of each mutable snapshot across foreground, alarms and workers.
        val mutex = orderedReads[path]
        if (mutex == null) exchange(path, method, data, origin, token, timeoutMillis, cacheResponse, checkSchedule)
        else mutex.withLock { exchange(path, method, data, origin, token, timeoutMillis, cacheResponse, checkSchedule) }
    }
    private fun exchange(path: String, method: String, data: JSONObject?, origin: String, token: String,
        timeoutMillis: Int, cacheResponse: Boolean, checkSchedule: Boolean): JSONObject {
        val pairing = path == "/v1/viewer/pair" && method == "POST" && token.isEmpty()
        fun allowed() = pairing || vault.session()?.let { it.matches(origin, token) && it.valid() } == true
        if (!allowed()) throw ApiException(401)
        check(validServer(origin)) { "Потрібна HTTPS адреса сервера" }
        val requestSelection=selection
        val c = URL(origin.trimEnd('/') + path).openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false
            if (!cacheResponse || checkSchedule) c.useCaches = false
            if (checkSchedule) c.setRequestProperty("X-Power-Watch-Refresh", "manual")
            c.connectTimeout = minOf(12000,timeoutMillis); c.readTimeout = timeoutMillis; c.requestMethod = method
            c.setRequestProperty("Accept", "application/json")
            if(token.isNotBlank()) c.setRequestProperty("Authorization", "Bearer $token")
            if(data != null) { c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(data.toString().toByteArray()) } }
            val status = c.responseCode
            if (status !in 200..299) {
                // A denied optional Studio grant does not revoke the general Viewer session.
                if (!pairing && (status == 401 || (status == 403 && path in orderedReads))) reject(origin, token)
                throw ApiException(status)
            }
            val result = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            if (!allowed() || (!pairing && selection != requestSelection)) throw ApiException(401)
            if (method == "GET" && cacheResponse) {
                // The action receipt belongs to this tap only. Background readers share the plan.
                val snapshot = if (checkSchedule && result.has("refresh"))
                    JSONObject(result, result.keys().asSequence().filterNot { it == "refresh" }.toList().toTypedArray())
                else result
                save(path, snapshot, origin, token, requestSelection)
                // Grouped details have a different baseline from the revision feed.
                if (path.startsWith("/v1/changes") && !path.startsWith("/v1/changes/grouped-"))
                    rememberChanges(result, origin, token, requestSelection)
            }
            return result
        } finally { c.disconnect() }
    }
    /** GET schedule can refresh the provider itself. Recheck once, never retry in a loop. */
    internal suspend fun reconcileStatus(status: JSONObject, plan: JSONObject, timeoutMillis: Int = 15000): JSONObject {
        if (!scheduleAdvanced(plan, status)) return status
        return try {
            request("/v1/status", timeoutMillis = timeoutMillis)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException || (e is ApiException && e.status in listOf(401, 403))) throw e
            status
        }
    }

    suspend fun pair(origin: String, code: String) {
        val result = request("/v1/viewer/pair", "POST", JSONObject().put("code", code.trim()).put("installation_id", installId), origin, "")
        val session = ViewerSession(origin.trimEnd('/'), result.getString("token"), result.getString("expires_at"))
        require(session.token.matches(Regex("[a-fA-F0-9]{64}")) && session.valid())
        withContext(Dispatchers.IO) { replaceSession(session) }
    }

    private fun replaceSession(next: ViewerSession?) = synchronized(sessionLock) {
        RadiusSync.reset(context)
        LocalReminders.clear(context)
        synchronized(cacheLock) {
            // Remove the old binding before changing legacy preferences. An interruption
            // can require pairing again, but can never route the new token to the old host.
            vault.remove("session")
            vault.remove("location")
            vault.remove("push-registration")
            vault.remove("push")
            cache.listFiles()?.forEach { it.delete() }
            historyDir.listFiles()?.forEach { it.delete() }
            check(prefs.edit().remove("server").remove("expires").remove("synced").remove("schedule-selection").commit())
            if (next != null) vault.saveSession(next)
        }
    }

    suspend fun disconnect() {
        val current = vault.session()
        if (current?.valid() == true) {
            try { request("/v1/viewer/session", "DELETE", origin = current.origin, token = current.token) }
            catch (e: ApiException) { if (e.status != 401 && e.status != 403) throw e }
        }
        withContext(Dispatchers.IO) {
            synchronized(sessionLock) {
                if (current?.token == vault.session()?.token) replaceSession(null)
            }
        }
    }
    fun syncTime(): String? = prefs.getString("synced", null)
    fun markSync(iso: String) { prefs.edit().putString("synced", iso).apply() }
    fun selectGroup(group: String) {
        LocalReminders.clear(context)
        synchronized(cacheLock) {
        if (group != selection) RadiusSync.reset(context)
        check(prefs.edit().putString("schedule-selection",group).remove("synced").commit())
        cache.listFiles()?.forEach { it.delete() }
        }
    }
    fun diagnostic(): String = "Power Watch Viewer ${BuildConfig.VERSION_NAME}\nAPI v1\nLast sync: ${syncTime() ?: "none"}\nSession configured: $connected\nFirebase: ${PushSupport.available(context)}\nNo addresses, credentials, push tokens or event history included."
}
