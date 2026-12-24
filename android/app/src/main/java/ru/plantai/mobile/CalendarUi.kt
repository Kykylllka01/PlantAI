package ru.plantai.mobile

import androidx.compose.foundation.border
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID

private val monthLabel = DateTimeFormatter.ofPattern("LLLL yyyy", Russian)
private val spokenDay = DateTimeFormatter.ofPattern("EEEE, d MMMM", Russian)
private typealias NoteAction = (String?, JSONObject?, () -> Unit) -> Unit

@Composable
internal fun CalendarScreen(
    state: JSONObject, catalog: JSONObject, busy: Boolean, offline: Boolean, onAdd: () -> Unit,
    onNote: NoteAction, onTaskAction: (String, String) -> Unit, onInterval: (String, Int) -> Unit,
    onWater: (GardenTask) -> Unit,
) {
    val today = state.today()
    var selected by rememberSaveable(today) { mutableStateOf(today.toEpochDay()) }
    val day = LocalDate.ofEpochDay(selected)
    val plants = remember(state) { state.plants().associateBy { it.string("id") } }
    val species = remember(catalog) { catalog.species() }
    val tasks = remember(state) {
        state.tasks().filter { it.due != null && it.plantId in plants }
            .sortedBy { it.due }.groupBy { maxOf(today, it.due!!).toString() }
    }
    val notes = remember(state) { state.objects("notes").groupBy { it.string("day") } }
    val history = remember(state) { state.objects("completed").groupBy { it.string("day") } }
    val dayTasks = tasks[day.toString()].orEmpty()
    val watering = remember(tasks) { tasks.values.flatten().filter { it.kind == CareKind.Water } }
    val suggestions = watering.filter { it.suggestion != null }
    var picker by rememberSaveable { mutableStateOf(false) }
    var feedback by rememberSaveable { mutableStateOf<String?>(null) }
    val dayNotes = notes[day.toString()].orEmpty()
    val done = history[day.toString()].orEmpty()
    var focused by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val colors = MaterialTheme.colorScheme
    fun name(id: String) = plants[id]?.let { plantName(it, species[it.string("speciesId")]) }.orEmpty()
    fun openTask(task: GardenTask) {
        if (task.kind == CareKind.Water && task.due != null && task.due <= today) onWater(task)
        else focused = task.id
    }
    fun report(task: GardenTask, action: String) {
        focused = null
        selected = today.toEpochDay()
        feedback = task.id
        onTaskAction(task.id, action)
    }
    Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 640.dp).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Title("Задачи") }
                    if (day != today) TextButton(onClick = { selected = today.toEpochDay() }) { Text("Сегодня") }
                }
            }
            item {
                WeekPicker(day, today, { selected = it.toEpochDay() }) { date ->
                    val key = date.toString()
                    when {
                        key in tasks || notes[key].orEmpty().any { !it.optBoolean("done") } -> "Есть дела"
                        key in history || key in notes -> "Выполнено"
                        else -> ""
                    }
                }
            }
            if (offline) item { Banner("Нет соединения. Показаны сохранённые данные.", announce = true) }
            if (watering.isNotEmpty()) item {
                Row(Modifier.fillMaxWidth().glass(CircleShape)
                    .clickable(enabled = !busy && !offline, role = Role.Button) { picker = true }
                    .heightIn(min = 52.dp).padding(horizontal = 18.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CareMark(CareKind.Water, Modifier.size(22.dp))
                    Text("Проверить грунт", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Icon(PlantIcons.Next, null, tint = colors.primary)
                }
            }
            if (day == today) items(suggestions, key = { "moisture:" + it.id }) { task ->
                SheetCard(Modifier.clickable(enabled = !busy && !offline, role = Role.Button) { feedback = task.id }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(name(task.plantId), style = MaterialTheme.typography.titleMedium)
                            Muted("Изменить интервал полива?")
                        }
                        Icon(PlantIcons.Next, "Открыть предложение", tint = colors.primary)
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Title(if (day == today) "Сегодня" else day.format(ShortDate), MaterialTheme.typography.headlineSmall) }
                    if (plants.isNotEmpty()) TextButton(onClick = { editing = "" }, enabled = !busy) {
                        Icon(PlantIcons.Add, null, Modifier.size(20.dp))
                        Text("Заметка")
                    }
                }
            }
            if (plants.isEmpty()) {
                item { Muted("После добавления растения здесь появится расписание ухода.") }
                item { PrimaryAction("Добавить растение", !busy, onAdd, PlantIcons.Add) }
            } else if (dayTasks.isEmpty() && dayNotes.isEmpty() && done.isEmpty()) {
                item {
                    SheetCard {
                        Text(if (day == today) "На сегодня задач нет" else "На этот день задач нет",
                            style = MaterialTheme.typography.titleMedium)
                        val next = (tasks.keys + notes.filterValues { entries -> entries.any { !it.optBoolean("done") } }.keys)
                            .filter { it > day.toString() }.minOrNull()?.let { LocalDate.parse(it) }
                        if (next != null) {
                            TextButton(onClick = { selected = next.toEpochDay() }, contentPadding = PaddingValues(0.dp)) {
                                Text("Ближайший уход — ${next.format(ShortDate)}")
                                Icon(PlantIcons.Next, null)
                            }
                        } else Muted("Добавьте заметку, чтобы запланировать уход.")
                    }
                }
            }
            items(dayTasks, key = { it.id }) { task ->
                val plant = plants.getValue(task.plantId)
                TaskCard(task, plant, species[plant.string("speciesId")], today, busy,
                    open = { openTask(task) }, complete = { onTaskAction(task.id, "complete") })
            }
            items(dayNotes, key = { it.string("id") }) { note ->
                val checked = note.optBoolean("done")
                val id = note.string("id")
                SheetCard(padding = 8) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(48.dp).clip(CircleShape)
                            .toggleable(checked, enabled = !busy, role = Role.Checkbox) {
                                onNote(id, JSONObject().put("done", it)) {}
                            }.semantics { contentDescription = "Отметить заметку «${note.string("text")}»" },
                            Alignment.Center) {
                            Box(Modifier.size(25.dp).then(if (checked) Modifier.sapphire()
                                else Modifier.border(1.7.dp, colors.primary.copy(alpha = .7f), CircleShape)),
                                Alignment.Center) {
                                if (checked) Icon(PlantIcons.Check, null, Modifier.size(18.dp), tint = colors.onPrimary)
                            }
                        }
                        Spacer(Modifier.width(4.dp))
                        Column(Modifier.weight(1f).clickable(enabled = !busy, role = Role.Button,
                            onClickLabel = "Изменить заметку") { editing = id }.padding(vertical = 6.dp)) {
                            Muted(name(note.string("plantId")), small = true)
                            Text(note.string("text"), style = MaterialTheme.typography.titleMedium,
                                textDecoration = if (checked) TextDecoration.LineThrough else null)
                        }
                        IconButton({ editing = id }, enabled = !busy) {
                            Box(Modifier.size(36.dp).background(colors.primaryContainer, CircleShape), Alignment.Center) {
                                Icon(PlantIcons.Edit, "Изменить заметку", Modifier.size(19.dp), tint = colors.primary)
                            }
                        }
                    }
                }
            }
            if (done.isNotEmpty()) item { Title("Выполнено", MaterialTheme.typography.titleLarge) }
            items(done) { entry ->
                val kind = CareKind.entries.find { it.key == entry.string("type") }
                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(PlantIcons.Check, null, tint = colors.primary)
                    Text("${kind?.title.orEmpty()} для ${name(entry.string("plantId"))}")
                }
            }
        }
    }
    if (picker) GardenSheet({ picker = false }) {
        SheetTitle("Проверить грунт") { picker = false }
        Muted("Выберите растение. Под названием указана дата следующей проверки.")
        watering.forEach { task ->
            val plant = plants.getValue(task.plantId)
            Row(Modifier.fillMaxWidth().glass().clickable(role = Role.Button) {
                picker = false
                openTask(task)
            }.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Botanical(plant.string("speciesId"), Modifier.size(52.dp))
                Column(Modifier.weight(1f)) {
                    Text(name(task.plantId), style = MaterialTheme.typography.titleMedium)
                    task.due?.let { Muted(dueText(it, today), small = true) }
                }
                Icon(PlantIcons.Next, null, tint = colors.primary)
            }
        }
    }
    suggestions.find { it.id == feedback }?.let { task ->
        IntervalSuggestion(task, plants.getValue(task.plantId).string("speciesId"), name(task.plantId),
            !busy && !offline, { feedback = null }, { onInterval(task.id, it) },
            { onTaskAction(task.id, "dismiss") })
    }
    (dayTasks.find { it.id == focused } ?: watering.find { it.id == focused })?.let { task ->
        TaskSheet(task, name(task.plantId), today, busy, onClose = { focused = null },
            onComplete = { focused = null; onTaskAction(task.id, "complete") },
            onSnooze = { focused = null; onTaskAction(task.id, "snooze") },
            onDry = { report(task, "dry") })
    }
    editing?.let { id ->
        NoteEditor(day, plants.keys.associateWith(::name), dayNotes.find { it.string("id") == id },
            busy, onNote) { editing = null }
    }
}

@Composable
internal fun IntervalSuggestion(
    task: GardenTask, speciesId: String, name: String, enabled: Boolean, onClose: () -> Unit,
    onInterval: (Int) -> Unit, onDismiss: () -> Unit,
) {
    val days = task.suggestion ?: return
    val sooner = days < task.interval
    GardenSheet({ onClose() }) {
        SheetTitle(if (sooner) "Грунт быстро высыхает" else "Грунт долго остаётся влажным") { onClose() }
        SheetCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Botanical(speciesId, Modifier.size(64.dp))
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.titleLarge)
                    Muted("Сейчас раз в " + dayCount(task.interval))
                }
            }
            Text(if (sooner) "Дважды вы поливали раньше срока. Проверять грунт на день раньше?"
                else "Дважды в день проверки грунт был влажным. Увеличить интервал на день?")
        }
        Muted("Новый интервал будет действовать круглый год. Вернуть сезонный график можно в разделе «Уход».", small = true)
        PrimaryAction("Проверять раз в " + dayCount(days), enabled, {
            onClose()
            onInterval(days)
        })
        SecondaryAction("Оставить как есть", enabled, {
            onClose()
            onDismiss()
        })
    }
}

@Composable
private fun WeekPicker(day: LocalDate, today: LocalDate, select: (LocalDate) -> Unit, status: (LocalDate) -> String) {
    val colors = MaterialTheme.colorScheme
    val monday = day.minusDays(day.dayOfWeek.value - 1L)
    val large = LocalDensity.current.fontScale > 1.3f
    Surface(modifier = Modifier.glass(MaterialTheme.shapes.extraLarge), color = androidx.compose.ui.graphics.Color.Transparent, shape = MaterialTheme.shapes.extraLarge) {
        Column(Modifier.fillMaxWidth().padding(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                IconButton({ select(day.minusWeeks(1)) }) { Icon(PlantIcons.Back, "Предыдущая неделя") }
                Text(day.format(monthLabel).replaceFirstChar { it.uppercase() },
                    style = if (large) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium)
                IconButton({ select(day.plusWeeks(1)) }) { Icon(PlantIcons.Next, "Следующая неделя") }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                repeat(7) { index ->
                    val date = monday.plusDays(index.toLong())
                    val selected = date == day
                    val text = if (selected) colors.onPrimary else colors.onSurface
                    val mark = status(date)
                    Column(Modifier.weight(1f).clip(MaterialTheme.shapes.medium)
                        .background(when { selected -> colors.primary; date == today -> colors.primaryContainer; else -> androidx.compose.ui.graphics.Color.Transparent })
                        .selectable(selected, role = Role.Tab) { select(date) }
                        .semantics { contentDescription = listOf(date.format(spokenDay), mark).filter { it.isNotBlank() }.joinToString(", ") }
                        .padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val label = listOf("Пн","Вт","Ср","Чт","Пт","Сб","Вс")[index]
                        Text(label, style = MaterialTheme.typography.labelSmall,
                            color = if (selected) colors.primaryContainer else colors.onSurfaceVariant)
                        Text(date.dayOfMonth.toString(), style = if (large) MaterialTheme.typography.labelSmall
                            else MaterialTheme.typography.titleMedium, color = text, maxLines = 1)
                        Box(Modifier.size(6.dp).background(when {
                            mark.isEmpty() -> androidx.compose.ui.graphics.Color.Transparent
                            selected -> colors.onPrimary
                            mark == "Есть дела" -> colors.primary
                            else -> colors.outline
                        }, CircleShape))
                    }
                }
            }
        }
    }
}

@Composable
private fun NoteEditor(day: LocalDate, plants: Map<String, String>, note: JSONObject?,
                       busy: Boolean, onNote: NoteAction, close: () -> Unit) {
    var plant by rememberSaveable { mutableStateOf(note?.string("plantId") ?: plants.keys.firstOrNull().orEmpty()) }
    var text by rememberSaveable { mutableStateOf(note?.string("text").orEmpty()) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val requestId = rememberSaveable(plant, text) { UUID.randomUUID().toString() }
    val id = note?.string("id")
    GardenSheet(close) {
        SheetTitle("Заметка на ${day.format(ShortDate)}", close)
        if (note == null && plants.size > 1) {
            Box {
                OutlinedButton(onClick = { choosing = true }, modifier = Modifier.fillMaxWidth(), enabled = !busy) {
                    Text(plants[plant].orEmpty(), Modifier.weight(1f))
                    Icon(PlantIcons.Down, "Выбрать растение")
                }
                DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                    plants.forEach { (key, name) ->
                        DropdownMenuItem(text = { Text(name) }, onClick = { plant = key; choosing = false })
                    }
                }
            }
        } else Text(plants[plant].orEmpty(), style = MaterialTheme.typography.titleMedium)
        GlassField(text, { text = it.take(500) }, Modifier.fillMaxWidth(), enabled = !busy,
            label = { Text("Что сделать или запомнить?") }, placeholder = { Text("Проверить грунт перед поливом") },
            minLines = 2, maxLines = 5)
        PrimaryAction("Сохранить", !busy && text.isNotBlank() && plant in plants, {
            val body = JSONObject().put("text", text.trim())
            if (note == null) body.put("plantId", plant).put("day", day.toString()).put("requestId", requestId)
            onNote(id, body, close)
        })
        if (id != null) {
            Row(Modifier.fillMaxWidth().glass(CircleShape).clickable(enabled = !busy, role = Role.Button) { deleting = true }
                .heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(PlantIcons.Delete, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.error)
                Text("Удалить заметку", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
    if (deleting && id != null) ConfirmAction("Удалить заметку?", text, "Удалить", busy,
        onClose = { deleting = false }, onConfirm = { deleting = false; onNote(id, null, close) })
}
