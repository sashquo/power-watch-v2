package com.example.powerwatchviewer

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.util.UUID

internal object RadiusSync {
    private const val JOB = "radius-plan"
    internal const val GENERATION = "generation"
    internal const val MANUAL = "manual"
    internal val gate = Any()

    fun prefs(context: Context) = context.getSharedPreferences(JOB, Context.MODE_PRIVATE)

    // /v1/status has already been cached. Preserve the original request failure
    // for normal Viewer handling, while allowing a healthy sensor to reach Radius.
    suspend fun fetchScheduleAfterStatus(context: Context, repo: Repository, manual: Boolean = false): JSONObject = try {
        repo.request("/v1/schedule", checkSchedule = manual, timeoutMillis = if (manual) 30000 else 15000)
    } catch (e: Exception) {
        if (e is IOException || e is org.json.JSONException ||
            (e is ApiException && e.status != 401 && e.status != 403)) {
            enqueue(context)
        }
        throw e
    }

    fun reset(context: Context) = synchronized(gate) {
        val prefs = prefs(context)
        val next = prefs.getLong(GENERATION, 0) + 1
        prefs.edit().clear().putLong(GENERATION, next).apply()
        WorkManager.getInstance(context).cancelUniqueWork(JOB)
        Unit
    }

    fun enqueue(context: Context, manual: Boolean = false): UUID? = synchronized(gate) {
        val prefs = prefs(context)
        if (!prefs.getBoolean("enabled", false)) return@synchronized null
        if (manual) prefs.edit().putString("status", "Оновлюю стан світла й графік…").remove("watch_app_version").apply()
        val request = OneTimeWorkRequestBuilder<RadiusWorker>()
            .setInputData(workDataOf(GENERATION to prefs.getLong(GENERATION, 0), MANUAL to manual))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(JOB, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        request.id
    }
}

class RadiusWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private companion object {
        val transport = Mutex()
        const val STATUS_PATH = "/v1/status"
        const val SCHEDULE_PATH = "/v1/schedule"
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        transport.withLock { syncRadius() }
    }

    private suspend fun syncRadius(): Result {
        val prefs = RadiusSync.prefs(applicationContext)
        val generation = inputData.getLong(RadiusSync.GENERATION, -1)
        val manual = inputData.getBoolean(RadiusSync.MANUAL, false)
        val repo = Repository(applicationContext)
        val scope = RadiusScope(repo.server, repo.vault.get("session"), repo.radiusSelection)

        fun isAllowed(): Boolean {
            if (isStopped || !prefs.getBoolean("enabled", false) ||
                prefs.getLong(RadiusSync.GENERATION, 0) != generation) return false
            if (scope.matches(repo, Instant.now())) return true
            if (manual) synchronized(RadiusSync.gate) {
                if (prefs.getLong(RadiusSync.GENERATION, 0) == generation && !repo.connected)
                    prefs.edit().putString("status", "Під’єднай Viewer знову").apply()
            }
            return false
        }

        fun report(status: String) = synchronized(RadiusSync.gate) {
            if (isAllowed()) prefs.edit().putString("status", status).apply()
        }

        if (!isAllowed()) return Result.success()
        try {
            if (manual) refresh(repo, scope)
            val versionAtRead = repo.gridVersion()
            val snapshot = cached(repo)
            if (!isAllowed()) return Result.success()
            val now = Instant.now()
            fun previous(key: String) = prefs.getString(key, null)?.let(Instant::parse)
            val lastObserved = previous("sent_observed_at")
            val update = snapshot?.let { (schedule, status) ->
                RadiusUpdate.encode(schedule, status, scope.selection, now)
                    ?.ordered(lastObserved, previous("sent_fetched_at"), prefs.getString("sent_state", null))
            }
            if (update == null) {
                report("Немає свіжих даних для черги сенсора")
                return Result.success()
            }
            val sendReading = update.reading?.shouldSend(prefs.getString("sent_state", null),
                lastObserved, previous("sent_since")) == true
            val sendSchedule = update.schedule?.let {
                shouldSendRadiusPlan(it, prefs.getString("sent_revision", null),
                    previous("sent_fetched_at"), previous("sent_at"), now, manual)
            } == true
            if (!manual && !sendReading && !sendSchedule) return Result.success()

            val link = sendRadiusUpdate(applicationContext, update) { version, send ->
                synchronized(RadiusSync.gate) {
                    if (!isAllowed()) return@synchronized false
                    if (versionAtRead != repo.gridVersion()) {
                        // The SDK callback can arrive long after the initial selection.
                        RadiusSync.enqueue(applicationContext)
                        return@synchronized false
                    }
                    if (version != null) prefs.edit().putInt("watch_app_version", version).apply()
                    send()
                    true
                }
            }
            val sent = link.accepted
            if (sent != null) {
                synchronized(RadiusSync.gate) {
                    if (isAllowed()) {
                        val acceptedAt = Instant.now().toString()
                        val editor = prefs.edit()
                        sent.schedule?.let {
                            editor.putString("sent_revision", it.revision)
                                .putString("sent_fetched_at", it.fetchedAt.toString())
                                .putString("sent_at", acceptedAt)
                        }
                        sent.reading?.takeIf { lastObserved == null || it.observed >= lastObserved }?.let {
                            editor.putString("sent_state", it.state)
                                .putString("sent_observed_at", it.observed.toString())
                                .putString("sent_since", it.since?.toString())
                        }
                        editor.putString("status", "Garmin Connect прийняв ${sent.description} о " +
                            localTime(acceptedAt)).apply()
                    }
                }
            } else {
                report(link.status)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (e.status == 401 || e.status == 403) report("Потрібно повторно під’єднати Viewer")
            else report("Не вдалося оновити дані")
        } catch (_: Exception) {
            report("Перевір зв’язок із Viewer і Garmin Connect")
        }
        return Result.success()
    }

    private suspend fun refresh(repo: Repository, scope: RadiusScope) {
        try {
            val status = repo.request(STATUS_PATH, origin = scope.origin, token = scope.session, timeoutMillis = 7_000)
            if (!scope.matches(repo, Instant.now())) return
            val schedule = repo.request(SCHEDULE_PATH, origin = scope.origin, token = scope.session, timeoutMillis = 7_000)
            repo.reconcileStatus(status, schedule, 7000)
        } catch (_: IOException) {
            // Only current, correctly scoped cache entries may be used below.
        } catch (e: ApiException) {
            if (e.status !in listOf(408, 429) && e.status !in 500..599) throw e
        } finally {
            LocalReminders.rebuild(applicationContext)
        }
    }

    private fun cached(repo: Repository): Pair<JSONObject?, JSONObject>? {
        val status = repo.cached(STATUS_PATH) ?: return null
        val schedule = repo.cached(SCHEDULE_PATH)
        return schedule to status
    }
}

private class RadiusScope(val origin: String, val session: String, val selection: String) {
    fun matches(repo: Repository, now: Instant): Boolean {
        if (!repo.connected || origin.isBlank() || session.isBlank() || origin != repo.server ||
            selection != repo.radiusSelection || session != repo.vault.get("session")
        ) return false
        val expiry = repo.radiusSessionExpiresAt ?: return true
        return runCatching { Instant.parse(expiry) > now }.getOrDefault(false)
    }
}
