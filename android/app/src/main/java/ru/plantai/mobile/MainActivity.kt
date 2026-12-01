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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddCircle
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

class MainActivity : ComponentActivity() {
    private val openedPlant = mutableStateOf<String?>(null)
    private val resumeCount = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openedPlant.value = intent.getStringExtra(OPEN_PLANT)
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
        openedPlant.value = intent.getStringExtra(OPEN_PLANT)
    }

    override fun onResume() {
        super.onResume()
        resumeCount.intValue++
    }
}

private enum class Destination { Garden, Profile, Plant, Add, Health, Diagnose, Reminders, Plan, Questions }

@Composable
private fun PlantApp(
    store: LocalStore,
    catalog: JSONObject,
    openedPlant: String?,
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

    fun reset() {
        store.clear()
        CareAlarms.reconcile(context, null)
        accountState = null
        signedIn = false
        offline = false
        go(Destination.Garden)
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

    suspend fun update(path: String, method: String, body: JSONObject? = null) {
        val session = store.token() ?: throw ApiFailure("UNAUTHORIZED", "Войдите в аккаунт.")
        adopt(authenticated(path, method, body), session)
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
        if (signedIn && !busy && (accountState == null || screen !in setOf(Destination.Add, Destination.Diagnose))) {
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

    LaunchedEffect(openedPlant, accountState) {
        if (openedPlant != null && accountState != null) {
            if (accountState?.objects("plants")?.any { it.optString("id") == openedPlant } == true) {
                openPlant(openedPlant)
            }
            consumePlant()
        }
    }

    val back = {
        when (screen) {
            Destination.Plan, Destination.Reminders, Destination.Add, Destination.Diagnose, Destination.Questions ->
                go(Destination.valueOf(returnTo))
            else -> go(Destination.Garden)
        }
    }
    BackHandler(signedIn && screen != Destination.Garden && !settings, back)

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        val state = accountState
        if (!restored) {
            EntryLoading()
        } else if (!signedIn || state == null) {
            Scaffold(
                modifier = Modifier.safeDrawingPadding(),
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
                                Button(onClick = { runOperation { update("/v1/state", "GET") } }) { Text("Повторить") }
                                TextButton(onClick = { reset() }) { Text("Выйти") }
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
                                            adopt(freshState, session)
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
                            if (!store.fixedEndpoint) TextButton(
                                modifier = Modifier.align(Alignment.CenterHorizontally),
                                onClick = { endpointDraft = store.endpoint; endpointError = null; settings = true }
                            ) { Text("Настроить сервер") }
                        }
                    }
                }
            }
        } else {
            val cityMissing = state.optJSONObject("profile")?.optString("city").isNullOrBlank()
            if (cityMissing) {
                Scaffold(
                    modifier = Modifier.safeDrawingPadding(),
                    snackbarHost = { SnackbarHost(snack) }
                ) { padding ->
                    CityScreen(catalog, busy, Modifier.padding(padding)) { city, timeZone ->
                        runOperation { update("/v1/profile", "PATCH", JSONObject()
                            .put("city", city).put("timeZone", timeZone)) }
                    }
                }
            } else {
                val topLevel = screen in setOf(Destination.Garden, Destination.Profile, Destination.Health)
                Scaffold(
                    modifier = Modifier.safeDrawingPadding(),
                    snackbarHost = { SnackbarHost(snack) },
                    bottomBar = {
                        if (topLevel) NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                            val fontScale = LocalDensity.current.fontScale
                            listOf(
                                Triple(Destination.Garden, "Растения", Icons.Outlined.Home),
                                Triple(Destination.Add, "Добавить", Icons.Outlined.AddCircle),
                                Triple(Destination.Health, "Здоровье", Icons.Outlined.FavoriteBorder),
                                Triple(Destination.Profile, "Профиль", Icons.Outlined.Person)
                            ).forEach { (tab, label, icon) ->
                                NavigationBarItem(
                                    selected = screen == tab,
                                    icon = { Icon(icon, contentDescription = null) },
                                    label = {
                                        Text(
                                            label,
                                            style = if (fontScale > 1.3f) MaterialTheme.typography.labelSmall
                                                else MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    onClick = { if (tab == Destination.Add) detail(tab) else go(tab) }
                                )
                            }
                        }
                    }
                ) { padding ->
                    Box(Modifier.fillMaxSize().padding(padding)) {
                        when (screen) {
                            Destination.Garden -> GardenScreen(state, catalog, busy, offline,
                                onPlant = ::openPlant,
                                onComplete = { id -> runOperation {
                                    update("/v1/tasks/$id/complete", "POST", taskRequest(state, id, "complete"))
                                } },
                                onSnooze = { id -> runOperation {
                                    update("/v1/tasks/$id/snooze", "POST", taskRequest(state, id, "snooze"))
                                } },
                                onAdd = { detail(Destination.Add) },
                                onReminders = { detail(Destination.Reminders) },
                                onPlan = { detail(Destination.Plan) },
                                notificationsAllowed = notificationsAllowed
                            )
                            Destination.Plant -> PlantScreen(state, catalog, plantId, busy,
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
                            Destination.Profile -> ProfileScreen(state, catalog, busy,
                                onReminders = { detail(Destination.Reminders) },
                                onPlan = { detail(Destination.Plan) },
                                onLogout = { runOperation {
                                    try { api.call("/v1/auth/logout", "POST") }
                                    finally { reset() }
                                } },
                                onDeleteAccount = { runOperation {
                                    authenticated("/v1/account", "DELETE")
                                    reset()
                                } },
                                onCity = { name, timeZone -> runOperation {
                                    update("/v1/profile", "PATCH", JSONObject().put("city", name).put("timeZone", timeZone))
                                } }
                            )
                            Destination.Reminders -> ReminderScreen(state, busy, notificationsAllowed, back) { time, enabled ->
                                runOperation {
                                    update("/v1/profile", "PATCH", JSONObject()
                                        .put("reminderTime", time).put("remindersEnabled", enabled))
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
                            Destination.Health -> HealthScreen(state, onAdd = { detail(Destination.Add) }) { id ->
                                plantId = id
                                detail(Destination.Diagnose)
                            }
                            Destination.Add, Destination.Diagnose -> {
                                val plantName = state.objects("plants").firstOrNull {
                                    it.optString("id") == plantId
                                }?.optString("name")
                                PhotoFlow(
                                    kind = if (screen == Destination.Add) "identify" else "diagnose",
                                    catalog = catalog, plantName = plantName, onBack = back,
                                    testPlanAvailable = state.optJSONObject("plan")?.optBoolean("testMode") == true,
                                    onAnalyze = { kind, image, extra, answers ->
                                        val body = JSONObject().put("kind", kind).put("imageBase64", image)
                                            .put("answers", JSONArray(answers))
                                        if (extra != null) body.put("extraImageBase64", extra)
                                        if (kind == "diagnose") body.put("plantId", plantId)
                                        authenticated("/v1/analyze", "POST", body)
                                    },
                                    onAdd = { species, name, room, photo ->
                                        val body = JSONObject().put("requestId", addRequestId)
                                            .put("speciesId", species).put("name", name).put("room", room)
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
    }

    if (!store.fixedEndpoint && (settings || restored && endpoint.isBlank())) {
        AlertDialog(
            onDismissRequest = { settings = false },
            title = { Text("Сервер PlantAI") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Укажите HTTPS-адрес сервера. Для локальной проверки по USB используйте 127.0.0.1:8787.")
                    OutlinedTextField(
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
