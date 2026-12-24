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
    primary = Color(0xFF075BCD),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCEBFF),
    onPrimaryContainer = Color(0xFF104984),
    secondary = Color(0xFF104984),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDBEAFF),
    onSecondaryContainer = Color(0xFF0A203E),
    tertiary = Color(0xFF904411),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE8CC),
    onTertiaryContainer = Color(0xFF673504),
    background = Color(0xFFE5EFF9),
    onBackground = Color(0xFF0A203E),
    surface = Color.White,
    onSurface = Color(0xFF0A203E),
    surfaceVariant = Color(0xFFDCEBFF),
    onSurfaceVariant = Color(0xFF364E6B),
    outline = Color(0xFF617999),
    outlineVariant = Color(0xFFC8D9EC),
    error = Color(0xFF9B342D),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD5),
    onErrorContainer = Color(0xFF410005),
    surfaceContainerLow = Color(0xFFF1F7FF),
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFF2F7FF),
    surfaceContainerHighest = Color(0xFFDFECFC),
    surfaceTint = Color(0xFF075BCD),
    inverseSurface = Color(0xFF102A4E),
    inverseOnSurface = Color.White,
    scrim = Color(0xFF0A203E),
)

private val PlantShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun PlantTheme(content: @Composable () -> Unit) {
    val typography = remember {
        plantTypography(
            body = plantFont(R.font.onest),
            headings = plantFont(R.font.onest),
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
        listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map { weight ->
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
    ) = TextStyle(fontFamily = family, fontSize = size.sp, lineHeight = line.sp, letterSpacing = (if(size >= 24) -0.8 else if(size >= 16) -0.24 else 0.0).sp, fontWeight = weight)

    return Typography(
        displayLarge = style(headings, 34, 42, FontWeight.SemiBold),
        displayMedium = style(headings, 30, 38, FontWeight.SemiBold),
        displaySmall = style(headings, 28, 36, FontWeight.SemiBold),
        headlineLarge = style(headings, 31, 37, FontWeight.Bold),
        headlineMedium = style(body, 25, 31, FontWeight.Bold),
        headlineSmall = style(body, 20, 26, FontWeight.SemiBold),
        titleLarge = style(body, 18, 24, FontWeight.SemiBold),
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
