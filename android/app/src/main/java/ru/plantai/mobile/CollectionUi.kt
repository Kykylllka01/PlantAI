package ru.plantai.mobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.LocalDate

@Composable
internal fun GardenScreen(
    state: JSONObject, catalog: JSONObject, busy: Boolean, offline: Boolean,
    onPlant: (String) -> Unit, onAdd: () -> Unit, onReminders: () -> Unit, onCalendar: () -> Unit,
) {
    val plants = remember(state) { state.plants() }
    val species = remember(catalog) { catalog.species() }
    val today = state.today()
    val tasks = remember(state) { state.tasks().filter { it.due != null }.sortedBy { it.due } }
    val next = remember(tasks) { tasks.groupBy { it.plantId } }
    val count = tasks.count { it.due!! <= today } +
        state.objects("notes").count { it.string("day") == today.toString() && !it.optBoolean("done") }
    val completed = state.objects("completed").count { it.string("day") == today.toString() } +
        state.objects("notes").count { it.string("day") == today.toString() && it.optBoolean("done") }
    val colors = MaterialTheme.colorScheme
    val scale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxSize(), Alignment.TopCenter) {
        val columns = if (scale > 1.4f || maxWidth < 312.dp || plants.size == 1) 1 else 2
        val width = minOf(maxWidth,620.dp)
        val height = if (columns == 1) minOf(280.dp,width * .72f)
            else ((maxHeight - 343.dp) / 2).coerceIn(width*.35f, width*.49f)
        LazyColumn(Modifier.widthIn(max = 620.dp).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 13.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Title("Мои растения") }
                    IconAction(PlantIcons.Bell, "Напоминания", onClick = onReminders)
                }
            }
            if (offline) item { Banner("Нет соединения. Показаны сохранённые данные.", announce = true) }
            if (plants.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().aspectRatio(1.34f), Alignment.BottomCenter) {
                        DisplayShelf()
                        Row(Modifier.fillMaxSize().padding(bottom=14.dp), verticalAlignment=Alignment.Bottom) {
                            PottedPlant("ficus-elastica", Modifier.weight(1f).fillMaxHeight(.7f))
                            PottedPlant("monstera-deliciosa", Modifier.weight(1.49f).fillMaxHeight())
                            PottedPlant("echeveria-elegans", Modifier.weight(.9f).fillMaxHeight(.52f))
                        }
                    }
                }
                item {
                    SheetCard {
                        Title("Первое растение", MaterialTheme.typography.headlineMedium)
                        Muted("Сделайте фото или выберите вид из каталога. Здесь появятся ваши растения и ближайшие задачи.")
                        PrimaryAction("Добавить растение", !busy, onAdd, PlantIcons.Add)
                    }
                }
            } else {
                item {
                    Row(Modifier.fillMaxWidth().glass(CircleShape).clickable(role=Role.Button, onClick=onCalendar)
                        .padding(horizontal=16.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(36.dp),Alignment.Center) {
                            CircularProgressIndicator(progress={ if (count==0) 1f else completed.toFloat() / (completed+count) },
                                modifier=Modifier.fillMaxSize(),trackColor=Color(0xFFA8CAF6),strokeWidth=4.dp)
                            Icon(PlantIcons.Check,null,Modifier.size(21.dp), tint=colors.primary)
                        }
                        Text(if (count>0) "Сегодня "+taskCount(count) else "На сегодня задач нет",
                            Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                        Icon(PlantIcons.Next,null)
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End) {
                        Button(onClick=onAdd,enabled=!busy,shape=CircleShape,
                            colors=ButtonDefaults.buttonColors(containerColor=Color.Transparent),
                            modifier=Modifier.heightIn(min=48.dp).sapphire(!busy),contentPadding=PaddingValues(16.dp,9.dp)) {
                            Icon(PlantIcons.Add,null)
                            Text("Добавить растение",Modifier.padding(start=5.dp),textAlign=TextAlign.Center)
                        }
                    }
                }
                items(plants.chunked(columns), key={it.first().string("id")}) { row ->
                    Box(Modifier.fillMaxWidth()) {
                        DisplayShelf(Modifier.padding(top=height-8.dp))
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            row.forEach { plant ->
                                val id=plant.string("id")
                                val kind=plant.string("speciesId")
                                val task=next[id]?.firstOrNull()
                                Column(Modifier.weight(1f).clip(MaterialTheme.shapes.medium)
                                    .clickable(role=Role.Button,onClickLabel="Открыть растение") { onPlant(id) },
                                    horizontalAlignment=Alignment.CenterHorizontally) {
                                    PottedPlant(kind,Modifier.fillMaxWidth().height(height))
                                    Spacer(Modifier.height(23.dp))
                                    Text(plantName(plant,species[kind]),style=MaterialTheme.typography.titleMedium,
                                        textAlign=TextAlign.Center,maxLines=3,overflow=TextOverflow.Ellipsis)
                                    task?.due?.let { due ->
                                        val current = due <= today
                                        val tint = if (current) colors.onPrimaryContainer else colors.onSurfaceVariant
                                        Spacer(Modifier.height(4.dp))
                                        Row(Modifier.background(
                                            if (current) Color(0xDCE1F0FF) else Color.White.copy(alpha = .43f), CircleShape)
                                            .padding(horizontal = 9.dp, vertical = 4.dp),
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            verticalAlignment = Alignment.CenterVertically) {
                                            CareMark(task.kind, Modifier.size(16.dp), if (current) colors.primary else tint)
                                            val whenDue = dueText(due, today).lowercase(Russian)
                                            val reminder = if (due < today) "Пора " + task.kind.action.lowercase(Russian)
                                            else task.kind.action + " " + whenDue
                                            Text(reminder,
                                                style = MaterialTheme.typography.bodySmall, color = tint,
                                                textAlign = TextAlign.Center)
                                        }
                                    }
                                }
                            }
                            if (row.size<columns) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}
