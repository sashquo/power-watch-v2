package com.example.powerwatchviewer

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.net.URLEncoder

internal fun ViewerState.withGridStatus(next: JSONObject): ViewerState {
    val selected = if (!next.isNull("primary_device_id")) {
        primaryGridDevice(next)?.optString("device_id").orEmpty()
    } else {
        val ids = next.optJSONArray("devices")?.objects().orEmpty().mapNotNull { it.opt("device_id") as? String }
        deviceId.takeIf { it in ids } ?: ids.firstOrNull().orEmpty()
    }
    // Device-specific caches are keyed by ID. Preserve the full event log across source changes.
    return if (selected == deviceId) copy(status = next) else copy(status = next, deviceId = selected,
        timeline = null, overnightGrid = null, analytics = null, previousAnalytics = null, stability = null, stabilityError = null)
}

// On a cold start a notification may load its details before the cache finishes.
// Preserve that navigation while rejecting restores from a different grid scope.
internal fun ViewerState.acceptsRestore(start: ViewerState): Boolean =
    connected == start.connected && server == start.server && deviceId == start.deviceId &&
        group == start.group && selectedDate == start.selectedDate && status === start.status

class ViewerModel(app: Application) : AndroidViewModel(app) {
    val repository = Repository(app)
    val locationStore = LocationStore(app)
    private val settings = app.getSharedPreferences("screen", 0)
    private val mutable = MutableStateFlow(ViewerState(connected = repository.configured, server = repository.server, deviceId = settings.getString("device", "") ?: "",location=locationStore.label(),group=locationStore.value().optString("group",BuildConfig.DEFAULT_GROUP)))
    val state = mutable.asStateFlow()
    private val lock = Mutex()
    private var refreshJob: Job?=null
    private var changesJob: Job?=null
    private var changeDetailJob: Job? = null
    private var rollingChangePeriod = true
    private var comparisonJob: Job?=null
    private var comparisonScope=""
    private var comparisonFetchedAt=0L
    private var energyJob: Job?=null
    private fun changesPath(s: ViewerState)="/v1/changes?from=${s.changesFrom}&to=${s.changesTo}&limit=20"
    private fun stabilityPath(s: ViewerState)="/v1/schedule/stability?from=${LocalDate.parse(today()).minusDays(6)}&to=${today()}&device_id=${s.deviceId}"
    private fun timelinePath(s: ViewerState) = "/v1/timeline?date=${s.selectedDate}&device_id=${s.deviceId}"
    // Read sealed days from the same account/group cache, never a partial
    // snapshot saved before midnight. Bound cold multi-day lookups per sync.
    private suspend fun gridStart(s: ViewerState, frame: JSONObject?, online: Boolean): GridStart? {
        if (s.deviceId != "ecoflow-usb" || s.status?.optString("primary_device_id") != s.deviceId ||
            s.selectedDate != today()) return null
        val date = LocalDate.parse(s.selectedDate)
        var budget = if (online) 2 else 0
        return try {
            withContext(Dispatchers.IO) {
                overnightGridStart(date, frame) { day ->
                    val path = timelinePath(s.copy(selectedDate = day.toString()))
                    repository.cached(path)?.takeIf { it.completedGridDay(day) }
                        ?: if (budget-- > 0) repository.request(path, timeoutMillis = 4000) else null
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException || (e is ApiException && e.status in listOf(401, 403))) throw e
            // An optional history request must not take the live dashboard offline.
            s.overnightGrid?.takeIf { it.date == date }
        }
    }
    private fun analyticsPath(s: ViewerState): String {
        val from = LocalDate.parse(today()).minusDays(s.days.toLong()-1)
        return "/v1/analytics?from=$from&to=${today()}&device_id=${s.deviceId}"
    }
    init { viewModelScope.launch { lock.withLock { restore() }; refresh() }; BackgroundSync.schedule(app) }
    private suspend fun restore() = withContext(Dispatchers.IO) {
        val s = mutable.value
        val status = repository.cached("/v1/status")
        val selected = status?.let { s.withGridStatus(it) } ?: s
        val device = selected.deviceId
        val prefs = repository.cached("/v1/viewer/preferences")
        val revisions=repository.cached("/v1/schedule/revisions?limit=20")
        val schedule=repository.cached("/v1/schedule")
        val group = (schedule?.opt("group") as? String)?.takeIf { it.isNotBlank() }
            ?: (repository.cached("/v1/viewer/location")?.opt("group") as? String)?.takeIf { it.isNotBlank() }
            ?: s.group
        val frame = if (device.isBlank()) null else repository.cached(timelinePath(selected))
        val overnight = gridStart(selected, frame, online = false)
        mutable.update { if (!it.acceptsRestore(s)) it else it.copy(status = status, deviceId = device, schedule = suppressConflictingPlan(schedule, status), group = group,
            timeline = frame, overnightGrid = overnight,
            analytics = if (device.isBlank()) null else repository.cached(analyticsPath(selected)),
            events = repository.cached("/v1/events?limit=50")?.optJSONArray("events")?.objects() ?: emptyList(),
            revisions=revisions?.optJSONArray("revisions")?.objects()?:emptyList(),revisionCursor=revisions?.optString("next_cursor")?.takeIf { it!="null"&&it.isNotBlank() },
            preferences = preferenceMap(prefs),scheduleThreshold=prefs?.optJSONObject("preferences")?.optInt("schedule_threshold_minutes",10)?:10,
            changes=repository.changeHistory(),energy=repository.cached("/v1/energy"),
            stability=if (device.isBlank()) null else repository.cached(stabilityPath(selected)),
            syncedAt = repository.syncTime()) }
    }
    private fun preferenceMap(json: JSONObject?): Map<String, Boolean> {
        val p = json?.optJSONObject("preferences") ?: return emptyMap()
        return p.keys().asSequence().filter {!it.startsWith("_")&&p.opt(it) is Boolean}.associateWith { p.optBoolean(it, true) }
    }
    fun refresh() { if(refreshJob?.isActive==true)return;refreshJob=viewModelScope.launch { sync() } }
    private var feedbackJob: Job? = null

    fun checkSchedule() {
        if (mutable.value.scheduleChecking) return
        feedbackJob?.cancel()
        mutable.update { it.copy(scheduleChecking = true, scheduleFeedback = null) }
        // Queue behind an automatic read instead of losing the user's tap.
        viewModelScope.launch {
            sync(manual = true)
        }
    }

    private fun finishCheck(plan: JSONObject?) {
        val message = scheduleCheckFeedback(plan)
        mutable.update { it.copy(scheduleChecking = false, scheduleFeedback = message) }
        feedbackJob = viewModelScope.launch {
            kotlinx.coroutines.delay(6000)
            mutable.update { it.copy(scheduleFeedback = null) }
        }
    }

    private suspend fun sync(manual: Boolean = false) = lock.withLock {
        if (!repository.connected) {
            if (manual) finishCheck(null)
            if (repository.configured) {
                mutable.update { it.copy(loading = false, offline = true, error = errorLabel(ApiException(401))) }
                LocalReminders.rebuildAsync(getApplication())
            }
            return@withLock
        }
        var awaitingPlan = manual
        mutable.update { it.copy(loading = true, connected = true) }
        try {
            val status = repository.request("/v1/status")
            // A newer /status can invalidate the displayed plan while its replacement
            // is still in flight. Commit the matched pair together, including the group.
            if (mutable.value.schedule == null) mutable.update { it.withGridStatus(status) }
            val schedule: JSONObject
            val latest: JSONObject
            val group: String
            try {
                schedule = RadiusSync.fetchScheduleAfterStatus(getApplication(), repository, manual)
                latest = repository.reconcileStatus(status, schedule)
                group = (schedule.opt("group") as? String)?.takeIf { it.isNotBlank() }
                    ?: (repository.request("/v1/viewer/location").opt("group") as? String).orEmpty()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // Retain the valid grid response and suppress a superseded plan on failure.
                mutable.update { it.withGridStatus(status).copy(schedule = suppressConflictingPlan(it.schedule, status)) }
                throw e
            }
            if (mutable.value.group != group) {
                closeChange()
                RadiusSync.reset(getApplication())
            }
            mutable.update { current ->
                val scoped = current.withGridStatus(latest)
                scoped.copy(group = group, schedule = suppressConflictingPlan(schedule, latest),
                    timeline = scoped.timeline.takeIf { current.group == group },
                    overnightGrid = scoped.overnightGrid.takeIf { current.group == group })
            }
            if (manual) {
                awaitingPlan = false
                finishCheck(mutable.value.schedule)
            }
            RadiusSync.enqueue(getApplication())
            refreshChanges()
            val snapshot = mutable.value
            val timeline = if (snapshot.deviceId.isBlank()) null else repository.request(timelinePath(snapshot))
            val overnight = gridStart(snapshot, timeline, online = true)
            mutable.update {
                if(it.selectedDate==snapshot.selectedDate&&it.deviceId==snapshot.deviceId&&it.group==snapshot.group)
                    it.copy(timeline=timeline, overnightGrid=overnight)
                else it
            }
            val prefs = repository.request("/v1/viewer/preferences")
            val at = Instant.now().toString(); repository.markSync(at)
            mutable.update { current -> current.copy(preferences = preferenceMap(prefs),scheduleThreshold=prefs.optJSONObject("preferences")?.optInt("schedule_threshold_minutes",10)?:10,
                syncedAt = at, offline = false, loading = false, error = null, sessionExpires = prefs.optString("expires_at"),
                pushStatus = when { !PushSupport.available(getApplication()) -> "Push ще не під’єднані"; !prefs.optBoolean("fcm_configured") -> "Сервер push ще не готовий"; prefs.optBoolean("push_registered") -> "Push під’єднані"; else -> "Під’єдную push…" }) }
            if (!prefs.optBoolean("push_registered") && prefs.optBoolean("fcm_configured")) PushSupport.register(getApplication())
        } catch (e: CancellationException) { throw e } catch(e: Exception) {
            mutable.update { it.copy(loading = false, offline = true, error = errorLabel(e)) }
        } finally {
            if (awaitingPlan) finishCheck(null)
            withContext(Dispatchers.IO) { LocalReminders.rebuild(getApplication()) }
        }
    }
    fun pair(server: String, code: String) { viewModelScope.launch {
        if(!validServer(server) || !code.trim().matches(Regex("[a-fA-F0-9]{64}"))) {
            mutable.update { it.copy(error = "Введи адресу сервера й повний код") }; return@launch
        }
        lock.withLock {
            mutable.update { it.copy(loading = true, error = null) }
            try { repository.pair(server, code); mutable.value = ViewerState(connected = true, server = repository.server, loading = false,location=locationStore.label(),group=locationStore.value().optString("group",BuildConfig.DEFAULT_GROUP)); PushSupport.register(getApplication()) }
            catch(e: Exception) { mutable.update { it.copy(loading = false, error = errorLabel(e)) } }
        }
        sync()
    } }
    fun selectDate(date: String) { if(date==mutable.value.selectedDate)return;mutable.update { it.copy(selectedDate = date, timeline = null, overnightGrid = null) }; viewModelScope.launch { restoreTimeline(); sync() } }
    private suspend fun restoreTimeline() = withContext(Dispatchers.IO) {
        val s=mutable.value
        if (s.deviceId.isBlank()) return@withContext
        val cached=repository.cached(timelinePath(s))
        mutable.update {
            if (it.timeline === s.timeline && it.selectedDate == s.selectedDate &&
                it.deviceId == s.deviceId && it.group == s.group)
                it.copy(timeline = cached)
            else it
        }
    }
    fun selectDevice(id: String) {
        if (mutable.value.status?.isNull("primary_device_id") == false) return
        settings.edit().putString("device", id).apply()
        mutable.update { it.copy(deviceId=id,overnightGrid=null,timeline=null,analytics=null,previousAnalytics=null,stability=null,stabilityError=null) }; viewModelScope.launch { restoreTimeline(); sync() }
    }
    fun refreshComparison() {
        val snapshot=mutable.value
        if(snapshot.deviceId.isBlank())return
        val end=LocalDate.parse(today()).minusDays(snapshot.days.toLong())
        val start=end.minusDays(snapshot.days.toLong()-1)
        val route="/v1/analytics?from=$start&to=$end&device_id="+snapshot.deviceId
        val origin=repository.server;val credential=repository.vault.get("session")
        val scope=route+"|"+snapshot.group+"|"+origin+"|"+credential
        if(scope==comparisonScope&&snapshot.previousAnalytics!=null&&System.currentTimeMillis()-comparisonFetchedAt in 0..300000)return
        comparisonJob?.cancel()
        fun matches(current: ViewerState)=current.connected&&current.days==snapshot.days&&current.deviceId==snapshot.deviceId&&current.group==snapshot.group&&repository.server==origin&&repository.vault.get("session")==credential
        comparisonJob=viewModelScope.launch {
            val cached=withContext(Dispatchers.IO){repository.cached(route)}
            mutable.update {if(matches(it))it.copy(previousAnalytics=cached) else it}
            try {
                if(!repository.connected)return@launch
                val result=repository.request(route,origin=origin,token=credential)
                if(matches(mutable.value)){comparisonScope=scope;comparisonFetchedAt=System.currentTimeMillis()}
                mutable.update {if(matches(it))it.copy(previousAnalytics=result) else it}
            } catch(e: kotlinx.coroutines.CancellationException){throw e} catch(_: Exception) { /* Keep an honest cached comparison or no trend. */ }
        }
    }
    fun selectDays(days: Int) { mutable.update { it.copy(days=days, analytics=null,previousAnalytics=null) }; viewModelScope.launch { sync() } }
    fun preference(key: String, value: Boolean) { viewModelScope.launch { lock.withLock {
        try { val response=repository.request("/v1/viewer/preferences","PATCH",JSONObject().put(key,value));mutable.update { it.copy(preferences=preferenceMap(response),error=null) };withContext(Dispatchers.IO){repository.save("/v1/viewer/preferences",response);LocalReminders.rebuild(getApplication())} }
        catch(e: Exception) { mutable.update { it.copy(error=errorLabel(e)) } }
    } } }
    fun lookupAddress(kind: String,query: String="",streetId: Int?=null,houseId: Int?=null,street: String="",house: String="") {
        viewModelScope.launch { lock.withLock {
            mutable.update { it.copy(locationBusy=true,locationMessage=null,addressItems=emptyList(),addressKind=kind) }
            try {
                val data=JSONObject().put("kind",kind).put("query",query)
                streetId?.let { data.put("street_id",it) };houseId?.let { data.put("house_id",it) }
                val response=repository.request("/v1/viewer/address-lookup","POST",data)
                if(kind=="resolve") saveLocation(response.getString("group"),street,house)
                else mutable.update { it.copy(addressItems=response.optJSONArray("items")?.objects()?:emptyList(),locationMessage=if(response.optJSONArray("items")?.length()==0)"Цю адресу не знайшов" else null) }
            } catch(e: Exception) { mutable.update { it.copy(locationMessage=if(e is ApiException&&e.status==503)"Пошук адреси зараз не працює" else errorLabel(e)) } }
            mutable.update { it.copy(locationBusy=false) }
        };if(kind=="resolve")sync() }
    }
    fun changeGroup(group: String) { viewModelScope.launch { lock.withLock {
        mutable.update { it.copy(locationBusy=true,locationMessage=null) }
        try { saveLocation(group.trim(),"","") }
        catch(e: Exception) { mutable.update { it.copy(locationMessage=if(e is ApiException&&e.status==422)"Такої черги не знайшов" else errorLabel(e)) } }
        mutable.update { it.copy(locationBusy=false) }
    };sync() } }
    private suspend fun saveLocation(group: String,street: String,house: String) {
        repository.request("/v1/viewer/location","PATCH",JSONObject().put("group",group))
        closeChange()
        changesJob?.cancel()
        withContext(Dispatchers.IO) { locationStore.save(group,street,house);repository.selectGroup(group) }
        val history=withContext(Dispatchers.IO){repository.changeHistory()}
        mutable.update { it.copy(group=group,location=locationStore.label(),overnightGrid=null,timeline=null,analytics=null,previousAnalytics=null,schedule=null,revisions=emptyList(),revisionCursor=null,revisionsPaged=false,addressItems=emptyList(),locationMessage="Збережено",syncedAt=null,changes=history,changeDetail=null,changesCursor=null,changesLoading=false,stability=null) }
    }
    fun moreEvents() { viewModelScope.launch { lock.withLock {
        val cursor=mutable.value.cursor ?: return@withLock
        try { val response=repository.request("/v1/events?limit=50&cursor="+URLEncoder.encode(cursor,"UTF-8"));mutable.update { it.copy(events=(it.events+response.getJSONArray("events").objects()).distinctBy { e->e.getString("event_id") },eventsPaged=true,cursor=response.optString("next_cursor").takeIf { v->v!="null"&&v.isNotBlank() }) } }
        catch(e: Exception) { mutable.update { it.copy(error=errorLabel(e)) } }
    } } }
    fun changePeriod(from: String,to: String) {
        if(!validChangePeriod(from,to)){mutable.update{it.copy(changesError="Обери період до 366 днів")};return}
        val date = LocalDate.now(Kyiv)
        rollingChangePeriod = to == date.toString() && from == date.minusDays(6).toString()
        mutable.update{it.copy(changesFrom=from,changesTo=to,changesCursor=null)};refreshChanges()
    }
    fun refreshChanges(more: Boolean=false) {
        if(!repository.connected)return
        if(more&&mutable.value.changesLoading)return
        if (!more && rollingChangePeriod) {
            val date = LocalDate.now(Kyiv)
            val from = date.minusDays(6).toString()
            val to = date.toString()
            mutable.update {
                if (it.changesFrom == from && it.changesTo == to) it
                else it.copy(changesFrom = from, changesTo = to, changesCursor = null)
            }
        }
        changesJob?.cancel();changesJob=viewModelScope.launch {
            val snapshot=mutable.value;val cursor=if(more)snapshot.changesCursor?:return@launch else null
            val origin = repository.server
            val session = repository.vault.get("session")
            fun matches(current: ViewerState) = current.group == snapshot.group &&
                current.changesFrom == snapshot.changesFrom && current.changesTo == snapshot.changesTo &&
                repository.server == origin && repository.vault.get("session") == session
            mutable.update { it.copy(changesLoading = true, changesError = null) }
            try {
                val suffix = cursor?.let { "&cursor=" + URLEncoder.encode(it, "UTF-8") }.orEmpty()
                val page = repository.request(changesPath(snapshot) + suffix, origin = origin, token = session)
                val history = withContext(Dispatchers.IO) { repository.changeHistory() }
                mutable.update {
                    if (matches(it)) it.copy(changes = history,
                        changesCursor = page.optString("next_cursor").takeIf { value -> value.isNotBlank() && value != "null" },
                        historyIndexPending = page.optBoolean("history_index_pending"), changesLoading = false)
                    else it
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutable.update {
                    if (matches(it)) it.copy(changesLoading = false, changesError = "Не оновилось · показую збережені зміни")
                    else it
                }
            }
        }
    }
    fun loadChange(id: String) {
        if (!id.matches(Regex("[a-zA-Z0-9-]{1,80}"))) return
        closeChange()
        val group = mutable.value.group
        val origin = repository.server
        val session = repository.vault.get("session")
        fun matches(current: ViewerState) = current.connected && current.group == group &&
            repository.server == origin && repository.vault.get("session") == session
        changeDetailJob = viewModelScope.launch {
            val cached = withContext(Dispatchers.IO) {
                if (id.startsWith("grouped-")) repository.cached("/v1/changes/$id")?.optJSONObject("change")
                    ?.takeIf { it.optString("id") == id && matchesViewerGroup(it, group) }
                else repository.changeHistory().find { it.optString("id") == id && matchesViewerGroup(it, group) }
            }
            if (!matches(mutable.value)) return@launch
            if (cached != null) {
                mutable.update { it.copy(changeDetail = cached, changesError = null) }
                return@launch
            }
            try {
                val detail = repository.request("/v1/changes/$id", origin = origin, token = session)
                    .getJSONObject("change")
                val history = withContext(Dispatchers.IO) { repository.changeHistory() }
                mutable.update {
                    if (matches(it) && detail.optString("id") == id && matchesViewerGroup(detail, group))
                        it.copy(changeDetail = detail, changes = history, changesError = null)
                    else it
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutable.update {
                    if (matches(it)) it.copy(missingChangeId = id, changesError = "Цю зміну ще не збережено. Потрібен інтернет")
                    else it
                }
            }
        }
    }
    fun closeChange() {
        changeDetailJob?.cancel()
        changeDetailJob = null
        mutable.update { it.copy(changeDetail = null, missingChangeId = null) }
    }
    fun refreshStability(){if(!repository.connected)return;viewModelScope.launch {val snapshot=mutable.value;try{val result=repository.request(stabilityPath(snapshot));val history=withContext(Dispatchers.IO){result.optJSONObject("latest_change")?.let {repository.rememberChanges(JSONObject().put("change",it))};repository.changeHistory()};mutable.update{if(it.group==snapshot.group&&it.deviceId==snapshot.deviceId)it.copy(stability=result,stabilityError=null,changes=history) else it}}catch(_: Exception){mutable.update{it.copy(stabilityError="Аналітика поки зі збережених даних")}}}}
    fun threshold(value: Int){viewModelScope.launch {lock.withLock {try{val result=repository.request("/v1/viewer/preferences","PATCH",JSONObject().put("schedule_threshold_minutes",value));withContext(Dispatchers.IO){repository.save("/v1/viewer/preferences",result)};mutable.update{it.copy(scheduleThreshold=value,preferences=preferenceMap(result))};refreshStability()}catch(_: Exception){mutable.update{it.copy(changesError="Поріг не зберігся. Перевір інтернет")}}}}}
    fun loadEnergy(){if(energyJob?.isActive==true||!repository.connected)return;energyJob=viewModelScope.launch {mutable.update{it.copy(energyLoading=true,energyError=null)};try{val result=repository.request("/v1/energy");mutable.update{it.copy(energy=result,energyLoading=false)}}catch(_: Exception){mutable.update{it.copy(energyLoading=false,energyError="Не оновилось · показую збережені публікації")}}}}
    fun moreRevisions() { viewModelScope.launch { lock.withLock {
        val cursor=mutable.value.revisionCursor?:return@withLock
        try {
            val response=repository.request("/v1/schedule/revisions?limit=20&cursor="+URLEncoder.encode(cursor,"UTF-8"))
            mutable.update { it.copy(revisions=(it.revisions+(response.optJSONArray("revisions")?.objects()?:emptyList())).distinctBy { r->r.optString("id") },revisionsPaged=true,revisionCursor=response.optString("next_cursor").takeIf { r->r!="null"&&r.isNotBlank() }) }
        } catch(e: Exception) {mutable.update { it.copy(error=errorLabel(e)) }}
    } } }
    fun testPush() { viewModelScope.launch { lock.withLock {
        mutable.update { it.copy(pushTestStatus="Відправляю…",pushBusy=true) }
        try {
            val token=PushSupport.acquire(getApplication())
            repository.request("/v1/viewer/push-token","POST",JSONObject().put("token",token).put("local_reminders",LocalReminders.enabled(getApplication())))
            val response=repository.request("/v1/viewer/test-push","POST",JSONObject())
            mutable.update { it.copy(pushTestStatus=if(response.optBoolean("accepted_by_fcm"))"Відправив. Глянь сповіщення." else "У черзі. Спробую доставити ще.") }
        } catch(e: Exception) { mutable.update { it.copy(pushTestStatus=when {e is ApiException&&e.status==409->"Push ще під’єднуються";e is ApiException&&e.status==503->"Сервер push ще не готовий";else->"Не вийшло. Перевір інтернет і Google Play."}) } }
        finally {mutable.update { it.copy(pushBusy=false) }}
    } } }
    fun disconnect() { viewModelScope.launch { lock.withLock {
        closeChange()
        changesJob?.cancel(); comparisonJob?.cancel(); energyJob?.cancel()
        try { repository.disconnect(); mutable.value=ViewerState(server = repository.server) }
        catch(e: ApiException) { mutable.update { it.copy(error=errorLabel(e)) } }
        catch(e: Exception) { mutable.update { it.copy(error="Щоб вийти, під’єднайся до інтернету") } }
    } } }
    private fun errorLabel(e: Exception): String = when {
        e is ApiException && e.status in listOf(401, 403) -> "Код або підключення вже не діють. Під’єднайся знову."
        e is ApiException && e.status==429 -> "Зачекай хвилину й спробуй ще"
        e is ApiException -> "Сервер відповів HTTP ${e.status}. Поки показую кеш."
        else -> "Не оновилось. Перевір інтернет."
    }
}
