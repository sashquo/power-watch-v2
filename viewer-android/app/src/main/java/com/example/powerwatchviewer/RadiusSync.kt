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

internal object RadiusSync {
    private const val JOB = "radius-plan"
    internal const val GENERATION = "generation"
    internal const val MANUAL = "manual"
    internal val gate = Any()

    fun prefs(context: Context) = context.getSharedPreferences(JOB, Context.MODE_PRIVATE)

    fun reset(context: Context) = synchronized(gate) {
        val prefs = prefs(context)
        val next = prefs.getLong(GENERATION, 0) + 1
        prefs.edit().clear().putLong(GENERATION, next).apply()
        WorkManager.getInstance(context).cancelUniqueWork(JOB)
        Unit
    }

    fun enqueue(context: Context, manual: Boolean = false) = synchronized(gate) {
        val prefs = prefs(context)
        if (!prefs.getBoolean("enabled", false)) return@synchronized
        if (manual) prefs.edit().putString("status", "Оновлюю графік…").remove("watch_app_version").apply()
        val request = OneTimeWorkRequestBuilder<RadiusWorker>()
            .setInputData(workDataOf(GENERATION to prefs.getLong(GENERATION, 0), MANUAL to manual))
            .build()
        val policy = if (manual) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
        WorkManager.getInstance(context).enqueueUniqueWork(JOB, policy, request)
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

        fun isAllowed() = !isStopped && prefs.getBoolean("enabled", false) &&
            prefs.getLong(RadiusSync.GENERATION, 0) == generation && scope.matches(repo, Instant.now())

        fun report(status: String) = synchronized(RadiusSync.gate) {
            if (isAllowed()) prefs.edit().putString("status", status).apply()
        }

        if (!isAllowed()) return Result.success()
        try {
            val snapshot = if (manual) refresh(repo, scope) else cached(repo)
            if (!isAllowed()) return Result.success()
            val now = Instant.now()
            val plan = snapshot?.let { (schedule, status) ->
                runCatching { RadiusPlan.encode(schedule, status, scope.selection, now) }.getOrNull()
            }
            if (plan == null) {
                report("Немає свіжого графіка для черги сенсора")
                return Result.success()
            }
            val sent = shouldSendRadiusPlan(
                plan,
                prefs.getString("sent_revision", null),
                prefs.getString("sent_fetched_at", null)?.let(Instant::parse),
                prefs.getString("sent_at", null)?.let(Instant::parse),
                now,
                manual
            )
            if (!sent) return Result.success()

            val link = sendRadiusPlan(applicationContext, plan) { version, send ->
                synchronized(RadiusSync.gate) {
                    if (!isAllowed() || !plan.isCurrent(Instant.now())) return@synchronized false
                    if (version != null) prefs.edit().putInt("watch_app_version", version).apply()
                    send()
                    true
                }
            }
            if (link.accepted) {
                synchronized(RadiusSync.gate) {
                    if (isAllowed()) {
                        val acceptedAt = Instant.now().toString()
                        prefs.edit().putString("sent_revision", plan.revision)
                            .putString("sent_fetched_at", plan.fetchedAt.toString())
                            .putString("sent_at", acceptedAt)
                            .putString("status", "Garmin Connect прийняв графік о " + localTime(acceptedAt))
                            .apply()
                    }
                }
            } else {
                report(link.status)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (e.status == 401 || e.status == 403) report("Потрібно повторно під’єднати Viewer")
            else report("Не вдалося оновити графік")
        } catch (_: Exception) {
            report("Перевір зв’язок із Viewer і Garmin Connect")
        }
        return Result.success()
    }

    private suspend fun refresh(repo: Repository, scope: RadiusScope): Pair<JSONObject, JSONObject>? {
        var status: JSONObject? = null
        return try {
            status = repo.request(STATUS_PATH, origin = scope.origin, token = scope.session, timeoutMillis = 7_000)
            if (!scope.matches(repo, Instant.now())) return null
            val schedule = repo.request(SCHEDULE_PATH, origin = scope.origin, token = scope.session, timeoutMillis = 7_000)
            schedule to status
        } catch (_: IOException) {
            cached(repo, status)
        } catch (e: ApiException) {
            if (e.status == 408 || e.status == 429 || e.status in 500..599) cached(repo, status) else throw e
        }
    }

    private fun cached(repo: Repository, currentStatus: JSONObject? = null): Pair<JSONObject, JSONObject>? {
        val status = currentStatus ?: repo.cached(STATUS_PATH) ?: return null
        val schedule = repo.cached(SCHEDULE_PATH) ?: return null
        return schedule to status
    }
}

private class RadiusScope(val origin: String, val session: String, val selection: String) {
    fun matches(repo: Repository, now: Instant): Boolean {
        if (origin.isBlank() || session.isBlank() || origin != repo.server ||
            selection != repo.radiusSelection || session != repo.vault.get("session")
        ) return false
        val expiry = repo.radiusSessionExpiresAt ?: return true
        return runCatching { Instant.parse(expiry) > now }.getOrDefault(false)
    }
}
