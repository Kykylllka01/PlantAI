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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material3.IconButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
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
internal val Russian = Locale.forLanguageTag("ru-RU")
internal val ShortDate = DateTimeFormatter.ofPattern("d MMMM", Russian)
private val DateWithYear = DateTimeFormatter.ofPattern("d MMMM yyyy", Russian)
private val ReminderTime = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

internal enum class CareKind(val key: String, val title: String, val action: String) {
    Water("water", "Полив", "Полить"),
    Light("light", "Свет", ""),
    Feed("feed", "Подкормка", "Подкормить"),
    Repot("repot", "Пересадка", "Пересадить"),
}

internal data class GardenTask(
    val id: String,
    val plantId: String,
    val kind: CareKind,
    val due: LocalDate?,
    val interval: Int,
    val recommended: Int?,
    val suggestion: Int?,
    val canReportDry: Boolean,
    val lastMoisture: String,
)

internal fun JSONObject.string(key: String): String =
    (opt(key) as? String).orEmpty().trim()

private fun JSONObject.children(key: String): List<JSONObject> {
    val array = optJSONArray(key) ?: return emptyList()
    return List(array.length()) { array.optJSONObject(it) }.filterNotNull()
}

internal fun JSONObject.tasks(): List<GardenTask> = children("tasks").mapNotNull { item ->
    val kind = CareKind.entries.firstOrNull { it.key == item.string("type") && it != CareKind.Light }
        ?: return@mapNotNull null
    val id = item.string("id")
    val plantId = item.string("plantId")
    if (id.isEmpty() || plantId.isEmpty()) return@mapNotNull null
    GardenTask(id, plantId, kind, plantDate(item.string("dueDate")), item.optInt("intervalDays"),
        item.optInt("recommendedDays").takeIf { it > 0 },
        item.optInt("suggestedIntervalDays").takeIf { kind == CareKind.Water && it in 1..3650 },
        item.optBoolean("canReportDry"), item.string("lastMoisture"))
}

internal fun JSONObject.plants() = children("plants").filter { it.string("id").isNotEmpty() }
internal fun JSONObject.species() = children("species").associateBy { it.string("id") }
private fun JSONObject.profile() = optJSONObject("profile") ?: JSONObject()
private fun JSONObject.plan() = optJSONObject("plan") ?: JSONObject()
internal fun JSONObject.today() = plantDate(string("today")) ?: LocalDate.now()
private fun plantDate(value: String) = runCatching { LocalDate.parse(value.take(10)) }.getOrNull()
internal fun plantName(plant: JSONObject, species: JSONObject?) =
    plant.string("name").ifEmpty { species?.string("name").orEmpty().ifEmpty { "Растение" } }

private fun careText(species: JSONObject?, kind: CareKind): String =
    species?.optJSONObject("care")?.string(kind.key).orEmpty()

internal fun dueText(due: LocalDate, today: LocalDate): String = when {
    due.isBefore(today) -> "Просрочено с ${due.format(ShortDate)}"
    due == today -> "Сегодня"
    due == today.plusDays(1) -> "Завтра"
    due.year != today.year -> due.format(DateWithYear)
    else -> due.format(ShortDate)
}

internal fun taskCount(count: Int): String = "$count " + when {
    count % 100 in 11..14 -> "задач"
    count % 10 == 1 -> "задача"
    count % 10 in 2..4 -> "задачи"
    else -> "задач"
}

internal fun dayCount(count: Int): String = "$count " + when {
    count % 100 in 11..14 -> "дней"
    count % 10 == 1 -> "день"
    count % 10 in 2..4 -> "дня"
    else -> "дней"
}

@Composable
internal fun TaskCard(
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
    val future = task.due != null && task.due > today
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
                Botanical(plant.string("speciesId"), Modifier.size(51.dp))
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.titleMedium)
                    task.due?.let { Muted(dueText(it, today), small = true) }
                }
            }
            SquareAction("Отложить: $label", !busy, open, filled = false) {
                ClockMark(Modifier.size(22.dp), MaterialTheme.colorScheme.onSurface)
            }
            IconAction(PlantIcons.Check, "Отметить выполненным: $label", !busy, true,
                if (future) open else complete)
        }
    }
}

@Composable
internal fun TaskSheet(
    task: GardenTask,
    name: String,
    today: LocalDate,
    busy: Boolean,
    onClose: () -> Unit,
    onComplete: () -> Unit,
    onSnooze: () -> Unit,
    onDry: () -> Unit,
) {
    var confirmDry by remember(task.id) { mutableStateOf(false) }
    GardenSheet(onClose) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MarkTile(task.kind, 52, highlighted = true)
            Column(Modifier.weight(1f)) {
                Title(if (task.kind == CareKind.Water) name else "${task.kind.action} «$name»", MaterialTheme.typography.headlineSmall)
                task.due?.let { Muted(dueText(it, today)) }
            }
            IconAction(PlantIcons.Close, "Закрыть задачу", onClick = onClose)
        }
        val future = task.due != null && task.due > today
        if (confirmDry && task.canReportDry) {
            Title("Уже полили растение?", MaterialTheme.typography.titleLarge)
            Muted("Запишем полив на сегодня и отметим, что грунт высох раньше срока. Если ещё не поливали, вернитесь к задаче.")
            PrimaryAction("Да, полив выполнен", !busy, onDry, PlantIcons.Check)
            SecondaryAction("Назад", !busy, { confirmDry = false })
        } else {
            val water = task.kind == CareKind.Water
            if (water && future && task.canReportDry) {
                val repeat = task.lastMoisture == "dry"
                Title("Проверка грунта", MaterialTheme.typography.titleLarge)
                Muted("Если грунт уже просох и вы полили растение, отметьте ранний полив.")
                PrimaryAction("Грунт высох раньше", !busy, { confirmDry = true })
                Muted(if (repeat) "Уже есть одна такая отметка. После второй предложим изменить интервал."
                    else "После двух таких отметок в разные дни предложим изменить интервал.", small = true)
                SecondaryAction("Просто отметить полив", !busy, onComplete, PlantIcons.Check)
            } else {
                if (future) Muted("Если выполнить задачу раньше, следующий срок рассчитается от сегодняшнего дня.")
                PrimaryAction(if (future) "Выполнено сегодня" else "Отметить выполненной", !busy, onComplete, PlantIcons.Check)
            }
            SecondaryAction("Отложить на день", !busy, onSnooze)
        }
    }
}

@Composable
fun PlantScreen(
    state: JSONObject,
    catalog: JSONObject,
    plantId: String,
    busy: Boolean,
    care: Boolean,
    onCare: () -> Unit,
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
    val tasks = state.tasks().filter { it.plantId == plantId }.associateBy { it.kind }
    val colors = MaterialTheme.colorScheme
    var showCare by rememberSaveable(plantId) { mutableStateOf(false) }
    var scheduleKind by rememberSaveable(plantId) { mutableStateOf<String?>(null) }
    var confirmDelete by rememberSaveable(plantId) { mutableStateOf(false) }

    key(care, plantId) {
        GardenPage(topPadding = 12) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BackAction(onBack)
                Column(Modifier.weight(1f).padding(horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Title(if (care) "Уход" else name, MaterialTheme.typography.headlineMedium, TextAlign.Center)
                    val subtitle = if (care) name else if (name == species?.string("name"))
                        species.string("latinName") else species?.string("name").orEmpty()
                    if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center, color = colors.onSurfaceVariant)
                }
                if (care) Box(Modifier.size(48.dp)) else IconAction(PlantIcons.Delete, "Удалить растение", !busy) { confirmDelete = true }
            }
            if (!care) {
                SheetCard(padding = 14) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        MarkTile(CareKind.Light, 44, highlighted = true)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text("Освещение", style = MaterialTheme.typography.titleMedium)
                            Muted(careText(species, CareKind.Light).ifEmpty { "Нет данных об освещении" })
                        }
                    }
                }
                Showpiece(plant.string("speciesId"), Modifier.fillMaxWidth().aspectRatio(1.20f), name)
                if (plant.string("photoBase64").isNotEmpty()) {
                    var expanded by rememberSaveable(plantId) { mutableStateOf(false) }
                    Box(Modifier.fillMaxWidth(), Alignment.Center) {
                        Row(Modifier.glass(CircleShape)
                            .clickable(role = Role.Button) { expanded = !expanded }
                            .heightIn(min = 48.dp).padding(horizontal = 18.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(PlantIcons.Photo, null, Modifier.size(21.dp), tint = colors.primary)
                            Text(if (expanded) "Скрыть фото" else "Моё фото", style = MaterialTheme.typography.labelLarge)
                            Icon(if (expanded) PlantIcons.Up else PlantIcons.Down, null,
                                Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                        }
                    }
                    if (expanded) PlantPhoto(plant, species, Modifier.fillMaxWidth().aspectRatio(1.34f)
                        .clip(MaterialTheme.shapes.extraLarge), describe = true)
                }
                val water = tasks[CareKind.Water]?.due
                Surface(onClick = onCare, modifier = Modifier.fillMaxWidth().sapphire(), color = Color.Transparent, contentColor = Color.White, shape = CircleShape) {
                    Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        CareMark(CareKind.Water, Modifier.size(26.dp), colors.onPrimary)
                        Column(Modifier.weight(1f)) {
                            Text("Уход", style = MaterialTheme.typography.titleLarge)
                            Text(water?.let { wateringDue(it, today) } ?: "Советы и расписание",
                                style = MaterialTheme.typography.bodyMedium, color = Color.White)
                        }
                        Icon(PlantIcons.Next, null)
                    }
                }
                SheetCard(padding = 4) {
                    SettingsRow("Здоровье", "Диагностика по фото и симптомы", PlantIcons.Heart, !busy, onClick = onDiagnose)
                    if (species != null) {
                        HorizontalDivider(Modifier.padding(horizontal = 14.dp))
                        SettingsRow("Задать вопрос", "", PlantIcons.Chat, !busy, onClick = onQuestions)
                    }
                }
            } else {
                CareKind.entries.forEach { kind ->
                    val task = tasks[kind]
                    val summary = when {
                        task?.due != null && kind == CareKind.Water -> wateringDue(task.due, today)
                        task?.due != null -> dueText(task.due, today) + ", интервал " + dayCount(task.interval)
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
        }
    }

    if (showCare) {
        WateringSheet(
            name = name,
            species = species,
            task = tasks[CareKind.Water],
            today = today,
            busy = busy,
            onClose = { showCare = false },
            onSchedule = { showCare = false; scheduleKind = CareKind.Water.key },
        )
    }
    val scheduleTask = tasks.values.firstOrNull { it.kind.key == scheduleKind }
    if (scheduleTask != null) {
        ScheduleSheet(
            name, species, scheduleTask, today, busy,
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
    if (due < today) "Пора проверить грунт" else "Проверить грунт ${dueText(due, today).replaceFirstChar { it.lowercase(Russian) }}"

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
    SheetCard(actionModifier, padding = 16, container = if (watering) colors.secondaryContainer else colors.surface) {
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
                    PlantIcons.Next, contentDescription = null,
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
    busy: Boolean,
    onClose: () -> Unit,
    onSchedule: () -> Unit,
) {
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
            if (task == null) Muted("Интервал пока не задан")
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
                ) { Text("Источник — $sourceHost") }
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
    busy: Boolean,
    onClose: () -> Unit,
    onSave: (Int) -> Unit,
) {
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
                    task.due?.let { Muted("Ближайшая задача — ${dueText(it, today).lowercase(Russian)}") }
                }
            }
            GlassField(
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
                        else "Текущий интервал — ${dayCount(task.interval)}",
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
                    !busy && valid && days > MinIntervalDays,
                    { interval = ((days ?: MinIntervalDays) - 1).toString() },
                    filled = false,
                ) { Text("−", style = MaterialTheme.typography.headlineMedium) }
                IconAction(
                    PlantIcons.Add, "Увеличить интервал на день",
                    !busy && valid && days < MaxIntervalDays,
                    onClick = { interval = ((days ?: MaxIntervalDays) + 1).toString() },
                )
            }
            if (task.recommended != null) {
                TextButton(onClick = { interval = task.recommended.toString() }, enabled = !busy && task.recommended != days) {
                    Text("Рекомендованный интервал — ${dayCount(task.recommended)}")
                }
            }
            Muted(careText(species, task.kind))
        }
        PrimaryAction("Сохранить", !busy && valid && days != task.interval, { days?.let(onSave) })
    }
}

@Composable
fun ProfileScreen(
    state: JSONObject,
    busy: Boolean,
    onReminders: () -> Unit,
    onPlan: () -> Unit,
    onLogout: () -> Unit,
    requestDeletionCode: suspend () -> String,
    onDeleteAccount: suspend (String) -> Unit,
) {
    val profile = state.profile()
    val plan = state.plan()
    val hasPlus = plan.optBoolean("active")
    val email = profile.string("email")
    val total = state.plants().size
    val colors = MaterialTheme.colorScheme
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
                Modifier.size(56.dp).sapphire()
                    .clearAndSetSemantics {},
                Alignment.Center,
            ) {
                Text(
                    email.take(1).uppercase(Russian).ifEmpty { "P" },
                    style = MaterialTheme.typography.headlineSmall,
                    color = Color.White,
                )
            }
            Column(Modifier.weight(1f)) {
                Title("Профиль")
                Muted(email)
            }
        }

        SheetCard {
            if (hasPlus) {
                PlusHeading("До 100 растений")
            } else {
                Title("Бесплатный тариф", MaterialTheme.typography.titleLarge)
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
                SecondaryAction(if (hasPlus) "Управлять подпиской" else "О PlantAI Плюс", !busy, onPlan)
            }
        }

        SheetCard(padding = 0) {
            SettingsRow(
                "Напоминания",
                if (profile.optBoolean("remindersEnabled")) profile.string("reminderTime") else "Выключены",
                PlantIcons.Bell,
                !busy,
                onClick = onReminders,
            )
            HorizontalDivider(Modifier.padding(horizontal = 14.dp))
            SettingsRow("Источники каталога", "", PlantIcons.Info, true) { showSources = true }
        }
        SheetCard(padding = 0) {
            SettingsRow("Выйти", "", PlantIcons.Exit, !busy) { confirmLogout = true }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            SettingsRow("Удалить аккаунт", "", PlantIcons.Delete, !busy, destructive = true) { confirmDelete = true }
        }
    }

    if (confirmLogout) {
        ConfirmAction(
            "Выйти из профиля?",
            "Копия сада будет удалена с устройства. Без сети завершим сеанс на сервере при следующем подключении в приложении.",
            "Выйти",
            busy,
            onClose = { confirmLogout = false },
            onConfirm = { confirmLogout = false; onLogout() },
        )
    }
    if (showSources) SourcesSheet { showSources = false }
    if (confirmDelete) {
        DeleteAccountSheet(email, requestDeletionCode, onDeleteAccount) { confirmDelete = false }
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
    onSave: (String, Boolean, List<String>) -> Unit,
) {
    val profile = state.profile()
    val initialTime = runCatching { LocalTime.parse(profile.string("reminderTime")) }
        .getOrDefault(LocalTime.of(9, 0)).format(ReminderTime)
    val initialEnabled = profile.optBoolean("remindersEnabled")
    var time by rememberSaveable(initialTime) { mutableStateOf(initialTime) }
    var enabled by rememberSaveable(initialEnabled) { mutableStateOf(initialEnabled) }
    val initialTypes = profile.selectedReminders()
    var types by rememberSaveable(initialTypes) { mutableStateOf<List<String>>(initialTypes) }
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
                GlassSwitch(enabled)
            }
            HorizontalDivider(Modifier.padding(horizontal = 14.dp))
            SettingsRow("Время", time, PlantIcons.Edit, !busy && enabled) { pickingTime = true }
        }
        if (enabled) {
            if (!notificationsAllowed) {
                Banner("Android блокирует уведомления", "Разрешите их для PlantAI.")
                SecondaryAction("Настройки Android", !busy, {
                    context.startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName))
                })
            }
            Title("О чём напоминать", MaterialTheme.typography.titleLarge)
            SheetCard(padding = 0) {
                listOf(CareKind.Water, CareKind.Feed, CareKind.Repot).forEachIndexed { index, kind ->
                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    val selected = kind.key in types
                    Row(Modifier.fillMaxWidth().toggleable(selected, enabled = !busy, role = Role.Switch) { checked ->
                        types = if (checked) types + kind.key else types - kind.key
                    }.heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        MarkTile(kind, 36)
                        Text(kind.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        GlassSwitch(selected)
                    }
                }
            }
            if (types.isEmpty()) Muted("Выберите хотя бы один вид ухода или отключите напоминания.")
        }
        PrimaryAction("Сохранить", !busy && (!enabled || types.isNotEmpty()), {
            onSave(time, enabled, types.ifEmpty { initialTypes })
        })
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
                PlusHeading(if (autoRenew) "Активна, автопродление включено" else "Активна, автопродление выключено")
                HorizontalDivider()
                if (end != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(PlantIcons.Calendar, null, Modifier.size(20.dp), tint = colors.primary)
                        Text("Доступ до $end", style = MaterialTheme.typography.titleMedium)
                    }
                }
                Muted("Тестовый доступ без списаний.")
            }
            if (autoRenew) {
                SecondaryAction("Отменить автопродление", !busy, { confirmCancel = true })
            } else {
                PrimaryAction("Включить автопродление", !busy, onStart)
            }
        } else {
            SheetCard {
                PlusHeading("До 100 растений")
                Text(
                    "Сейчас у вас ${state.plants().size} из $FreePlantLimit бесплатных растений.",
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            SheetCard {
                PlanBenefit(
                    PlantIcons.Add,
                    "До 100 растений",
                    "Добавляйте растения и получайте расписание ухода для каждого.",
                )
                HorizontalDivider()
                PlanBenefit(PlantIcons.Search, "Диагностика по фото", "Увеличенный дневной лимит анализа.")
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
internal fun GardenPage(
    horizontalPadding: Int = 20,
    topPadding: Int = 20,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(
        Modifier.fillMaxSize(),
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
internal fun GardenSheet(onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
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
        containerColor = Color(0xFFF2F7FF),
        scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f),
        content = content,
    )
}

@Composable
internal fun SheetCard(
    modifier: Modifier = Modifier,
    padding: Int = 16,
    container: Color = MaterialTheme.colorScheme.surface,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier.fillMaxWidth().glass(MaterialTheme.shapes.large, container), shape = MaterialTheme.shapes.large, color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(
            Modifier.padding(padding.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
internal fun Title(
    label: String,
    style: TextStyle = MaterialTheme.typography.headlineLarge,
    align: TextAlign? = null,
) {
    Text(label, Modifier.semantics { heading() }, style = style, textAlign = align)
}

@Composable
internal fun Muted(label: String, small: Boolean = false) {
    if (label.isNotBlank()) {
        Text(
            label,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = if (small) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
internal fun Banner(label: String, detail: String = "", announce: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val modifier = if (announce) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, color = colors.tertiaryContainer) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(PlantIcons.Info, contentDescription = null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = MaterialTheme.typography.titleSmall)
                if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun PlusHeading(detail: String) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(48.dp).sapphire(), Alignment.Center) {
            Icon(PlantIcons.Plus, null, Modifier.size(26.dp), tint = Color.White)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Title("PlantAI Плюс", MaterialTheme.typography.headlineSmall)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = colors.onPrimaryContainer)
        }
    }
}

@Composable
internal fun PrimaryAction(label: String, enabled: Boolean, onClick: () -> Unit, icon: ImageVector? = null) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).sapphire(enabled),
        shape = CircleShape,
        colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor=Color.Transparent),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.padding(end = 8.dp))
        Text(label, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun SecondaryAction(label: String, enabled: Boolean, onClick: () -> Unit, icon: ImageVector? = null) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).glass(CircleShape),
        shape = CircleShape,
        border = null,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.padding(end = 8.dp))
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
        modifier = Modifier.size(48.dp).then(if (filled && enabled) Modifier.sapphire() else Modifier.glass(CircleShape)).semantics {
            role = Role.Button
            contentDescription = label
        },
        enabled = enabled,
        shape = CircleShape,
        color = Color.Transparent,
        contentColor = if (filled && enabled) colors.onPrimary else colors.onSurface,
    ) {
        Box(Modifier.clearAndSetSemantics {}, Alignment.Center) { content() }
    }
}

@Composable
internal fun IconAction(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    filled: Boolean = false,
    onClick: () -> Unit,
) {
    SquareAction(label, enabled, onClick, filled) { Icon(icon, contentDescription = null) }
}

@Composable
internal fun BackAction(onBack: () -> Unit) {
    IconAction(PlantIcons.Back, "Назад", onClick = onBack)
}

@Composable
internal fun SheetTitle(label: String, onClose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) { Title(label, MaterialTheme.typography.headlineMedium) }
        IconAction(PlantIcons.Close, "Закрыть", onClick = onClose)
    }
}

@Composable
private fun SettingsRow(label: String, value: String, icon: ImageVector, enabled: Boolean, destructive: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp).background(
            if (destructive) colors.error.copy(alpha = .09f) else colors.primaryContainer, CircleShape), Alignment.Center) {
            Icon(icon, contentDescription = null, Modifier.size(20.dp),
                tint = if (destructive) colors.error else colors.primary)
        }
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleMedium,
                color = if (destructive) colors.error else colors.onSurface)
            Muted(value)
        }
        Icon(PlantIcons.Next, contentDescription = null, tint = colors.onSurfaceVariant)
    }
}

@Composable
internal fun ConfirmAction(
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
internal fun PlantPhoto(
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
                else -> "Каталожное фото — ${plantName(JSONObject(), species)}"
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
    val accent = colors.primary
    Box(Modifier.size(size.dp).background(accent.copy(alpha = if (highlighted) .13f else .08f), CircleShape),
        Alignment.Center) {
        CareMark(kind, Modifier.size(if (size >= 48) 28.dp else 22.dp), accent)
    }
}

@Composable
internal fun CareMark(kind: CareKind?, modifier: Modifier, tint: Color = MaterialTheme.colorScheme.primary) {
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
