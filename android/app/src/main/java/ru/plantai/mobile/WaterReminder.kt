package ru.plantai.mobile

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONObject

@Composable
internal fun WaterReminder(
    plant: JSONObject, species: JSONObject?, busy: Boolean,
    onClose: () -> Unit, onAction: (String) -> Unit, error: String? = null,
) {
    val shape = RoundedCornerShape(34.dp)
    val colors = MaterialTheme.colorScheme
    Dialog(onDismissRequest = { if (!busy) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.widthIn(max = 428.dp).fillMaxWidth().padding(18.dp)
            .clip(shape).border(1.5.dp, Color.White.copy(alpha = .92f), shape)) {
            Image(painterResource(R.drawable.ice_glass), null,
                Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            Column(Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color(0x55FFFFFF), Color(0xCFFFFFFF), Color(0x60F7FBFF))))
                .verticalScroll(rememberScrollState()).padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CareMark(CareKind.Water, Modifier.size(24.dp))
                    Text("Проверка грунта", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    IconAction(PlantIcons.Close, "Закрыть", !busy, onClick = onClose)
                }
                PottedPlant(plant.string("speciesId"), Modifier.size(142.dp))
                Spacer(Modifier.height(14.dp))
                Text(plantName(plant, species), style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center)
                Spacer(Modifier.height(6.dp))
                Text(species?.optJSONObject("care")?.string("water").orEmpty()
                    .ifBlank { "Проверьте грунт перед поливом." },
                    textAlign = TextAlign.Center, color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium)
                if (error != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(error, color = colors.error, textAlign = TextAlign.Center)
                }
                Spacer(Modifier.height(20.dp))
                PrimaryAction("Полил", !busy, { onAction("complete") }, PlantIcons.Check)
                Spacer(Modifier.height(10.dp))
                SecondaryAction("Грунт ещё влажный", !busy, { onAction("wet") })
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = { onAction("snooze") }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Icon(PlantIcons.Bell, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Напомнить завтра", textAlign = TextAlign.Center)
                }
            }
        }
    }
}
