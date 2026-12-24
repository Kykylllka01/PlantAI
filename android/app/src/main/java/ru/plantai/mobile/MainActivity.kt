package ru.plantai.mobile

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

private data class CareLink(val plantId: String, val waterId: String?, val due: String?)

private fun Intent.careLink() = getStringExtra(OPEN_PLANT)?.let {
    CareLink(it, getStringExtra(OPEN_WATER_TASK), getStringExtra(OPEN_WATER_DATE))
}

class MainActivity : ComponentActivity() {
    private val openedPlant = mutableStateOf<CareLink?>(null)
    private val resumeCount = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openedPlant.value = intent.careLink()
        val store = LocalStore(this)
        val catalog = assets.open("catalog.json").bufferedReader().use { JSONObject(it.readText()) }
        setContent {
            PlantTheme {
                PlantApp(store, catalog, openedPlant.value, resumeCount.intValue) { openedPlant.value = null }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openedPlant.value = intent.careLink()
    }

    override fun onResume() {
        super.onResume()
        resumeCount.intValue++
    }
}

private enum class Destination { Garden, Profile, Plant, Add, Calendar, Care, Diagnose, Reminders, Plan, Questions }

@Composable
private fun PlantApp(
    store: LocalStore,
    catalog: JSONObject,
    openedPlant: CareLink?,
    resumeCount: Int,
    consumePlant: () -> Unit
) {
    val context = LocalContext.current
    var endpoint by remember { mutableStateOf(store.endpoint) }
    val api = remember(endpoint) { PlantApi(store, endpoint) }
    val coroutine = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    var accountState by remember { mutableStateOf<JSONObject?>(null) }
    var signedIn by remember { mutableStateOf(false) }
    var restored by remember { mutableStateOf(false) }
    LaunchedEffect(store) {
        val (session, cached) = withContext(Dispatchers.IO) { store.token() to store.readState() }
        accountState = cached
        signedIn = session != null
        restored = true
    }
    var offline by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var notificationsAllowed by remember { mutableStateOf(CareAlarms.allowed(context)) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var endpointDraft by remember { mutableStateOf(store.endpoint) }
    var endpointError by remember { mutableStateOf<String?>(null) }
    var destination by rememberSaveable { mutableStateOf(Destination.Garden.name) }
    var plantId by rememberSaveable { mutableStateOf("") }
    var waterId by rememberSaveable { mutableStateOf<String?>(null) }
    var waterDue by rememberSaveable { mutableStateOf<String?>(null) }
    var suggestedId by rememberSaveable { mutableStateOf<String?>(null) }
    var waterError by remember { mutableStateOf<String?>(null) }
    fun openWater(task: GardenTask) {
        waterError = null
        suggestedId = null
        waterDue = task.due.toString()
        waterId = task.id
    }
    var returnTo by rememberSaveable { mutableStateOf(Destination.Garden.name) }
    var addRequestId by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    val screen = Destination.valueOf(destination)

    fun go(next: Destination) { destination = next.name }
    fun openPlant(id: String) { plantId = id; go(Destination.Plant) }
    fun detail(next: Destination, from: Destination = screen) {
        if (next == Destination.Add) addRequestId = UUID.randomUUID().toString()
        returnTo = from.name
        go(next)
    }

    suspend fun adopt(state: JSONObject, session: String) {
        if (!state.isAccountState()) throw ApiFailure("INVALID_RESPONSE", "Сервер вернул неполные данные.")
        try {
            withContext(Dispatchers.IO) { store.saveState(state, session) }
        } catch (_: IOException) {
            coroutine.launch { snack.showSnackbar("Данные получены. Освободите место для автономной копии.") }
        }
        if (store.token() != session) return
        accountState = state
        offline = false
        CareAlarms.reconcile(context, state)
    }

    fun reset(revoke: Boolean = false) {
        if (!store.clear(revoke)) coroutine.launch {
            snack.showSnackbar("Не удалось полностью очистить данные входа. Проверьте свободное место на устройстве.")
        }
        CareAlarms.reconcile(context, null)
        waterId = null
        suggestedId = null
        consumePlant()
        accountState = null
        signedIn = false
        offline = false
        go(Destination.Garden)
    }

    LaunchedEffect(api, resumeCount, signedIn, restored) {
        if (restored) api.retryLogouts()
    }
    LaunchedEffect(resumeCount, signedIn, accountState, restored) {
        if (signedIn) {
            kotlinx.coroutines.delay(store.remainingSessionMillis())
            if (store.token() == null) reset()
        } else if (restored) {
            CareAlarms.reconcile(context, null)
        }
    }

    suspend fun authenticated(path: String, method: String, body: JSONObject? = null): JSONObject {
        val session = store.token() ?: throw ApiFailure("UNAUTHORIZED", "Войдите в аккаунт.")
        try {
            return api.call(path, method, body)
        } catch (failure: ApiFailure) {
            if (store.token() == session) {
                if (failure.code == "UNAUTHORIZED" || failure.code == "SESSION_EXPIRED") reset()
                if (failure.code == "NETWORK") offline = true
            }
            throw failure
        }
    }

    suspend fun localTime(state: JSONObject): JSONObject {
        val zone = java.time.ZoneId.systemDefault().id
        if (state.optJSONObject("profile")?.optString("timeZone") == zone ||
            zone !in java.time.ZoneId.getAvailableZoneIds()) return state
        return try {
            authenticated("/v1/profile", "PATCH", JSONObject().put("timeZone", zone))
        } catch (failure: ApiFailure) {
            if (failure.code == "UNAUTHORIZED" || failure.code == "SESSION_EXPIRED") throw failure
            state
        }
    }

    suspend fun update(path: String, method: String, body: JSONObject? = null) {
        val session = store.token() ?: throw ApiFailure("UNAUTHORIZED", "Войдите в аккаунт.")
        val fresh = authenticated(path, method, body)
        adopt(if (path == "/v1/state") localTime(fresh) else fresh, session)
    }

    fun runOperation(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        coroutine.launch {
            try {
                action()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                coroutine.launch { snack.showSnackbar(failure.message ?: "Не удалось выполнить действие.") }
            } finally {
                busy = false
            }
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notificationsAllowed = CareAlarms.allowed(context)
        CareAlarms.reconcile(context, accountState, force = granted)
        if (!granted) coroutine.launch { snack.showSnackbar("Уведомления можно разрешить в настройках Android.") }
    }

    LaunchedEffect(resumeCount, restored) {
        notificationsAllowed = CareAlarms.allowed(context)
        if (signedIn && !busy && (accountState == null || openedPlant != null || screen !in setOf(Destination.Add, Destination.Diagnose))) {
            busy = true
            try {
                update("/v1/state", "GET")
            } catch (failure: ApiFailure) {
                if (signedIn) offline = true
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(openedPlant, accountState, busy, restored) {
        if (openedPlant == null || !restored || busy) return@LaunchedEffect
        if (!signedIn) { consumePlant(); return@LaunchedEffect }
        val state = accountState ?: return@LaunchedEffect
        waterId = null
        suggestedId = null
        consumePlant()
        val plant = state.plants().find { it.string("id") == openedPlant.plantId }
        val task = state.tasks().find { it.id == openedPlant.waterId && it.plantId == openedPlant.plantId &&
            it.kind == CareKind.Water && it.due != null && it.due.toString() == openedPlant.due &&
            (offline || it.due <= state.today()) }
        when {
            plant == null -> coroutine.launch { snack.showSnackbar("Растения уже нет в саду") }
            openedPlant.waterId == null -> openPlant(openedPlant.plantId)
            task != null -> openWater(task)
            else -> coroutine.launch { snack.showSnackbar("Проверка уже не требуется") }
        }
    }

    val back = {
        when (screen) {
            Destination.Care -> go(Destination.Plant)
            Destination.Plan, Destination.Reminders, Destination.Add, Destination.Diagnose, Destination.Questions ->
                go(Destination.valueOf(returnTo))
            else -> go(Destination.Garden)
        }
    }
    BackHandler(signedIn && screen != Destination.Garden && !settings, back)

    GlassGarden {
        val state = accountState
        if (!restored) {
            EntryLoading()
        } else if (!signedIn || state == null) {
            Scaffold(
                modifier = Modifier.safeDrawingPadding(),
                containerColor = androidx.compose.ui.graphics.Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onBackground,
                snackbarHost = { SnackbarHost(snack) }
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding)) {
                    if (signedIn) {
                        Column(
                            Modifier.align(Alignment.Center).padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (offline) {
                                Text("Не удалось загрузить растения.")
                                PrimaryAction("Повторить", true, { runOperation { update("/v1/state", "GET") } })
                                TextButton(onClick = { reset(revoke = true) }) { Text("Выйти") }
                            } else CircularProgressIndicator()
                        }
                    } else {
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(1f)) {
                                key(endpoint) {
                                EntryScreen(
                                    onLoggedIn = { response ->
                                        runOperation {
                                            val freshState = response.getJSONObject("state")
                                            val session = response.getString("token")
                                            if (!freshState.isAccountState()) throw ApiFailure("INVALID_RESPONSE", "Сервер вернул неполные данные.")
                                            withContext(Dispatchers.IO) { store.saveToken(session, api.endpoint) }
                                            adopt(localTime(freshState), session)
                                            signedIn = true
                                            go(Destination.Garden)
                                        }
                                    },
                                    requestCode = { email -> api.call("/v1/auth/code", "POST", JSONObject().put("email", email)) },
                                    verify = { email, code -> api.call("/v1/auth/verify", "POST",
                                        JSONObject().put("email", email).put("code", code)) }
                                )
                                }
                            }
                            if (!store.fixedEndpoint) IconButton(
                                modifier = Modifier.align(Alignment.End).padding(end = 12.dp),
                                onClick = { endpointDraft = store.endpoint; endpointError = null; settings = true }
                            ) {
                                Icon(PlantIcons.Controls, "Настроить сервер", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        } else {
            val activeTab = when (screen) {
                Destination.Calendar -> Destination.Calendar
                Destination.Profile, Destination.Plan, Destination.Reminders -> Destination.Profile
                else -> Destination.Garden
            }
            Scaffold(
                modifier = Modifier.safeDrawingPadding(),
                containerColor = androidx.compose.ui.graphics.Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onBackground,
                snackbarHost = { SnackbarHost(snack) },
                bottomBar = {
                    val tabs = listOf(Destination.Garden, Destination.Calendar, Destination.Profile)
                    GlassTabs(tabs.indexOf(activeTab)) { go(tabs[it]) }
                }
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding)) {
                    when (screen) {
                        Destination.Garden -> GardenScreen(state, catalog, busy, offline,
                            onPlant = ::openPlant,
                            onAdd = { detail(Destination.Add) },
                            onReminders = { detail(Destination.Reminders) },
                            onCalendar = { go(Destination.Calendar) },
                        )
                        Destination.Calendar -> CalendarScreen(state, catalog, busy, offline,
                            onWater = ::openWater,
                            onAdd = { detail(Destination.Add) },
                            onNote = { id, body, saved -> runOperation {
                                val path = if (id == null) "/v1/notes" else "/v1/notes/$id"
                                val method = when {
                                    id == null -> "POST"
                                    body == null -> "DELETE"
                                    else -> "PATCH"
                                }
                                update(path, method, body)
                                saved()
                            } },
                            onTaskAction = { id, action -> runOperation {
                                update("/v1/tasks/$id/$action", "POST", taskRequest(state, id, action))
                                if (action == "dry" && accountState?.tasks()?.none {
                                        it.id == id && it.suggestion != null
                                    } == true) coroutine.launch {
                                    snack.showSnackbar("Ранний полив отмечен")
                                }
                            } },
                            onInterval = { id, days -> runOperation {
                                update("/v1/tasks/$id", "PATCH", JSONObject().put("intervalDays", days))
                                coroutine.launch { snack.showSnackbar("Интервал полива изменён") }
                            } },
                        )
                        Destination.Plant, Destination.Care -> PlantScreen(state, catalog, plantId, busy,
                            care = screen == Destination.Care, onCare = { go(Destination.Care) },
                            onBack = back, onDiagnose = { detail(Destination.Diagnose) },
                            onQuestions = { detail(Destination.Questions) },
                            onInterval = { id, days -> runOperation {
                                update("/v1/tasks/$id", "PATCH", JSONObject().put("intervalDays", days))
                            } },
                            onDelete = { runOperation {
                                update("/v1/plants/$plantId", "DELETE")
                                go(Destination.Garden)
                            } }
                        )
                        Destination.Questions -> {
                            val plant = state.objects("plants").firstOrNull { it.optString("id") == plantId }
                            val species = catalog.objects("species").firstOrNull {
                                it.optString("id") == plant?.optString("speciesId")
                            }
                            val path = "/v1/plants/$plantId/questions"
                            PlantQuestionsScreen(
                                plantId = plantId,
                                speciesId = plant?.optString("speciesId").orEmpty(),
                                plantName = plant?.optString("name").orEmpty().ifBlank {
                                    species?.optString("name").orEmpty()
                                },
                                latinName = species?.optString("latinName").orEmpty(),
                                onBack = back,
                                onLoad = { authenticated(path, "GET") },
                                onAsk = { question, requestId ->
                                    authenticated(path, "POST", JSONObject()
                                        .put("question", question).put("requestId", requestId))
                                },
                            )
                        }
                        Destination.Profile -> ProfileScreen(state, busy,
                            onReminders = { detail(Destination.Reminders) },
                            onPlan = { detail(Destination.Plan) },
                            onLogout = { reset(revoke = true) },
                            requestDeletionCode = {
                                authenticated("/v1/account/delete-code", "POST").optString("devCode")
                            },
                            onDeleteAccount = { code ->
                                authenticated("/v1/account", "DELETE", JSONObject().put("code", code))
                                reset()
                            },
                        )
                        Destination.Reminders -> ReminderScreen(state, busy, notificationsAllowed, back) { time, enabled, types ->
                            runOperation {
                                update("/v1/profile", "PATCH", JSONObject()
                                    .put("reminderTime", time).put("remindersEnabled", enabled)
                                    .put("reminderTypes", org.json.JSONArray(types)))
                                if (enabled && Build.VERSION.SDK_INT >= 33 &&
                                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                                    android.content.pm.PackageManager.PERMISSION_GRANTED) {
                                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                                back()
                            }
                        }
                        Destination.Plan -> if (state.optJSONObject("plan")?.optBoolean("testMode") == true) {
                            PlanScreen(state, busy, back,
                                onStart = { runOperation { update("/v1/subscription/start", "POST") } },
                                onCancel = { runOperation { update("/v1/subscription/cancel", "POST") } }
                            )
                        } else LaunchedEffect(Unit) { go(Destination.Garden) }
                        Destination.Add, Destination.Diagnose -> {
                            val target = state.objects("plants").firstOrNull { it.optString("id") == plantId }
                            PhotoFlow(
                                kind = if (screen == Destination.Add) "identify" else "diagnose",
                                catalog = catalog, plantName = target?.optString("name"),
                                speciesId = target?.optString("speciesId").orEmpty(), onBack = back,
                                testPlanAvailable = state.optJSONObject("plan")?.optBoolean("testMode") == true,
                                onAnalyze = { kind, image, extra, answers ->
                                    val body = JSONObject().put("kind", kind).put("imageBase64", image)
                                        .put("answers", JSONArray(answers))
                                    if (extra != null) body.put("extraImageBase64", extra)
                                    if (kind == "diagnose") body.put("plantId", plantId)
                                    authenticated("/v1/analyze", "POST", body)
                                },
                                onAdd = { species, name, photo ->
                                    val body = JSONObject().put("requestId", addRequestId)
                                        .put("speciesId", species).put("name", name)
                                    if (photo != null) body.put("photoBase64", photo)
                                    update("/v1/plants", "POST", body)
                                    go(Destination.Garden)
                                },
                                onLimit = { detail(Destination.Plan, Destination.Garden) }
                            )
                        }
                    }
                }
            }
        }
    }

    val state = accountState
    if (signedIn && state != null && (waterId != null || suggestedId != null)) {
        val task = state.tasks().find { it.id == (waterId ?: suggestedId) && it.kind == CareKind.Water }
        val plant = state.plants().find { it.string("id") == task?.plantId }
        val speciesId = plant?.string("speciesId").orEmpty()
        val species = remember(catalog, speciesId) { catalog.species()[speciesId] }
        if (task == null || plant == null || (waterId != null && task.due.toString() != waterDue)) {
            LaunchedEffect(Unit) {
                waterId = null
                suggestedId = null
                snack.showSnackbar("Расписание уже изменилось")
            }
        } else if (waterId != null) {
            WaterReminder(plant, species, busy, onClose = { waterId = null }, error = waterError,
                onAction = { action -> runOperation {
                    waterError = null
                    try {
                        if (offline) {
                            update("/v1/state", "GET")
                            if (accountState?.tasks()?.none { it.id == task.id && it.due == task.due } != false)
                                return@runOperation
                        }
                        update("/v1/tasks/${task.id}/$action", "POST", taskRequest(state, task.id, action))
                        waterId = null
                        if (action == "wet" && accountState?.tasks()?.any {
                                it.id == task.id && it.suggestion != null
                            } == true) suggestedId = task.id
                        else coroutine.launch {
                            snack.showSnackbar(when (action) {
                                "complete" -> "Полив отмечен"
                                "wet" -> "Проверим грунт завтра"
                                else -> "Проверка перенесена на завтра"
                            })
                        }
                    } catch (failure: ApiFailure) {
                        waterError = failure.message ?: "Не удалось сохранить. Попробуйте ещё раз."
                    }
                } })
        } else if (task.suggestion != null) {
            IntervalSuggestion(task, speciesId, plantName(plant, species), !busy && !offline,
                { suggestedId = null }, { days -> runOperation {
                    update("/v1/tasks/${task.id}", "PATCH", JSONObject().put("intervalDays", days))
                    coroutine.launch { snack.showSnackbar("Интервал полива изменён") }
                } }, { runOperation {
                    update("/v1/tasks/${task.id}/dismiss", "POST", taskRequest(state, task.id, "dismiss"))
                } })
        } else LaunchedEffect(Unit) { suggestedId = null }
    }

    if (!store.fixedEndpoint && (settings || restored && endpoint.isBlank())) {
        AlertDialog(
            onDismissRequest = { settings = false },
            title = { Text("Сервер PlantAI") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Укажите HTTPS-адрес сервера. Для локальной проверки по USB используйте 127.0.0.1:8787.")
                    GlassField(
                        value = endpointDraft, onValueChange = { endpointDraft = it; endpointError = null },
                        label = { Text("Адрес сервера") }, singleLine = true,
                        isError = endpointError != null, modifier = Modifier.fillMaxWidth()
                    )
                    endpointError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    try { store.endpoint = endpointDraft; endpoint = store.endpoint; settings = false }
                    catch (_: Exception) { endpointError = "Введите полный адрес сервера." }
                }) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { settings = false }) { Text("Отмена") } }
        )
    }
}

private fun taskRequest(state: JSONObject, id: String, action: String): JSONObject {
    val task = state.objects("tasks").firstOrNull { it.optString("id") == id }
    val revision = "$id:$action:${task?.optString("dueDate")}:${task?.optInt("intervalDays")}"
    return JSONObject().put("requestId", UUID.nameUUIDFromBytes(revision.toByteArray()).toString())
}
