package ru.plantai.mobile

import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URI
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val FreePlantLimit = 3
private val Russian = Locale.forLanguageTag("ru-RU")
private val FullDate = DateTimeFormatter.ofPattern("EEEE, d MMMM", Russian)
private val ShortDate = DateTimeFormatter.ofPattern("d MMMM", Russian)
private val DateWithYear = DateTimeFormatter.ofPattern("d MMMM yyyy", Russian)
private val ReminderTime = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

private enum class CareKind(val key: String, val title: String, val action: String) {
    Water("water", "Полив", "Полить"),
    Light("light", "Свет", ""),
    Feed("feed", "Подкормка", "Подкормить"),
    Repot("repot", "Пересадка", "Пересадить"),
}

private data class GardenTask(
    val id: String,
    val plantId: String,
    val kind: CareKind,
    val due: LocalDate?,
    val interval: Int,
)

private fun JSONObject.string(key: String): String =
    (opt(key) as? String).orEmpty().trim()

private fun JSONObject.children(key: String): List<JSONObject> {
    val array = optJSONArray(key) ?: return emptyList()
    return List(array.length()) { array.optJSONObject(it) }.filterNotNull()
}

private fun JSONObject.tasks(): List<GardenTask> = children("tasks").mapNotNull { item ->
    val kind = CareKind.entries.firstOrNull { it.key == item.string("type") && it != CareKind.Light }
        ?: return@mapNotNull null
    val id = item.string("id")
    val plantId = item.string("plantId")
    if (id.isEmpty() || plantId.isEmpty()) return@mapNotNull null
    GardenTask(id, plantId, kind, plantDate(item.string("dueDate")), item.optInt("intervalDays"))
}

private fun JSONObject.plants() = children("plants").filter { it.string("id").isNotEmpty() }
private fun JSONObject.species() = children("species").associateBy { it.string("id") }
private fun JSONObject.profile() = optJSONObject("profile") ?: JSONObject()
private fun JSONObject.plan() = optJSONObject("plan") ?: JSONObject()
private fun JSONObject.today() = plantDate(string("today")) ?: LocalDate.now()
private fun plantDate(value: String) = runCatching { LocalDate.parse(value.take(10)) }.getOrNull()
private fun plantName(plant: JSONObject, species: JSONObject?) =
    plant.string("name").ifEmpty { species?.string("name").orEmpty().ifEmpty { "Растение" } }

private fun careText(species: JSONObject?, kind: CareKind): String =
    species?.optJSONObject("care")?.string(kind.key).orEmpty()

private fun dueText(due: LocalDate, today: LocalDate): String = when {
    due.isBefore(today) -> "Просрочено с ${due.format(ShortDate)}"
    due == today -> "Сегодня"
    due == today.plusDays(1) -> "Завтра"
    else -> due.format(ShortDate)
}

private fun taskCount(count: Int): String = "$count " + when {
    count % 100 in 11..14 -> "задач"
    count % 10 == 1 -> "задача"
    count % 10 in 2..4 -> "задачи"
    else -> "задач"
}

private fun dayCount(count: Int): String = "$count " + when {
    count % 100 in 11..14 -> "дней"
    count % 10 == 1 -> "день"
    count % 10 in 2..4 -> "дня"
    else -> "дней"
}

private fun JSONObject.coldSeason(catalog: JSONObject, today: LocalDate): Boolean {
    val city = profile().string("city")
    val months = catalog.children("cities")
        .firstOrNull { it.string("name").equals(city, ignoreCase = true) }
        ?.optJSONArray("coldMonths") ?: return false
    return (0 until months.length()).any { months.optInt(it) == today.monthValue }
}

@Composable
fun GardenScreen(
    state: JSONObject,
    catalog: JSONObject,
    busy: Boolean,
    offline: Boolean,
    onPlant: (String) -> Unit,
    onComplete: (String) -> Unit,
    onSnooze: (String) -> Unit,
    onAdd: () -> Unit,
    onReminders: () -> Unit,
    onPlan: () -> Unit,
    notificationsAllowed: Boolean,
) {
    val plants = state.plants()
    val plantsById = plants.associateBy { it.string("id") }
    val species = catalog.species()
    val today = state.today()
    val tasks = state.tasks().filter { it.plantId in plantsById }
    val dueTasks = tasks.filter { it.due != null && !it.due.isAfter(today) }.sortedBy { it.due }
    val tasksByPlant = tasks.filter { it.due != null }.sortedBy { it.due }.groupBy { it.plantId }
    val hasPlus = state.plan().optBoolean("active")
    val colors = MaterialTheme.colorScheme
    var selectedTaskId by rememberSaveable { mutableStateOf<String?>(null) }

    BoxWithConstraints(Modifier.fillMaxSize().background(colors.background), Alignment.TopCenter) {
        val columns = if (maxWidth < 350.dp || LocalDensity.current.fontScale > 1.35f) 1 else 2
        LazyColumn(
            modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, top = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Muted(today.format(FullDate).replaceFirstChar { it.titlecase(Russian) })
                        Title("Мои растения")
                    }
                    IconAction(Icons.Default.Notifications, "Напоминания", !busy, onClick = onReminders)
                }
            }
            if (offline) {
                item {
                    Banner("Нет соединения. Показаны сохранённые данные.", announce = true)
                }
            }
            if (!notificationsAllowed && state.profile().optBoolean("remindersEnabled")) {
                item { SecondaryAction("Разрешить напоминания", !busy, onReminders) }
            }
            if (state.coldSeason(catalog, today)) {
                item {
                    Banner(
                        "Холодный сезон · ${state.profile().string("city")}",
                        detail = "Сезонные советы доступны в карточках растений.",
                    )
                }
            }
            if (plants.isEmpty()) {
                item { EmptyGarden(!busy, onAdd) }
            } else {
                item {
                    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                        Title("Сегодня", MaterialTheme.typography.headlineSmall)
                        Muted(if (dueTasks.isEmpty()) "На сегодня задач нет" else taskCount(dueTasks.size))
                    }
                }
                items(dueTasks, key = { "task-${it.id}" }) { task ->
                    val plant = plantsById.getValue(task.plantId)
                    TaskCard(
                        task = task,
                        plant = plant,
                        species = species[plant.string("speciesId")],
                        today = today,
                        busy = busy,
                        open = { selectedTaskId = task.id },
                        complete = { onComplete(task.id) },
                    )
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Title("Все растения", MaterialTheme.typography.headlineSmall)
                        if (state.plan().optBoolean("testMode")) TextButton(
                            onClick = onPlan,
                            enabled = !busy,
                            contentPadding = PaddingValues(horizontal = 8.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(if (hasPlus) "PlantAI Плюс" else "${plants.size} из $FreePlantLimit бесплатно")
                        } else Muted("Растений: ${plants.size} из ${if (hasPlus) 100 else FreePlantLimit}")
                    }
                }
                items(plants.chunked(columns), key = { "plants-${it.first().string("id")}" }) { row ->
                    val paired = row.size == 2
                    Row(
                        Modifier.fillMaxWidth().then(if (paired) Modifier.height(IntrinsicSize.Min) else Modifier),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        row.forEach { plant ->
                            val id = plant.string("id")
                            PlantCard(
                                plant = plant,
                                species = species[plant.string("speciesId")],
                                nextTask = tasksByPlant[id]?.firstOrNull(),
                                today = today,
                                enabled = !busy,
                                onClick = { onPlant(id) },
                                modifier = if (paired) Modifier.weight(1f).fillMaxHeight() else Modifier.fillMaxWidth(),
                                wide = columns == 2 && !paired,
                            )
                        }
                    }
                }
                item { PrimaryAction("Добавить растение", !busy, onAdd, Icons.Default.Add) }
            }
        }
    }

    val task = dueTasks.firstOrNull { it.id == selectedTaskId }
    if (task != null) {
        val plant = plantsById.getValue(task.plantId)
        val name = plantName(plant, species[plant.string("speciesId")])
        TaskSheet(
            task, name, plant.string("room"), today, busy,
            onClose = { selectedTaskId = null },
            onComplete = { selectedTaskId = null; onComplete(task.id) },
            onSnooze = { selectedTaskId = null; onSnooze(task.id) },
        )
    }
}

@Composable
private fun EmptyGarden(enabled: Boolean, onAdd: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(top = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(210.dp).background(colors.tertiaryContainer, CircleShape), Alignment.Center) {
            Box(Modifier.size(148.dp).background(colors.background, CircleShape), Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    drawCircle(
                        color = colors.primary,
                        radius = size.minDimension / 2 - 2.dp.toPx(),
                        style = Stroke(
                            width = 2.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())),
                        ),
                    )
                }
                CareMark(null, Modifier.size(68.dp))
            }
        }
        Title("Здесь пока пусто", MaterialTheme.typography.headlineMedium, TextAlign.Center)
        Text(
            "Добавьте первое растение, чтобы получить советы и расписание ухода.",
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        PrimaryAction("Добавить растение", enabled, onAdd, Icons.Default.Add)
        Muted("Бесплатно до $FreePlantLimit растений")
    }
}

@Composable
private fun TaskCard(
    task: GardenTask,
    plant: JSONObject,
    species: JSONObject?,
    today: LocalDate,
    busy: Boolean,
    open: () -> Unit,
    complete: () -> Unit,
) {
    val name = plantName(plant, species)
    val label = "${task.kind.action} «$name»"
    SheetCard(padding = 10) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f).clip(MaterialTheme.shapes.small)
                    .clickable(enabled = !busy, role = Role.Button, onClickLabel = "Открыть задачу", onClick = open)
                    .heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MarkTile(task.kind, 36)
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.titleSmall)
                    Muted(
                        listOfNotNull(
                            plant.string("room").ifEmpty { null },
                            task.due?.takeIf { it.isBefore(today) }?.let { dueText(it, today) },
                        ).joinToString(" · "),
                        small = true,
                    )
                }
            }
            SquareAction("Отложить: $label", !busy, open, filled = false) {
                ClockMark(Modifier.size(22.dp), MaterialTheme.colorScheme.onSurface)
            }
            IconAction(Icons.Default.Check, "Отметить выполненным: $label", !busy, true, complete)
        }
    }
}

@Composable
private fun PlantCard(
    plant: JSONObject,
    species: JSONObject?,
    nextTask: GardenTask?,
    today: LocalDate,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
    wide: Boolean,
) {
    val name = plantName(plant, species)
    val speciesLabel = species?.string("name").orEmpty()
    val subtitle = if (name == speciesLabel) species?.string("latinName").orEmpty() else speciesLabel
    val photo: @Composable (Modifier) -> Unit = { photoModifier ->
        PlantPhoto(plant, species, photoModifier.clip(MaterialTheme.shapes.small))
    }
    val details: @Composable (Modifier) -> Unit = { detailsModifier ->
        Column(detailsModifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            nextTask?.due?.let { due ->
                Tag(
                    "${nextTask.kind.title} · ${dueText(due, today).replaceFirstChar { it.lowercase(Russian) }}",
                    highlighted = !due.isAfter(today),
                )
            }
        }
    }
    SheetCard(
        modifier.clip(MaterialTheme.shapes.large)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Открыть карточку", onClick = onClick),
        padding = 8,
    ) {
        if (wide) {
            Row(
                Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                photo(Modifier.width(100.dp).height(104.dp))
                details(Modifier.weight(1f).padding(vertical = 4.dp))
            }
        } else {
            photo(Modifier.fillMaxWidth().height(120.dp))
            details(Modifier.padding(vertical = 4.dp))
        }
    }
}

@Composable
private fun TaskSheet(
    task: GardenTask,
    name: String,
    room: String,
    today: LocalDate,
    busy: Boolean,
    onClose: () -> Unit,
    onComplete: () -> Unit,
    onSnooze: () -> Unit,
) {
    GardenSheet(onClose) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MarkTile(task.kind, 52, highlighted = true)
            Column(Modifier.weight(1f)) {
                Title("${task.kind.action} «$name»", MaterialTheme.typography.headlineSmall)
                Muted(listOfNotNull(task.due?.let { dueText(it, today) }, room.ifEmpty { null }).joinToString(" · "))
            }
            IconAction(Icons.Default.Close, "Закрыть задачу", onClick = onClose)
        }
        PrimaryAction("Отметить выполненной", !busy, onComplete, Icons.Default.Check)
        SecondaryAction("Отложить на день", !busy, onSnooze)
    }
}

@Composable
fun PlantScreen(
    state: JSONObject,
    catalog: JSONObject,
    plantId: String,
    busy: Boolean,
    onBack: () -> Unit,
    onDiagnose: () -> Unit,
    onQuestions: () -> Unit,
    onInterval: (String, Int) -> Unit,
    onDelete: () -> Unit,
) {
    val plant = state.plants().firstOrNull { it.string("id") == plantId }
    if (plant == null) {
        GardenPage {
            BackAction(onBack)
            Title("Растение не найдено")
        }
        return
    }

    val species = catalog.species()[plant.string("speciesId")]
    val name = plantName(plant, species)
    val today = state.today()
    val cold = state.coldSeason(catalog, today)
    val tasks = state.tasks().filter { it.plantId == plantId }.associateBy { it.kind }
    val colors = MaterialTheme.colorScheme
    var showCare by rememberSaveable(plantId) { mutableStateOf(false) }
    var scheduleKind by rememberSaveable(plantId) { mutableStateOf<String?>(null) }
    var confirmDelete by rememberSaveable(plantId) { mutableStateOf(false) }

    GardenPage(horizontalPadding = 0, topPadding = 0) {
        Box(Modifier.fillMaxWidth().height(216.dp)) {
            PlantPhoto(
                plant, species, Modifier.fillMaxSize(),
                describe = true,
            )
            Box(Modifier.align(Alignment.TopStart).padding(16.dp)) { BackAction(onBack) }
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Title(name)
                Muted(
                    listOf(species?.string("name").orEmpty(), plant.string("room"))
                        .filter { it.isNotEmpty() }.distinct().joinToString(" · "),
                )
                Muted(species?.string("latinName").orEmpty(), small = true)
                plantDate(plant.string("createdAt"))?.let {
                    Muted("Добавлено ${it.format(DateWithYear)}", small = true)
                }
            }
            if (species != null) SecondaryAction("Задать вопрос", !busy, onQuestions)
            val winterTip = species?.optJSONObject("care")?.string("winter").orEmpty()
            if (cold && winterTip.isNotEmpty()) Banner("Уход в холодный сезон", detail = winterTip)

            Title("Уход", MaterialTheme.typography.headlineSmall)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CareKind.entries.forEach { kind ->
                    val task = tasks[kind]
                    val summary = when {
                        task?.due != null && kind == CareKind.Water -> wateringDue(task.due, today)
                        task?.due != null -> dueText(task.due, today)
                        kind == CareKind.Feed && cold -> "Сезонная пауза"
                        else -> careText(species, kind).ifEmpty { "Совет пока недоступен" }
                    }
                    val action: (() -> Unit)? = when {
                        kind == CareKind.Water -> ({ showCare = true })
                        task != null -> ({ scheduleKind = kind.key })
                        else -> null
                    }
                    CareCard(kind, summary, !busy, action)
                }
            }

            if (tasks.isNotEmpty()) {
                SheetCard(padding = 4) {
                    tasks.values.forEach { task ->
                        SettingsRow(
                            label = "Интервал · ${task.kind.title.lowercase(Russian)}",
                            value = task.interval.takeIf { it > 0 }?.let(::dayCount).orEmpty(),
                            icon = Icons.Default.Edit,
                            enabled = !busy,
                            onClick = { scheduleKind = task.kind.key },
                        )
                    }
                }
            }
            PrimaryAction("Диагностика по фото", !busy, onDiagnose, Icons.Default.Search)
            TextButton(
                onClick = { confirmDelete = true },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Icon(Icons.Default.Delete, contentDescription = null, tint = colors.error)
                Text("Удалить растение", Modifier.padding(start = 8.dp), color = colors.error)
            }
        }
    }

    if (showCare) {
        WateringSheet(
            name = name,
            species = species,
            task = tasks[CareKind.Water],
            today = today,
            cold = cold,
            busy = busy,
            onClose = { showCare = false },
            onSchedule = { showCare = false; scheduleKind = CareKind.Water.key },
        )
    }
    val scheduleTask = tasks.values.firstOrNull { it.kind.key == scheduleKind }
    if (scheduleTask != null) {
        ScheduleSheet(
            name, species, scheduleTask, today, cold, busy,
            onClose = { scheduleKind = null },
            onSave = { days -> scheduleKind = null; onInterval(scheduleTask.id, days) },
        )
    }
    if (confirmDelete) {
        ConfirmAction(
            title = "Удалить «$name»?",
            description = "Карточка растения и его задачи по уходу будут удалены.",
            action = "Удалить",
            busy = busy,
            onClose = { confirmDelete = false },
            onConfirm = { confirmDelete = false; onDelete() },
        )
    }
}

private fun wateringDue(due: LocalDate, today: LocalDate): String =
    "Проверка грунта · ${dueText(due, today).replaceFirstChar { it.lowercase(Russian) }}"

@Composable
private fun CareCard(kind: CareKind, summary: String, enabled: Boolean, onClick: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val watering = kind == CareKind.Water
    val actionModifier = if (onClick == null) Modifier else Modifier
        .clip(MaterialTheme.shapes.large)
        .clickable(
            enabled = enabled, role = Role.Button, onClick = onClick,
            onClickLabel = if (watering) "Открыть советы по поливу" else "Настроить расписание",
        )
        .heightIn(min = 48.dp)
    SheetCard(actionModifier, padding = 12, container = if (watering) colors.secondaryContainer else colors.surface) {
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MarkTile(kind, 40, highlighted = watering)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(kind.title, style = MaterialTheme.typography.titleMedium)
                Muted(summary)
            }
            if (onClick != null) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null,
                    modifier = Modifier.size(20.dp), tint = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun WateringInterval(label: String, days: Int) {
    val colors = MaterialTheme.colorScheme
    val value = dayCount(days)
    if (LocalDensity.current.fontScale > 1.35f) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = colors.onSurfaceVariant)
            Text(value)
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(label, Modifier.weight(3f), color = colors.onSurfaceVariant)
            Text(value, Modifier.weight(2f), textAlign = TextAlign.End)
        }
    }
}

@Composable
private fun WateringSheet(
    name: String,
    species: JSONObject?,
    task: GardenTask?,
    today: LocalDate,
    cold: Boolean,
    busy: Boolean,
    onClose: () -> Unit,
    onSchedule: () -> Unit,
) {
    val schedule = species?.optJSONObject("schedule")
    val warmDays = schedule?.optInt("waterDays") ?: 0
    val coldDays = schedule?.optInt("winterWaterDays") ?: 0
    val winterTip = species?.optJSONObject("care")?.string("winter").orEmpty()
    val source = species?.string("source").orEmpty()
    val sourceHost = runCatching { URI(source) }.getOrNull()?.takeIf { it.scheme == "https" }?.host
    val uriHandler = LocalUriHandler.current
    GardenSheet(onClose) {
        SheetTitle("Полив", onClose)
        Text(name, style = MaterialTheme.typography.titleMedium)
        task?.due?.let { Muted(wateringDue(it, today)) }
        SheetCard(container = MaterialTheme.colorScheme.background) {
            Title("Как часто", MaterialTheme.typography.titleLarge)
            task?.interval?.takeIf { it > 0 }?.let { WateringInterval("Текущий интервал", it) }
            if (coldDays > 0) WateringInterval("Холодный сезон", coldDays)
            if (warmDays > 0) WateringInterval("Тёплый сезон", warmDays)
            if (task == null && warmDays <= 0 && coldDays <= 0) {
                Muted("Интервал пока не задан")
            }
            if (cold) Muted(winterTip)
        }
        SheetCard(container = MaterialTheme.colorScheme.background) {
            Title("Как поливать", MaterialTheme.typography.titleLarge)
            Text(careText(species, CareKind.Water).ifEmpty { "Совет для этого вида пока недоступен." })
            if (sourceHost != null) {
                TextButton(
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.small,
                    contentPadding = PaddingValues(vertical = 8.dp),
                    onClick = { runCatching { uriHandler.openUri(source) } },
                ) { Text("Источник · $sourceHost") }
            }
        }
        if (task != null) SecondaryAction("Настроить расписание", !busy, onSchedule)
    }
}

private const val MinIntervalDays = 1
private const val MaxIntervalDays = 3650

@Composable
private fun ScheduleSheet(
    name: String,
    species: JSONObject?,
    task: GardenTask,
    today: LocalDate,
    cold: Boolean,
    busy: Boolean,
    onClose: () -> Unit,
    onSave: (Int) -> Unit,
) {
    val schedule = species?.optJSONObject("schedule")
    val scheduleKey = when (task.kind) {
        CareKind.Water -> if (cold) "winterWaterDays" else "waterDays"
        CareKind.Feed -> if (cold) "winterFeedDays" else "feedDays"
        CareKind.Repot -> "repotDays"
        CareKind.Light -> ""
    }
    val recommended = schedule?.optInt(scheduleKey)?.takeIf { it in MinIntervalDays..MaxIntervalDays }
    var interval by rememberSaveable(task.id, task.interval) { mutableStateOf(task.interval.toString()) }
    val days = interval.toIntOrNull()
    val valid = days != null && days in MinIntervalDays..MaxIntervalDays

    GardenSheet(onClose) {
        SheetTitle("Расписание «$name»", onClose)
        SheetCard(container = MaterialTheme.colorScheme.background) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MarkTile(task.kind, 44)
                Column(Modifier.weight(1f)) {
                    Title(task.kind.title, MaterialTheme.typography.titleMedium)
                    task.due?.let { Muted("Ближайшая задача · ${dueText(it, today).lowercase(Russian)}") }
                }
            }
            OutlinedTextField(
                value = interval,
                onValueChange = { candidate ->
                    if (candidate.length <= MaxIntervalDays.toString().length &&
                        candidate.all { it in '0'..'9' }
                    ) interval = candidate
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Интервал в днях") },
                supportingText = {
                    Text(
                        if (!valid) "Введите число от $MinIntervalDays до $MaxIntervalDays."
                        else "Текущий интервал · ${dayCount(task.interval)}",
                    )
                },
                isError = !valid,
                singleLine = true,
                enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SquareAction(
                    "Уменьшить интервал на день",
                    !busy && valid && days != null && days > MinIntervalDays,
                    { interval = ((days ?: MinIntervalDays) - 1).toString() },
                    filled = false,
                ) { Text("−", style = MaterialTheme.typography.headlineMedium) }
                IconAction(
                    Icons.Default.Add, "Увеличить интервал на день",
                    !busy && valid && days != null && days < MaxIntervalDays,
                    onClick = { interval = ((days ?: MaxIntervalDays) + 1).toString() },
                )
            }
            if (recommended != null) {
                TextButton(
                    onClick = { interval = recommended.toString() },
                    enabled = !busy && recommended != days,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Рекомендованный интервал · ${dayCount(recommended)}") }
            }
            Muted(careText(species, task.kind))
        }
        PrimaryAction("Сохранить", !busy && valid && days != task.interval, { days?.let(onSave) })
    }
}

@Composable
fun ProfileScreen(
    state: JSONObject,
    catalog: JSONObject,
    busy: Boolean,
    onReminders: () -> Unit,
    onPlan: () -> Unit,
    onLogout: () -> Unit,
    onDeleteAccount: () -> Unit,
    onCity: (String, String) -> Unit,
) {
    val profile = state.profile()
    val plan = state.plan()
    val hasPlus = plan.optBoolean("active")
    val email = profile.string("email")
    val city = profile.string("city")
    val timeZone = profile.string("timeZone")
    val total = state.plants().size
    val colors = MaterialTheme.colorScheme
    var chooseCity by rememberSaveable { mutableStateOf(false) }
    var confirmLogout by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var showSources by rememberSaveable { mutableStateOf(false) }
    GardenPage {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                Modifier.size(56.dp).background(colors.tertiaryContainer, CircleShape)
                    .clearAndSetSemantics {},
                Alignment.Center,
            ) {
                Text(
                    email.take(1).uppercase(Russian).ifEmpty { "P" },
                    style = MaterialTheme.typography.headlineSmall,
                    color = colors.onTertiaryContainer,
                )
            }
            Column(Modifier.weight(1f)) {
                Title("Профиль")
                Muted(email)
            }
        }

        SheetCard {
            Title(if (hasPlus) "PlantAI Плюс" else "Бесплатный тариф", MaterialTheme.typography.titleLarge)
            if (hasPlus) {
                Tag("До 100 растений", highlighted = true)
            } else {
                Tag("До $FreePlantLimit растений")
                val used = total.toFloat().coerceIn(0f, FreePlantLimit.toFloat())
                val description = "$total из $FreePlantLimit растений"
                Muted(description)
                Box(
                    Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(colors.surfaceVariant)
                        .semantics {
                            contentDescription = "Лимит растений"
                            stateDescription = description
                            progressBarRangeInfo = ProgressBarRangeInfo(used, 0f..FreePlantLimit.toFloat())
                        },
                ) {
                    Box(
                        Modifier.fillMaxWidth(used / FreePlantLimit).fillMaxHeight()
                            .clip(CircleShape).background(colors.primary),
                    )
                }
            }
            if (plan.optBoolean("testMode")) {
                SecondaryAction(if (hasPlus) "Управлять тестовым тарифом" else "О тестовом Плюсе", !busy, onPlan)
            }
        }

        SheetCard(padding = 0) {
            SettingsRow("Город", city.ifEmpty { "Выбрать" }, Icons.Default.LocationOn, !busy) {
                chooseCity = true
            }
            HorizontalDivider(Modifier.padding(horizontal = 14.dp))
            SettingsRow(
                "Напоминания",
                if (profile.optBoolean("remindersEnabled")) profile.string("reminderTime") else "Выключены",
                Icons.Default.Notifications,
                !busy,
                onReminders,
            )
            if (plan.optBoolean("testMode")) {
                HorizontalDivider(Modifier.padding(horizontal = 14.dp))
                SettingsRow("Тестовый тариф", if (hasPlus) "Плюс" else "Бесплатный", Icons.Default.Star, !busy, onPlan)
            }
            HorizontalDivider(Modifier.padding(horizontal = 14.dp))
            SettingsRow("Источники каталога", "", Icons.Default.Info, true) { showSources = true }
        }
        TextButton(
            onClick = { confirmLogout = true },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text("Выйти", color = colors.error) }
        TextButton(
            onClick = { confirmDelete = true }, enabled = !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text("Удалить аккаунт", color = colors.error) }
    }

    if (chooseCity) {
        GardenSheet({ chooseCity = false }) {
            SheetTitle("Город", { chooseCity = false })
            Muted("Город определяет местное время напоминаний и сезонные советы.")
            val cities = catalog.children("cities")
                .map { it.string("name") to it.string("timeZone") }
                .filter { (name, zone) -> name.isNotEmpty() && zone.isNotEmpty() }
                .sortedWith(compareBy(java.text.Collator.getInstance(Russian)) { it.first })
            if (cities.isEmpty()) Muted("Список городов недоступен.")
            cities.forEach { (name, zone) ->
                val current = name == city && zone == timeZone
                Button(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    enabled = !busy && !current,
                    onClick = { chooseCity = false; onCity(name, zone) },
                ) {
                    Text(if (current) "$name · текущий город" else name)
                }
            }
        }
    }
    if (confirmLogout) {
        ConfirmAction(
            "Выйти из профиля?",
            "Для повторного входа понадобится код из письма.",
            "Выйти",
            busy,
            onClose = { confirmLogout = false },
            onConfirm = { confirmLogout = false; onLogout() },
        )
    }
    if (showSources) SourcesSheet { showSources = false }
    if (confirmDelete) {
        ConfirmAction(
            "Удалить аккаунт?",
            "Все ваши растения, фотографии и задачи будут удалены с сервера. Восстановить их будет невозможно.",
            "Удалить аккаунт", busy,
            onClose = { confirmDelete = false },
            onConfirm = { confirmDelete = false; onDeleteAccount() },
        )
    }
}

@Composable
private fun SourcesSheet(onClose: () -> Unit) {
    val context = LocalContext.current
    var lines by remember(context) { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(context) {
        lines = withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open("SOURCES.md").bufferedReader(Charsets.UTF_8).use { reader ->
                    reader.lineSequence().map(String::trim).filterNot { line ->
                        line.isEmpty() || line.startsWith("# ") || line.startsWith("| Файл |") ||
                            line.startsWith("| Карточка |") || line.startsWith("| ---")
                    }.toList()
                }
            }.getOrDefault(emptyList())
        }
    }
    GardenModal(onClose) {
        val document = lines
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item { SheetTitle("Источники каталога", onClose) }
            when {
                document == null -> item { Muted("Загрузка…") }
                document.isEmpty() -> item { Muted("Документ недоступен.") }
                else -> items(document) { line ->
                    when {
                        line.startsWith("## ") -> Title(line.removePrefix("## "), MaterialTheme.typography.titleLarge)
                        line.startsWith("### ") -> Title(line.removePrefix("### "), MaterialTheme.typography.titleMedium)
                        line.startsWith("|") -> SheetCard(container = MaterialTheme.colorScheme.background, padding = 12) {
                            sourceTableDivider.split(line.trim('|')).forEach { cell ->
                                SourceText(cell.trim().replace("\\|", "|"))
                            }
                        }
                        else -> SourceText(line)
                    }
                }
            }
        }
    }
}

private val sourceTableDivider = Regex("""(?<!\\)\|""")
private val SourceMarkup = Regex("""\[([^\]]+)]\((<[^>]+>|[^)]+)\)|\x60([^\x60]+)\x60""")

@Composable
private fun SourceText(line: String) {
    val linkStyle = TextLinkStyles(
        style = SpanStyle(color = MaterialTheme.colorScheme.secondary, textDecoration = TextDecoration.Underline),
    )
    Text(buildAnnotatedString {
        var offset = 0
        SourceMarkup.findAll(line).forEach { match ->
            append(line.substring(offset, match.range.first))
            val (label, target, code) = match.destructured
            val url = target.removeSurrounding("<", ">")
            if (url.startsWith("https://")) {
                withLink(LinkAnnotation.Url(url, linkStyle)) { append(label) }
            } else {
                append(label.ifEmpty { code })
            }
            offset = match.range.last + 1
        }
        append(line.substring(offset))
    }, style = MaterialTheme.typography.bodyMedium)
}

@Composable
fun ReminderScreen(
    state: JSONObject,
    busy: Boolean,
    notificationsAllowed: Boolean,
    onBack: () -> Unit,
    onSave: (String, Boolean) -> Unit,
) {
    val profile = state.profile()
    val initialTime = runCatching { LocalTime.parse(profile.string("reminderTime")) }
        .getOrDefault(LocalTime.of(9, 0)).format(ReminderTime)
    val initialEnabled = profile.optBoolean("remindersEnabled")
    var time by rememberSaveable(initialTime) { mutableStateOf(initialTime) }
    var enabled by rememberSaveable(initialEnabled) { mutableStateOf(initialEnabled) }
    var pickingTime by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current

    GardenPage {
        BackAction(onBack)
        Title("Напоминания")
        SheetCard(padding = 0) {
            Row(
                modifier = Modifier.fillMaxWidth().toggleable(
                    value = enabled, enabled = !busy, role = Role.Switch, onValueChange = { enabled = it },
                ).heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Присылать напоминания", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Switch(checked = enabled, onCheckedChange = null, enabled = !busy)
            }
            HorizontalDivider(Modifier.padding(horizontal = 14.dp))
            SettingsRow("Время", time, Icons.Default.Edit, !busy && enabled) { pickingTime = true }
        }
        val city = profile.string("city")
        Muted(
            if (city.isEmpty()) "Время указано в часовом поясе вашего города."
            else "Местное время · $city",
        )
        if (enabled) {
            if (!notificationsAllowed) {
                Banner("Android блокирует уведомления", "Разрешите их для PlantAI.")
                SecondaryAction("Настройки Android", !busy, {
                    context.startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName))
                })
            }
            Title("О чём напоминать", MaterialTheme.typography.titleLarge)
            SheetCard {
                listOf(CareKind.Water, CareKind.Feed, CareKind.Repot).forEach { kind ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MarkTile(kind, 36)
                        Text(kind.title, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
        PrimaryAction("Сохранить", !busy, { onSave(time, enabled) })
    }
    if (pickingTime) {
        DisposableEffect(context) {
            val selected = LocalTime.parse(time)
            val dialog = TimePickerDialog(
                context,
                { _, hour, minute -> time = LocalTime.of(hour, minute).format(ReminderTime) },
                selected.hour,
                selected.minute,
                true,
            )
            dialog.setTitle("Время напоминаний")
            dialog.setOnDismissListener { pickingTime = false }
            dialog.show()
            onDispose {
                dialog.setOnDismissListener(null)
                dialog.dismiss()
            }
        }
    }
}

@Composable
fun PlanScreen(
    state: JSONObject,
    busy: Boolean,
    onBack: () -> Unit,
    onStart: () -> Unit,
    onCancel: () -> Unit,
) {
    val plan = state.plan()
    val active = plan.optBoolean("active")
    val autoRenew = plan.optBoolean("autoRenew")
    val end = plantDate(plan.string("periodEnd"))?.format(DateWithYear)
    val colors = MaterialTheme.colorScheme
    var confirmCancel by rememberSaveable { mutableStateOf(false) }

    GardenPage {
        BackAction(onBack)
        if (active) {
            Title("Тестовая подписка")
            SheetCard {
                Title("PlantAI Плюс", MaterialTheme.typography.headlineSmall)
                Tag(if (autoRenew) "Активна · автопродление включено" else "Активна · автопродление выключено", true)
                Muted("Тестовый доступ без списаний.")
                if (end != null) {
                    HorizontalDivider()
                    Muted("Доступ до $end")
                }
            }
            if (autoRenew) {
                SecondaryAction("Отменить автопродление", !busy, { confirmCancel = true })
            } else {
                PrimaryAction("Включить автопродление", !busy, onStart)
            }
        } else {
            SheetCard(container = colors.tertiaryContainer) {
                Icon(Icons.Default.Star, null, Modifier.size(32.dp), tint = colors.onTertiaryContainer)
                Title("PlantAI Плюс")
                Text(
                    "Сейчас у вас ${state.plants().size} из $FreePlantLimit бесплатных растений.",
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            SheetCard {
                PlanBenefit(
                    Icons.Default.Add,
                    "До 100 растений",
                    "Добавляйте растения и получайте расписание ухода для каждого.",
                )
                HorizontalDivider()
                PlanBenefit(Icons.Default.Search, "Диагностика по фото", "Увеличенный дневной лимит анализа.")
            }
            SheetCard {
                Muted("Тестовый тариф подключается бесплатно. Банковская карта не требуется.")
            }
            PrimaryAction("Подключить Плюс", !busy, onStart)
        }
    }

    if (active && autoRenew && confirmCancel) {
        ConfirmAction(
            "Отменить автопродление?",
            if (end == null) "Плюс останется доступен до конца текущего периода."
            else "Плюс останется доступен до $end.",
            "Отменить автопродление",
            busy,
            onClose = { confirmCancel = false },
            onConfirm = { confirmCancel = false; onCancel() },
        )
    }
}

@Composable
private fun PlanBenefit(icon: ImageVector, label: String, detail: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).background(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.shapes.small),
            Alignment.Center,
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            Muted(detail)
        }
    }
}

@Composable
private fun GardenPage(
    horizontalPadding: Int = 20,
    topPadding: Int = 20,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = horizontalPadding.dp, end = horizontalPadding.dp, top = topPadding.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

@Composable
private fun GardenSheet(onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    GardenModal(onClose) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            content = content,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GardenModal(onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f),
        content = content,
    )
}

@Composable
private fun SheetCard(
    modifier: Modifier = Modifier,
    padding: Int = 16,
    container: Color = MaterialTheme.colorScheme.surface,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = container) {
        Column(
            Modifier.padding(padding.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
private fun Title(
    label: String,
    style: TextStyle = MaterialTheme.typography.headlineLarge,
    align: TextAlign? = null,
) {
    Text(label, Modifier.semantics { heading() }, style = style, textAlign = align)
}

@Composable
private fun Muted(label: String, small: Boolean = false) {
    if (label.isNotBlank()) {
        Text(
            label,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = if (small) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun Banner(label: String, detail: String = "", announce: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val modifier = if (announce) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, color = colors.tertiaryContainer) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Info, contentDescription = null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = MaterialTheme.typography.titleSmall)
                if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun Tag(label: String, highlighted: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (highlighted) colors.tertiaryContainer else colors.primaryContainer,
    ) {
        Text(label, Modifier.padding(horizontal = 9.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun PrimaryAction(label: String, enabled: Boolean, onClick: () -> Unit, icon: ImageVector? = null) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        shape = MaterialTheme.shapes.medium,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.padding(end = 8.dp))
        Text(label, textAlign = TextAlign.Center)
    }
}

@Composable
private fun SecondaryAction(label: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        shape = MaterialTheme.shapes.medium,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(label, textAlign = TextAlign.Center)
    }
}

@Composable
private fun SquareAction(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    filled: Boolean,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.size(48.dp).semantics {
            role = Role.Button
            contentDescription = label
        },
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        color = if (filled && enabled) colors.primary else colors.surfaceVariant,
        contentColor = if (filled && enabled) colors.onPrimary else colors.onSurface,
    ) {
        Box(Modifier.clearAndSetSemantics {}, Alignment.Center) { content() }
    }
}

@Composable
private fun IconAction(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    filled: Boolean = false,
    onClick: () -> Unit,
) {
    SquareAction(label, enabled, onClick, filled) { Icon(icon, contentDescription = null) }
}

@Composable
private fun BackAction(onBack: () -> Unit) {
    IconAction(Icons.AutoMirrored.Filled.ArrowBack, "Назад", onClick = onBack)
}

@Composable
private fun SheetTitle(label: String, onClose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) { Title(label, MaterialTheme.typography.headlineMedium) }
        IconAction(Icons.Default.Close, "Закрыть", onClick = onClose)
    }
}

@Composable
private fun SettingsRow(label: String, value: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(34.dp).background(colors.primaryContainer, MaterialTheme.shapes.extraSmall), Alignment.Center) {
            Icon(icon, contentDescription = null, Modifier.size(20.dp), tint = colors.onPrimaryContainer)
        }
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            Muted(value)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = colors.onSurfaceVariant)
    }
}

@Composable
private fun ConfirmAction(
    title: String,
    description: String,
    action: String,
    busy: Boolean,
    onClose: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Title(title, MaterialTheme.typography.headlineMedium) },
        text = { Text(description) },
        dismissButton = {
            TextButton(onClose, Modifier.heightIn(min = 48.dp)) { Text("Назад") }
        },
        confirmButton = {
            TextButton(onConfirm, Modifier.heightIn(min = 48.dp), enabled = !busy) {
                Text(action, color = MaterialTheme.colorScheme.error)
            }
        },
    )
}

private data class GardenPhoto(val bitmap: Bitmap, val personal: Boolean)

@Composable
private fun PlantPhoto(
    plant: JSONObject,
    species: JSONObject?,
    modifier: Modifier,
    describe: Boolean = false,
) {
    val context = LocalContext.current
    val personalPhoto = plant.string("photoBase64")
    val asset = species?.string("photo").orEmpty().removePrefix("./").removePrefix("/")
    var photo by remember(context, personalPhoto, asset) { mutableStateOf<GardenPhoto?>(null) }
    LaunchedEffect(context, personalPhoto, asset) {
        photo = withContext(Dispatchers.IO) {
            readPlantPhoto(context, personalPhoto, asset)
        }
    }
    Box(modifier.background(MaterialTheme.colorScheme.secondaryContainer), Alignment.Center) {
        val loaded = photo
        if (loaded == null) {
            CareMark(null, Modifier.size(54.dp))
        } else {
            val alt = when {
                !describe -> null
                loaded.personal -> "Фото растения «${plantName(plant, species)}»"
                else -> "Каталожное фото · ${plantName(JSONObject(), species)}"
            }
            Image(loaded.bitmap.asImageBitmap(), alt, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

private fun readPlantPhoto(context: Context, personalPhoto: String, asset: String): GardenPhoto? {
    if (personalPhoto.isNotEmpty()) {
        val own = runCatching {
            val bytes = Base64.decode(personalPhoto.substringAfter("base64,"), Base64.DEFAULT)
            decodePhoto { options -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }
        }.getOrNull()
        if (own != null) return GardenPhoto(own, personal = true)
    }
    if (asset.isEmpty() || ".." in asset.split('/') || ':' in asset || '\\' in asset) return null
    return runCatching {
        decodePhoto { options -> context.assets.open(asset).use { BitmapFactory.decodeStream(it, null, options) } }
            ?.let { GardenPhoto(it, personal = false) }
    }.getOrNull()
}

private fun decodePhoto(decode: (BitmapFactory.Options) -> Bitmap?): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    decode(options)
    if (options.outWidth <= 0 || options.outHeight <= 0) return null
    var sample = 1
    val maxDimension = maxOf(options.outWidth, options.outHeight)
    while (maxDimension / sample > 1024) sample *= 2
    options.inSampleSize = sample
    options.inJustDecodeBounds = false
    return decode(options)
}

@Composable
private fun MarkTile(kind: CareKind, size: Int, highlighted: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(size.dp).background(
            if (highlighted) colors.tertiaryContainer else colors.primaryContainer,
            MaterialTheme.shapes.small,
        ),
        Alignment.Center,
    ) {
        CareMark(kind, Modifier.size(22.dp), colors.onPrimaryContainer)
    }
}

@Composable
private fun CareMark(kind: CareKind?, modifier: Modifier, tint: Color = MaterialTheme.colorScheme.primary) {
    Canvas(modifier) {
        val stroke = Stroke(width = 1.7f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
            val path = Path()
            when (kind) {
                CareKind.Water -> {
                    path.moveTo(12f, 3f)
                    path.cubicTo(14f, 6f, 18f, 10f, 18f, 14f)
                    path.cubicTo(18f, 22f, 6f, 22f, 6f, 14f)
                    path.cubicTo(6f, 10f, 10f, 6f, 12f, 3f)
                    path.close()
                }
                CareKind.Light -> {
                    drawCircle(tint, 4f, Offset(12f, 12f), style = stroke)
                    repeat(8) { ray ->
                        val angle = ray * Math.PI / 4
                        val x = kotlin.math.cos(angle).toFloat()
                        val y = kotlin.math.sin(angle).toFloat()
                        drawLine(tint, Offset(12f + x * 7f, 12f + y * 7f),
                            Offset(12f + x * 10f, 12f + y * 10f), 1.7f, StrokeCap.Round)
                    }
                }
                CareKind.Repot -> {
                    path.moveTo(5f, 9f)
                    path.lineTo(19f, 9f)
                    path.lineTo(17f, 20f)
                    path.lineTo(7f, 20f)
                    path.close()
                    path.moveTo(4f, 9f)
                    path.lineTo(4f, 5f)
                    path.lineTo(20f, 5f)
                    path.lineTo(20f, 9f)
                    path.close()
                }
                CareKind.Feed, null -> {
                    path.moveTo(12f, 21f)
                    path.lineTo(12f, 11f)
                    path.cubicTo(12f, 6f, 16f, 4f, 21f, 4f)
                    path.cubicTo(21f, 9f, 17f, 12f, 12f, 12f)
                    path.moveTo(12f, 16f)
                    path.cubicTo(12f, 11f, 8f, 8f, 3f, 8f)
                    path.cubicTo(3f, 13f, 7f, 16f, 12f, 16f)
                }
            }
            drawPath(path, tint, style = stroke)
        }
    }
}

@Composable
private fun ClockMark(modifier: Modifier, tint: Color) {
    Canvas(modifier) {
        val width = 1.8.dp.toPx()
        drawCircle(tint, size.minDimension * 0.38f, style = Stroke(width))
        drawLine(tint, Offset(center.x, size.height * 0.28f), center, width, StrokeCap.Round)
        drawLine(tint, center, Offset(size.width * 0.66f, size.height * 0.59f), width, StrokeCap.Round)
    }
}
