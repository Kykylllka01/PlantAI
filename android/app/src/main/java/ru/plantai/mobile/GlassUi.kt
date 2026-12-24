package ru.plantai.mobile

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Static layers stay behind the scrollable screens. No live blur or GPU render loop.
@Composable
internal fun GlassGarden(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Image(painterResource(R.drawable.ice_glass), null,
            Modifier.matchParentSize(), contentScale = ContentScale.FillBounds)
        content()
    }
}

internal fun Modifier.glass(
    shape: Shape = RoundedCornerShape(24.dp),
    tint: Color = Color.White,
    dense: Boolean = false,
) = shadow(6.dp, shape, ambientColor = Color(0x35335176), spotColor = Color(0x3930517C))
    .clip(shape).background(Brush.linearGradient(listOf(
        tint.copy(alpha = if (dense) .94f else .81f),
        tint.copy(alpha = if (dense) .82f else .52f),
        tint.copy(alpha = if (dense) .90f else .69f)
    ))).border(1.2.dp, Brush.linearGradient(listOf(Color.White,Color(0x65FFFFFF), Color.White)),shape)

internal fun Modifier.sapphire(enabled: Boolean = true): Modifier {
    if (!enabled) return clip(CircleShape).background(Color(0xFFD7E1EC))
    return shadow(6.dp, CircleShape, ambientColor = Color(0x604483C5), spotColor = Color(0x803775CC))
        .clip(CircleShape).background(Brush.verticalGradient(
            0f to Color(0xFF4299FF), .25f to Color(0xFF086FEF), .84f to Color(0xFF0654D3), 1f to Color(0xFF297EF2)
        )).border(1.dp, Color(0xBBFFFFFF), CircleShape)
}

@Composable
internal fun GlassTabs(selected: Int, onTab: (Int) -> Unit) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),Alignment.Center) {
        Row(Modifier.widthIn(max = 540.dp).fillMaxWidth().glass(CircleShape, dense = true)
            .padding(6.dp).selectableGroup()) {
            listOf("Растения","Задачи","Профиль").forEachIndexed { index, title ->
                val active = selected == index
                val ink = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                Column(Modifier.weight(1f).clip(CircleShape)
                    .background(if (active) Color(0xFFC9E3FF) else Color.Transparent)
                    .selectable(active,role=Role.Tab) { onTab(index) }
                    .heightIn(min = 58.dp).padding(vertical=5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center) {
                    if (index == 0) CareMark(null, Modifier.size(25.dp), ink)
                    else Icon(if (index == 1) PlantIcons.Calendar else PlantIcons.Person,
                        null, Modifier.size(25.dp), tint = ink)
                    Text(title, style = if (LocalDensity.current.fontScale > 1.25f)
                        MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium,
                        textAlign=TextAlign.Center, color=ink)
                }
            }
        }
    }
}

private val plantArt = object : LruCache<String, ImageBitmap>(14 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
}

private suspend fun loadPlantArt(context: Context, id: String): ImageBitmap? =
    plantArt.get(id) ?: withContext(Dispatchers.IO) {
        if (!id.matches(Regex("[a-z0-9-]+"))) return@withContext null
        try {
            context.assets.open("botany/$id.webp").use { stream ->
                BitmapFactory.decodeStream(stream)?.asImageBitmap()?.also {
                    it.prepareToDraw()
                    plantArt.put(id, it)
                }
            }
        } catch (_: java.io.IOException) { null }
    }

internal suspend fun preloadPlantArt(context: Context, ids: List<String>) {
    withContext(Dispatchers.IO) {
        for (id in ids) loadPlantArt(context, id)
    }
}

@Composable
internal fun Botanical(id: String, modifier: Modifier, description: String? = null) {
    val context = LocalContext.current
    var art by remember(id, context) { mutableStateOf(plantArt.get(id)) }
    var missing by remember(id, context) { mutableStateOf(false) }
    LaunchedEffect(id, context) {
        if (art == null) {
            art = loadPlantArt(context, id)
            missing = art == null
        }
    }
    Box(modifier, Alignment.BottomCenter) {
        val bitmap = art
        if (bitmap != null) {
            Image(bitmap,description,Modifier.fillMaxSize(),alignment=Alignment.BottomCenter, contentScale=ContentScale.Fit)
        } else if (missing) CareMark(null, Modifier.size(42.dp))
    }
}

@Composable
internal fun DisplayShelf(modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(26.dp)) {
        val w = size.width
        val h = size.height
        val rim = CornerRadius(8.dp.toPx())
        drawOval(Brush.radialGradient(listOf(Color(0x64264160), Color.Transparent),
            center = Offset(w*.52f,h*.8f), radius = w*.5f), Offset(0f,h*.28f), Size(w,h*.75f))
        drawRoundRect(Brush.horizontalGradient(listOf(Color(0xFFA0B6C7),Color.White, Color(0xA991B2CB),
            Color.White,Color(0xA895B6D1),Color.White,Color(0xFF8DA8BF))),Offset(0f,h*.23f),Size(w,h*.54f),rim)
        drawRoundRect(Brush.verticalGradient(listOf(Color(0xFFA9C5E2),Color(0xE9FFFFFF),Color(0x99BCDBF7))),
            Offset.Zero,Size(w,h*.56f),rim)
        drawRoundRect(Color(0xEEFFFFFF), Offset.Zero,Size(w,h*.56f),rim,
            style=androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
    }
}

@Composable
internal fun Showpiece(id:String, modifier:Modifier, description:String?=null) {
    Box(modifier, Alignment.BottomCenter) {
        DisplayShelf(Modifier.fillMaxWidth(.87f))
        PottedPlant(id,Modifier.fillMaxSize().padding(bottom=14.dp),description)
    }
}

@Composable
internal fun PottedPlant(id:String, modifier:Modifier, description:String?=null) {
    Box(modifier, Alignment.BottomCenter) {
        Canvas(Modifier.offset(y=5.dp).fillMaxWidth(.62f).height(11.dp)) {
            val spread = size.width / size.height
            scale(scaleX = spread, scaleY = 1f) {
                drawCircle(Brush.radialGradient(listOf(Color(0x81253C50), Color.Transparent),
                    radius = size.height / 2f),size.height / 2f)
            }
        }
        Botanical(id,Modifier.fillMaxSize(),description)
    }
}
