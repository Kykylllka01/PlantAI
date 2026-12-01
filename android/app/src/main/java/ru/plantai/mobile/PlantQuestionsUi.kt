package ru.plantai.mobile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URI
import java.util.UUID

@Composable
internal fun PlantQuestionsScreen(
    plantId: String,
    plantName: String,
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
    var linkError by remember(plantId) { mutableStateOf<String?>(null) }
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

    LaunchedEffect(history.size, sending) {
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
        linkError = null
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

    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 20.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
            }
            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                Text("Вопросы о растении", style = MaterialTheme.typography.headlineSmall)
                Text(
                    listOf(plantName, latinName).filter(String::isNotBlank).distinct().joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                )
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            state = list,
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (loading) item {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (historyError != null) item {
                Text(historyError.orEmpty(), color = colors.error, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { reload++ }) { Text("Загрузить снова") }
            }
            if (!loading && !sending && historyError == null && history.isEmpty()) item {
                Surface(
                    color = colors.surfaceVariant,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Спросите об уходе за этим растением", style = MaterialTheme.typography.titleMedium)
                        Text("DeepSeek ищет материалы и прикладывает ссылки к ответу.",
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        listOf("Почему желтеют листья?", "Как понять, что пора поливать?").forEach { example ->
                            OutlinedButton(onClick = { edit(example) }) { Text(example) }
                        }
                    }
                }
            }
            items(history, key = { it.optString("id") }) { item ->
                PlantQuestionBubble(item.optString("question")) {
                    item.optJSONObject("answer")?.let { answer ->
                        PlantAnswerCard(answer) { linkError = "Не удалось открыть источник." }
                    }
                }
            }
            if (sending) item {
                PlantQuestionBubble(draft.trim()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Ищем источники и готовим ответ…", color = colors.onSurfaceVariant)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            }
        }
        Column(
            Modifier.fillMaxWidth().padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            (sendError ?: linkError)?.let {
                Text(it, color = colors.error, style = MaterialTheme.typography.bodyMedium)
            }
            OutlinedTextField(
                value = draft, onValueChange = ::edit,
                label = { Text("Ваш вопрос") },
                enabled = !sending,
                minLines = 1, maxLines = 3,
                supportingText = if (draft.length >= 450) {
                    { Text("${draft.length}/500") }
                } else null,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = ::send,
                enabled = draft.isNotBlank() && !loading && !sending,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text(if (sendError != null) "Повторить отправку" else "Спросить") }
        }
    }
}

@Composable
private fun PlantQuestionBubble(question: String, reply: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(
            modifier = Modifier.align(Alignment.End).padding(start = 24.dp),
            color = colors.primaryContainer, contentColor = colors.onPrimaryContainer,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 5.dp),
        ) {
            Text(question, Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodyLarge)
        }
        reply()
    }
}

@Composable
private fun PlantAnswerCard(answer: JSONObject, onOpenError: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = colors.surfaceVariant, contentColor = colors.onSurface,
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Ответ PlantAI", style = MaterialTheme.typography.titleMedium)
            if (answer.optString("status") == "answered") {
                answer.objects("sections").forEach { section ->
                    val citations = section.optJSONArray("citations")
                    val references = (0 until (citations?.length() ?: 0))
                        .mapNotNull { citations?.optInt(it)?.takeIf { id -> id > 0 } }
                    val suffix = references.joinToString(" ") { "[$it]" }
                    Text(listOf(section.optString("text"), suffix).filter(String::isNotBlank).joinToString(" "),
                        style = MaterialTheme.typography.bodyLarge)
                }
                val sources = answer.objects("sources")
                if (sources.isNotEmpty()) Text("Источники", style = MaterialTheme.typography.titleSmall)
                sources.forEach { source ->
                    val url = source.optString("url")
                    val uri = runCatching { URI(url) }.getOrNull()
                    if (uri?.scheme == "https" && uri.host != null && uri.userInfo == null) {
                        TextButton(onClick = {
                            try {
                                uriHandler.openUri(url)
                            } catch (_: IllegalArgumentException) {
                                onOpenError()
                            }
                        }, contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp)) {
                            Text("[${source.optInt("number")}] ${source.optString("title").ifBlank { uri.host }}",
                                style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            } else {
                Text(answer.optString("message").ifBlank { "Для этого вопроса пока нет ответа." },
                    style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
