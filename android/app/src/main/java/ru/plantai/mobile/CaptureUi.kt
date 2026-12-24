package ru.plantai.mobile

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset

@Composable
internal fun GlassSwitch(checked: Boolean) {
    val progress by animateFloatAsState(if (checked) 1f else 0f, label = "Переключатель")
    Box(Modifier.size(50.dp, 30.dp).then(if (checked) Modifier.sapphire()
        else Modifier.background(MaterialTheme.colorScheme.outline.copy(alpha = .46f), CircleShape)),
        Alignment.CenterStart) {
        Box(Modifier.offset { IntOffset((3 + 20 * progress).dp.roundToPx(), 0) }.size(24.dp).background(Color.White, CircleShape))
    }
}

@Composable
internal fun CaptureIntro(
    diagnosis: Boolean,
    name: String?,
    speciesId: String,
    ready: Boolean,
    onImport: () -> Unit,
    onCamera: () -> Unit,
    onBrowse: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.fillMaxWidth().glass(MaterialTheme.shapes.extraLarge).padding(14.dp)) {
            Box(Modifier.fillMaxWidth().padding(bottom = 62.dp).heightIn(max = 292.dp).aspectRatio(1.34f),
                Alignment.Center) {
                Canvas(Modifier.matchParentSize()) {
                    val padding = 6.dp.toPx()
                    val arm = 27.dp.toPx()
                    val radius = 15.dp.toPx()
                    val bracket = Path().apply {
                        moveTo(arm, 0f)
                        lineTo(radius, 0f)
                        quadraticTo(0f, 0f, 0f, radius)
                        lineTo(0f, arm)
                    }
                    val corners = listOf(Offset(padding,padding), Offset(size.width-padding,padding),
                        Offset(size.width-padding,size.height-padding), Offset(padding,size.height-padding))
                    corners.forEachIndexed { index, corner ->
                        rotate(90f * index, corner) {
                            translate(corner.x, corner.y) {
                                drawPath(bracket, c.primary.copy(alpha = .65f),
                                    style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
                            }
                        }
                    }
                }
                if (diagnosis) {
                    PottedPlant(speciesId.ifBlank { "monstera-deliciosa" }, Modifier.fillMaxSize(.94f))
                    Box(Modifier.align(Alignment.BottomEnd).padding(12.dp).size(48.dp).sapphire(), Alignment.Center) {
                        Icon(PlantIcons.Heart, null, tint = Color.White)
                    }
                } else {
                    Row(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.Bottom) {
                        PottedPlant("pilea-peperomioides", Modifier.weight(.9f).fillMaxHeight(.60f))
                        PottedPlant("phalaenopsis-hybrids", Modifier.weight(1.65f).fillMaxHeight())
                        PottedPlant("echeveria-elegans", Modifier.weight(.8f).fillMaxHeight(.4f))
                    }
                }
            }
            Row(Modifier.align(Alignment.BottomCenter).glass(CircleShape, dense = true)
                .clickable(enabled = ready, role = Role.Button, onClick = onImport)
                .heightIn(min = 48.dp).padding(horizontal = 18.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(PlantIcons.Photo, null, Modifier.size(20.dp), tint = c.primary)
                Text("Галерея и файлы", style = MaterialTheme.typography.labelLarge)
                Icon(PlantIcons.Down, null, Modifier.size(17.dp), tint = c.primary)
            }
        }
        Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (diagnosis) name.orEmpty().ifBlank { "Состояние растения" } else "Что за растение?",
                style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            Text(if (diagnosis) "Снимите повреждённый лист крупным планом при дневном свете. PlantAI подскажет, что проверить."
                else "Снимите растение целиком при дневном свете или найдите его по названию.",
                style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = c.onSurfaceVariant)
        }
        PrimaryAction(if (diagnosis) "Сфотографировать лист" else "Сфотографировать растение",
            ready, onCamera, PlantIcons.Camera)
        SecondaryAction(if (diagnosis) "Справочник симптомов" else "Добавить из каталога",
            ready, onBrowse, PlantIcons.Book)
    }
}

@Composable
internal fun SourceOption(label: String, description: String, icon: ImageVector, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().glass().clickable(role = Role.Button, onClick = onClick).padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(42.dp).background(c.primaryContainer, CircleShape), Alignment.Center) {
            Icon(icon, null, Modifier.size(22.dp), tint = c.primary)
        }
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            Muted(description, small = true)
        }
        Icon(PlantIcons.Next, null, Modifier.size(18.dp), tint = c.onSurfaceVariant)
    }
}
