package ru.plantai.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

@Composable
internal fun PlantQuestionsScreen(
    plantId: String,
    plantName: String,
    speciesId: String,
    latinName: String,
    onBack: () -> Unit,
    onLoad: suspend () -> JSONObject,
    onAsk: suspend (String, String) -> JSONObject,
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val list = rememberLazyListState()
    var history by remember(plantId) { mutableStateOf(emptyList<JSONObject>()) }
    var loading by remember(plantId) { mutableStateOf(true) }
    var sending by remember(plantId) { mutableStateOf(false) }
    var historyError by remember(plantId) { mutableStateOf<String?>(null) }
    var sendError by remember(plantId) { mutableStateOf<String?>(null) }
    var preview by remember(plantId) { mutableStateOf<List<Article>?>(null) }
    var reload by remember(plantId) { mutableIntStateOf(0) }
    var draft by rememberSaveable(plantId) { mutableStateOf("") }
    var requestId by rememberSaveable(plantId) { mutableStateOf<String?>(null) }

    LaunchedEffect(plantId, reload) {
        loading = true
        historyError = null
        try {
            val response = onLoad()
            if (response.optJSONArray("questions") == null) {
                throw ApiFailure("INVALID_RESPONSE", "Не удалось прочитать историю вопросов.")
            }
            history = response.objects("questions")
            if (requestId != null && history.any { it.optString("id") == requestId }) {
                draft = ""
                requestId = null
            }
        } catch (failure: ApiFailure) {
            historyError = failure.message
        } finally {
            loading = false
        }
    }

    LaunchedEffect(history.lastOrNull()?.optString("id"), sending) {
        val offset = if (historyError != null) 1 else 0
        if (sending) list.scrollToItem(history.size + offset)
        else if (history.isNotEmpty()) list.scrollToItem(history.lastIndex + offset)
    }

    fun edit(value: String) {
        val next = value.take(500)
        if (draft != next) {
            draft = next
            requestId = null
            sendError = null
        }
    }

    fun send() {
        val question = draft.trim()
        if (question.isEmpty() || loading || sending) return
        val id = requestId ?: UUID.randomUUID().toString().also { requestId = it }
        sendError = null
        sending = true
        focus.clearFocus()
        scope.launch {
            try {
                val response = onAsk(question, id)
                if (response.optString("id") != id || response.optJSONObject("answer") == null) {
                    throw ApiFailure("INVALID_RESPONSE", "Не удалось прочитать ответ. Повторите отправку.")
                }
                history = (history.filterNot { it.optString("id") == id } + response).takeLast(25)
                draft = ""
                requestId = null
            } catch (failure: ApiFailure) {
                sendError = failure.message
            } finally {
                sending = false
            }
        }
    }

    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BackAction(onBack)
            Column(Modifier.weight(1f).padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Чат с PlantAI", style = MaterialTheme.typography.headlineSmall)
                Text(plantName.ifBlank { latinName }, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, color = colors.onSurfaceVariant)
            }
            Box(Modifier.size(48.dp).glass(CircleShape), Alignment.Center) {
                Botanical(speciesId, Modifier.size(42.dp))
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
            contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (historyError != null) item {
                SheetCard {
                    Muted(historyError.orEmpty())
                    SecondaryAction("Загрузить снова", !loading && !sending, { reload++ })
                }
            }
            if (!loading && !sending && historyError == null && history.isEmpty()) item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PottedPlant(speciesId, Modifier.size(150.dp))
                    Text("Чем помочь?", style = MaterialTheme.typography.headlineMedium)
                    Text("Опишите, что изменилось у растения, или выберите вопрос.", Modifier.widthIn(max = 300.dp),
                        style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = colors.onSurfaceVariant)
                    listOf("Почему желтеют листья?" to CareKind.Light,
                        "Как понять, что пора поливать?" to CareKind.Water,
                        "Когда пересаживать?" to CareKind.Repot).forEach { (example, kind) ->
                        Row(Modifier.fillMaxWidth().glass().clickable(role = Role.Button) { edit(example) }
                            .heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CareMark(kind, Modifier.size(21.dp))
                            Text(example, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            Icon(PlantIcons.Open, null, Modifier.size(18.dp), tint = colors.primary)
                        }
                    }
                }
            }
            items(history, key = { it.optString("id") }) { item ->
                Question(item.optString("question"))
                item.optJSONObject("answer")?.let { answer -> Answer(answer, plantName) { preview = it } }
            }
            if (sending) item {
                Question(draft.trim())
                Row(Modifier.glass().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Muted("Проверяю материалы об уходе…")
                }
            }
        }
        if (!sending && (history.isEmpty() || draft.isNotBlank())) {
            Text("Для ответа DeepSeek может получить ваш вопрос и до трёх предыдущих об этом растении. Не указывайте личные данные.",
                Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        sendError?.let {
            Text(it, Modifier.padding(vertical = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
                color = colors.error, style = MaterialTheme.typography.bodyMedium)
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).glass(RoundedCornerShape(30.dp), dense = true)
            .padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = if (sending) "" else draft, onValueChange = ::edit,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { contentDescription = "Ваш вопрос" },
                enabled = !sending, maxLines = 4,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                decorationBox = { field ->
                    Box(Modifier.padding(end = 8.dp, top = 8.dp, bottom = 8.dp), contentAlignment = Alignment.CenterStart) {
                        if (draft.isEmpty() || sending) Text("Ваш вопрос", color = colors.onSurfaceVariant)
                        field()
                    }
                },
            )
            IconAction(PlantIcons.Send, if (sendError == null) "Спросить" else "Повторить отправку",
                enabled = draft.isNotBlank() && !loading && !sending, filled = true, onClick = ::send)
        }
        if (draft.length >= 450) Muted(draft.length.toString() + "/500", small = true)
    }
    preview?.let { ArticlesSheet(it) { preview = null } }
}

@Composable
private fun Question(question: String) {
    Box(Modifier.fillMaxWidth().padding(start = 32.dp, bottom = 12.dp), Alignment.CenterEnd) {
        Text(question, Modifier.background(MaterialTheme.colorScheme.primary, RoundedCornerShape(23.dp, 23.dp, 6.dp, 23.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp), color = Color.White, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun Answer(answer: JSONObject, plantName: String, show: (List<Article>) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val articles = remember(answer, plantName) { articlesFor(answer, plantName) }
    SheetCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Box(Modifier.size(30.dp).sapphire(), Alignment.Center) {
                Icon(PlantIcons.Plus, null, Modifier.size(19.dp), tint = Color.White)
            }
            Text(if (answer.optString("origin") == "catalog") "Справочник PlantAI" else "PlantAI",
                style = MaterialTheme.typography.titleMedium)
        }
        if (answer.optString("status") == "answered") {
            answer.objects("sections").forEach { section ->
                val body = withoutMarkers(section.optString("text"))
                if (body.isNotEmpty()) Text(body, style = MaterialTheme.typography.bodyLarge)
            }
            if (articles.isNotEmpty()) {
                Row(Modifier.padding(top = 4.dp).glass(CircleShape, colors.primaryContainer)
                    .clickable(role = Role.Button) { show(articles) }
                    .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Icon(PlantIcons.Book, null, Modifier.size(19.dp), tint = colors.primary)
                    Text("Источники (" + articles.size + ")", style = MaterialTheme.typography.titleSmall,
                        color = colors.onPrimaryContainer)
                    Icon(PlantIcons.Up, null, Modifier.size(17.dp), tint = colors.primary)
                }
            }
        } else Text(withoutMarkers(answer.optString("message")).ifBlank { "Уточните, что происходит с растением." })
    }
}
