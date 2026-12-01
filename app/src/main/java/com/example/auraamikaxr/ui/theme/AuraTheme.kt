package com.example.auraamikaxr.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.auraamikaxr.network.ReplyLayer

internal data class ReplyCardColors(val background: Color, val border: Color, val content: Color)

internal fun ColorScheme.replyCardColors(layer: ReplyLayer): ReplyCardColors = when (layer) {
    ReplyLayer.Surface -> ReplyCardColors(surfaceContainer, outlineVariant, onSurface)
    ReplyLayer.Deep -> ReplyCardColors(secondaryContainer, secondary.copy(alpha = 0.42f), onSecondaryContainer)
}

private val colors = darkColorScheme(
    primary = Color(0xFFA2EADD),
    onPrimary = Color(0xFF07352E),
    primaryContainer = Color(0xFF1C413E),
    onPrimaryContainer = Color(0xFFCCFBF1),
    secondary = Color(0xFFCFBEFA),
    onSecondary = Color(0xFF32224D),
    secondaryContainer = Color(0xFF302740),
    onSecondaryContainer = Color(0xFFEEE4FF),
    tertiary = Color(0xFFFFCB8A),
    onTertiary = Color(0xFF422807),
    error = Color(0xFFFFB2A8),
    onError = Color(0xFF541B17),
    errorContainer = Color(0xFF57312E),
    onErrorContainer = Color(0xFFFFDAD4),
    background = Color(0xFF10151F),
    onBackground = Color(0xFFE9EDF5),
    surface = Color(0xFF141B28),
    onSurface = Color(0xFFEDF1F8),
    onSurfaceVariant = Color(0xFFBBC6D7),
    surfaceContainerLowest = Color(0xFF111722),
    surfaceContainerLow = Color(0xFF1A2230),
    surfaceContainer = Color(0xFF202938),
    surfaceContainerHigh = Color(0xFF293548),
    surfaceContainerHighest = Color(0xFF334156),
    inverseSurface = Color(0xFFE2ECF9),
    inverseOnSurface = Color(0xFF192333),
    outline = Color(0xFF8493A7),
    outlineVariant = Color(0xFF415168),
)

private val standardType = Typography()
private val typography = Typography(
    headlineSmall = standardType.headlineSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 26.sp),
    titleLarge = standardType.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = standardType.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    bodyLarge = standardType.bodyLarge.copy(lineHeight = 24.sp),
    labelLarge = standardType.labelLarge.copy(fontWeight = FontWeight.SemiBold),
)

@Composable
internal fun AuraTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = colors,
        typography = typography,
        shapes = Shapes(
            small = RoundedCornerShape(12.dp),
            medium = RoundedCornerShape(20.dp),
            large = RoundedCornerShape(24.dp),
        ),
    ) {
        CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
    }
}
