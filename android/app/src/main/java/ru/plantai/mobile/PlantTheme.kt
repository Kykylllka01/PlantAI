package ru.plantai.mobile

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val PlantColors = lightColorScheme(
    primary = Color(0xFF2F7D4F),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE2EBDF),
    onPrimaryContainer = Color(0xFF1F5C39),
    secondary = Color(0xFF1F5C39),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCFE0C9),
    onSecondaryContainer = Color(0xFF14261A),
    tertiary = Color(0xFF526000),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFC8E04A),
    onTertiaryContainer = Color(0xFF14261A),
    background = Color(0xFFEEF3EC),
    onBackground = Color(0xFF14261A),
    surface = Color.White,
    onSurface = Color(0xFF14261A),
    surfaceVariant = Color(0xFFE2EBDF),
    onSurfaceVariant = Color(0xFF3F5446),
    outline = Color(0xFF6B7D6F),
    outlineVariant = Color(0xFFD3DED0),
    error = Color(0xFF9B342D),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD5),
    onErrorContainer = Color(0xFF410005),
    scrim = Color(0xFF14261A),
)

private val PlantShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun PlantTheme(content: @Composable () -> Unit) {
    val typography = remember {
        plantTypography(
            body = plantFont(R.font.onest),
            headings = plantFont(R.font.unbounded),
        )
    }
    MaterialTheme(
        colorScheme = PlantColors,
        typography = typography,
        shapes = PlantShapes,
        content = content,
    )
}

@OptIn(ExperimentalTextApi::class)
private fun plantFont(resourceId: Int): FontFamily {
    return FontFamily(
        listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold).map { weight ->
            Font(
                resId = resourceId,
                weight = weight,
                variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
            )
        },
    )
}

private fun plantTypography(body: FontFamily, headings: FontFamily): Typography {
    fun style(
        family: FontFamily,
        size: Int,
        line: Int,
        weight: FontWeight = FontWeight.Normal,
    ) = TextStyle(fontFamily = family, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)

    return Typography(
        displayLarge = style(headings, 34, 42, FontWeight.SemiBold),
        displayMedium = style(headings, 30, 38, FontWeight.SemiBold),
        displaySmall = style(headings, 28, 36, FontWeight.SemiBold),
        headlineLarge = style(headings, 26, 34, FontWeight.SemiBold),
        headlineMedium = style(headings, 22, 30, FontWeight.SemiBold),
        headlineSmall = style(headings, 18, 26, FontWeight.Medium),
        titleLarge = style(headings, 16, 24, FontWeight.Medium),
        titleMedium = style(body, 16, 22, FontWeight.SemiBold),
        titleSmall = style(body, 14, 20, FontWeight.SemiBold),
        bodyLarge = style(body, 16, 24),
        bodyMedium = style(body, 14, 20),
        bodySmall = style(body, 13, 18),
        labelLarge = style(body, 16, 22, FontWeight.SemiBold),
        labelMedium = style(body, 13, 18, FontWeight.SemiBold),
        labelSmall = style(body, 12, 16, FontWeight.SemiBold),
    )
}
