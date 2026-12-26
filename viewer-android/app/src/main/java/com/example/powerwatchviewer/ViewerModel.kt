package com.example.powerwatchviewer

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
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

class ViewerModel(app: Application) : AndroidViewModel(app) {
    val repository = Repository(app)
    val locationStore = LocationStore(app)
    private val settings = app.getSharedPreferences("screen", 0)
    private val mutable = MutableStateFlow(ViewerState(connected = repository.connected, server = repository.server, deviceId = settings.getString("device", "") ?: "",location=locationStore.label(),group=locationStore.value().optString("group",BuildConfig.DEFAULT_GROUP)))
    val state = mutable.asStateFlow()
    private val lock = Mutex()
    private var refreshJob: Job?=null
    private var changesJob: Job?=null
    private var comparisonJob: Job?=null
    private var comparisonScope=""
    private var comparisonFetchedAt=0L
    private var energyJob: Job?=null
    private fun changesPath(s: ViewerState)="/v1/changes?from=${s.changesFrom}&to=${s.changesTo}&limit=20"
    private fun stabilityPath(s: ViewerState)="/v1/schedule/stability?from=${LocalDate.parse(today()).minusDays(6)}&to=${today()}&device_id=${s.deviceId}"
    private fun timelinePath(s: ViewerState) = "/v1/timeline?date=${s.selectedDate}&device_id=${s.deviceId}"
    private fun homeHistoryPath(s: ViewerState) = timelinePath(s) + "&include=home_schedule"
    private fun analyticsPath(s: ViewerState): String {
        val from = LocalDate.parse(today()).minusDays(s.days.toLong()-1)
        return "/v1/analytics?from=$from&to=${today()}&device_id=${s.deviceId}"
    }
    init { viewModelScope.launch { restore(); refresh() }; BackgroundSync.schedule(app) }
    private suspend fun restore() = withContext(Dispatchers.IO) {
        val s = mutable.value
        val status = repository.cached("/v1/status")
        val device = s.deviceId.ifEmpty { status?.optJSONArray("devices")?.objects()?.firstOrNull()?.optString("device_id") ?: "" }
        val selected = s.copy(deviceId = device)
        val prefs = repository.cached("/v1/viewer/preferences")
        val revisions=repository.cached("/v1/schedule/revisions?limit=20")
        val schedule=repository.cached("/v1/schedule")
        val cachedLocationGroup = repository.cached("/v1/viewer/location")?.opt("group")
        val group = if (cachedLocationGroup === JSONObject.NULL) "" else
            (cachedLocationGroup as? String)?.takeIf { it.isNotBlank() && it != "null" }
                ?: schedule?.optString("group")?.takeIf { it.isNotBlank() && it != "null" } ?: s.group
        val currentDate = today()
        val currentTimeline = repository.cached(homeHistoryPath(selected.copy(selectedDate = currentDate)))
        val previousTimeline = if (currentTimeline == null)
            repository.cached(homeHistoryPath(selected.copy(selectedDate = LocalDate.parse(currentDate).minusDays(1).toString())))
        else null
        val selectedTimeline = if (selected.selectedDate == currentDate) currentTimeline else repository.cached(homeHistoryPath(selected))
        mutable.update { it.copy(status = status, deviceId = device, schedule = schedule, group = group,
            timeline = selectedTimeline ?: repository.cached(timelinePath(selected)), analytics = repository.cached(analyticsPath(selected)),
            homePlanHistory = currentTimeline?.optJSONObject("home_plan_history")
                ?: previousTimeline?.optJSONObject("home_plan_history") ?: selectedTimeline?.optJSONObject("home_plan_history"),
            events = repository.cached("/v1/events?limit=50")?.optJSONArray("events")?.objects() ?: emptyList(),
            revisions=revisions?.optJSONArray("revisions")?.objects()?:emptyList(),revisionCursor=revisions?.optString("next_cursor")?.takeIf { it!="null"&&it.isNotBlank() },
            preferences = preferenceMap(prefs),scheduleThreshold=prefs?.optJSONObject("preferences")?.optInt("schedule_threshold_minutes",10)?:10,
            changes=repository.changeHistory(),energy=repository.cached("/v1/energy"),stability=repository.cached(stabilityPath(selected)),
            syncedAt = repository.syncTime(), offline = repository.connected) }
    }
    private fun preferenceMap(json: JSONObject?): Map<String, Boolean> {
        val p = json?.optJSONObject("preferences") ?: return emptyMap()
        return p.keys().asSequence().filter {!it.startsWith("_")&&p.opt(it) is Boolean}.associateWith { p.optBoolean(it, true) }
    }
    fun refresh() { if(refreshJob?.isActive==true)return;refreshJob=viewModelScope.launch { sync() } }
    private suspend fun sync() = lock.withLock {
        if(!repository.connected) return@withLock
        mutable.update { it.copy(loading = true, error = null, connected = true) }
        try {
            val status = repository.request("/v1/status")
            val devices = status.optJSONArray("devices")?.objects() ?: emptyList()
            val selected = mutable.value.deviceId.takeIf { id -> devices.any { it.optString("device_id") == id } } ?: devices.firstOrNull()?.optString("device_id") ?: ""
            mutable.update { it.copy(status = status, deviceId = selected) }
            val schedule = repository.request("/v1/schedule")
            val location = repository.request("/v1/viewer/location")
            val group=location.optString("group").takeIf {it!="null"&&it.isNotBlank()}?:""
            mutable.update { current ->
                if (current.group == group) current.copy(schedule = schedule)
                else current.copy(schedule = schedule, group = group, timeline = null, homePlanHistory = null,
                    changes = emptyList(), revisions = emptyList(), revisionCursor = null, revisionsPaged = false)
            }
            val snapshot = mutable.value
            val timeline = repository.request(homeHistoryPath(snapshot))
            mutable.update {
                if (it.deviceId != snapshot.deviceId || it.group != snapshot.group) it
                else it.copy(
                    timeline = if (it.selectedDate == snapshot.selectedDate) timeline else it.timeline,
                    homePlanHistory = timeline.optJSONObject("home_plan_history") ?: it.homePlanHistory
                )
            }
            val prefs = repository.request("/v1/viewer/preferences")
            val analytics = repository.request(analyticsPath(snapshot))
            val events = repository.request("/v1/events?limit=50")
            val revisions = repository.request("/v1/schedule/revisions?limit=20")
            val at = Instant.now().toString(); repository.markSync(at)
            mutable.update { current -> current.copy(preferences = preferenceMap(prefs),scheduleThreshold=prefs.optJSONObject("preferences")?.optInt("schedule_threshold_minutes",10)?:10,
                analytics = if(current.days == snapshot.days && current.deviceId == snapshot.deviceId) analytics else current.analytics,
                events = if(current.eventsPaged)(events.getJSONArray("events").objects()+current.events).distinctBy { e->e.optString("event_id") } else events.getJSONArray("events").objects(),
                cursor = if(current.eventsPaged)current.cursor else events.optString("next_cursor").takeIf { it != "null" && it.isNotBlank() },
                revisions = if(current.revisionsPaged)((revisions.optJSONArray("revisions")?.objects()?:emptyList())+current.revisions).distinctBy { r->r.optString("id") } else revisions.optJSONArray("revisions")?.objects() ?: emptyList(),
                revisionCursor=if(current.revisionsPaged)current.revisionCursor else revisions.optString("next_cursor").takeIf { it!="null"&&it.isNotBlank() },
                syncedAt = at, offline = false, loading = false, sessionExpires = prefs.optString("expires_at"),
                pushStatus = when { !PushSupport.available(getApplication()) -> "Push ще не під’єднані"; !prefs.optBoolean("fcm_configured") -> "Сервер push ще не готовий"; prefs.optBoolean("push_registered") -> "Push під’єднані"; else -> "Під’єдную push…" }) }
            PushSupport.register(getApplication())
            refreshChanges();refreshStability()
        } catch(e: Exception) {
            mutable.update { it.copy(loading = false, offline = true, error = errorLabel(e)) }
        } finally {withContext(Dispatchers.IO){LocalReminders.rebuild(getApplication())}}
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
    fun selectDate(date: String) { if(date==mutable.value.selectedDate)return;mutable.update { it.copy(selectedDate = date, timeline = null) }; viewModelScope.launch { restoreTimeline(); sync() } }
    private suspend fun restoreTimeline() = withContext(Dispatchers.IO) {
        val s=mutable.value
        val cached = repository.cached(homeHistoryPath(s)) ?: repository.cached(timelinePath(s))
        mutable.update {
            if (it.selectedDate != s.selectedDate || it.deviceId != s.deviceId || it.group != s.group) it
            else it.copy(timeline = cached, homePlanHistory = it.homePlanHistory ?: cached?.optJSONObject("home_plan_history"))
        }
    }
    fun selectDevice(id: String) {
        settings.edit().putString("device", id).apply()
        mutable.update { it.copy(deviceId=id,timeline=null,analytics=null,previousAnalytics=null) }; viewModelScope.launch { restoreTimeline(); sync() }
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
        withContext(Dispatchers.IO) { locationStore.save(group,street,house);repository.selectGroup(group) }
        val history=withContext(Dispatchers.IO){repository.changeHistory()}
        mutable.update { it.copy(group=group,location=locationStore.label(),timeline=null,homePlanHistory=null,analytics=null,previousAnalytics=null,schedule=null,revisions=emptyList(),revisionCursor=null,revisionsPaged=false,addressItems=emptyList(),locationMessage="Збережено",syncedAt=null,changes=history,changeDetail=null,changesCursor=null,stability=null) }
    }
    fun moreEvents() { viewModelScope.launch { lock.withLock {
        val cursor=mutable.value.cursor ?: return@withLock
        try { val response=repository.request("/v1/events?limit=50&cursor="+URLEncoder.encode(cursor,"UTF-8"));mutable.update { it.copy(events=(it.events+response.getJSONArray("events").objects()).distinctBy { e->e.getString("event_id") },eventsPaged=true,cursor=response.optString("next_cursor").takeIf { v->v!="null"&&v.isNotBlank() }) } }
        catch(e: Exception) { mutable.update { it.copy(error=errorLabel(e)) } }
    } } }
    fun changePeriod(from: String,to: String) {
        if(!validChangePeriod(from,to)){mutable.update{it.copy(changesError="Обери період до 366 днів")};return}
        mutable.update{it.copy(changesFrom=from,changesTo=to,changesCursor=null)};refreshChanges()
    }
    fun refreshChanges(more: Boolean=false) {
        if(!repository.connected)return
        if(more&&mutable.value.changesLoading)return
        changesJob?.cancel();changesJob=viewModelScope.launch {
            val snapshot=mutable.value;val cursor=if(more)snapshot.changesCursor?:return@launch else null
            mutable.update{it.copy(changesLoading=true,changesError=null)}
            try{val page=repository.request(changesPath(snapshot)+(cursor?.let {"&cursor="+URLEncoder.encode(it,"UTF-8")}?:""));val history=withContext(Dispatchers.IO){repository.changeHistory()}
                mutable.update{if(it.group==snapshot.group&&it.changesFrom==snapshot.changesFrom&&it.changesTo==snapshot.changesTo)it.copy(changes=history,changesCursor=page.optString("next_cursor").takeIf {v->v.isNotBlank()&&v!="null"},historyIndexPending=page.optBoolean("history_index_pending"),changesLoading=false) else it}
            }catch(e: kotlinx.coroutines.CancellationException){throw e}catch(_: Exception){mutable.update{it.copy(changesLoading=false,changesError="Не оновилось · показую збережені зміни")}}
        }
    }
    fun loadChange(id: String) {
        if(!id.matches(Regex("[a-zA-Z0-9-]{1,80}")))return
        viewModelScope.launch {val snapshot=mutable.value;val cached=withContext(Dispatchers.IO){repository.changeHistory().find{it.optString("id")==id}}
            if(cached!=null){mutable.update{it.copy(changeDetail=cached)};return@launch}
            try{val page=repository.request("/v1/changes/$id");val history=withContext(Dispatchers.IO){repository.changeHistory()};mutable.update{if(it.group==snapshot.group)it.copy(changeDetail=page.getJSONObject("change"),changes=history) else it}}
            catch(_: Exception){mutable.update{it.copy(changesError="Цю зміну ще не збережено. Потрібен інтернет")}}
        }
    }
    fun closeChange(){mutable.update{it.copy(changeDetail=null)}}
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
        try { repository.disconnect(); mutable.value=ViewerState() }
        catch(e: ApiException) { if(e.status==401) { LocalReminders.clear(getApplication());repository.vault.remove("session");mutable.value=ViewerState() } else mutable.update { it.copy(error=errorLabel(e)) } }
        catch(e: Exception) { mutable.update { it.copy(error="Щоб вийти, під’єднайся до інтернету") } }
    } } }
    private fun errorLabel(e: Exception): String = when {
        e is ApiException && e.status==401 -> "Код або підключення вже не діють. Під’єднайся знову."
        e is ApiException && e.status==429 -> "Зачекай хвилину й спробуй ще"
        e is ApiException -> "Сервер відповів HTTP ${e.status}. Поки показую кеш."
        else -> "Не оновилось. Перевір інтернет."
    }
}
