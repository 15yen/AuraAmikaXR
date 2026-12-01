package com.example.auraamikaxr.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

internal enum class PanelIcon(path: String) {
    Chat("M4,4H20A2,2 0 0,1 22,6V16A2,2 0 0,1 20,18H8L2,22V6A2,2 0 0,1 4,4ZM6,8V10H18V8ZM6,12V14H15V12Z"),
    Vision("M12,5C7,5 2.7,8.1 1,12C2.7,15.9 7,19 12,19C17,19 21.3,15.9 23,12C21.3,8.1 17,5 12,5ZM12,7A5,5 0 1,1 12,17A5,5 0 1,1 12,7ZM12,9A3,3 0 1,0 12,15A3,3 0 1,0 12,9Z"),
    Follow("M12,5C7,5 2.7,8.1 1,12C2.7,15.9 7,19 12,19C17,19 21.3,15.9 23,12C21.3,8.1 17,5 12,5ZM12,7C15.5,7 18.8,8.8 20.7,12C18.8,15.2 15.5,17 12,17C8.5,17 5.2,15.2 3.3,12C5.2,8.8 8.5,7 12,7ZM12,8L16,12L12,16L8,12Z"),
    Settings("M19.4,13A7,7 0 0,0 19.4,11L21.5,9.4L19.5,6L17,7A7,7 0 0,0 15.2,6L14.8,3.4H9.2L8.8,6A7,7 0 0,0 7,7L4.5,6L2.5,9.4L4.6,11A7,7 0 0,0 4.6,13L2.5,14.6L4.5,18L7,17A7,7 0 0,0 8.8,18L9.2,20.6H14.8L15.2,18A7,7 0 0,0 17,17L19.5,18L21.5,14.6ZM12,8.5A3.5,3.5 0 1,1 12,15.5A3.5,3.5 0 1,1 12,8.5Z"),
    Recenter("M11,2H13V5A7,7 0 0,1 19,11H22V13H19A7,7 0 0,1 13,19V22H11V19A7,7 0 0,1 5,13H2V11H5A7,7 0 0,1 11,5ZM12,7A5,5 0 1,0 12,17A5,5 0 1,0 12,7ZM12,10A2,2 0 1,0 12,14A2,2 0 1,0 12,10Z"),
    Anchor("M12,2A3,3 0 0,1 13,7.8V10H17V12H13V19C16,18.7 18.4,17 19,14H17L20,11L23,14H21C20.4,18.3 16.6,21 12,22C7.4,21 3.6,18.3 3,14H1L4,11L7,14H5C5.6,17 8,18.7 11,19V12H7V10H11V7.8A3,3 0 0,1 12,2ZM12,4A1,1 0 1,0 12,6A1,1 0 1,0 12,4Z"),
    Framing("M3,3H9V5H5V9H3ZM15,3H21V9H19V5H15ZM3,15H5V19H9V21H3ZM19,15H21V21H15V19H19ZM12,6A3,3 0 1,1 12,12A3,3 0 1,1 12,6ZM7,18V16C7,12.5 17,12.5 17,16V18Z"),
    Mic("M12,2A3,3 0 0,1 15,5V11A3,3 0 0,1 9,11V5A3,3 0 0,1 12,2ZM5,10H7V11A5,5 0 0,0 17,11V10H19V11A7,7 0 0,1 13,17.9V20H16V22H8V20H11V17.9A7,7 0 0,1 5,11Z"),
    Stop("M6,6H18V18H6Z"),
    Keyboard("M3,5H21A2,2 0 0,1 23,7V17A2,2 0 0,1 21,19H3A2,2 0 0,1 1,17V7A2,2 0 0,1 3,5ZM4,8V10H6V8ZM8,8V10H10V8ZM12,8V10H14V8ZM16,8V10H20V8ZM4,12V14H6V12ZM8,12V14H16V12ZM18,12V14H20V12ZM7,15V17H17V15Z"),
    Send("M2,3L22,12L2,21V14L15,12L2,10Z"),
    Camera("M3,6H7L9,3H15L17,6H21A2,2 0 0,1 23,8V19A2,2 0 0,1 21,21H3A2,2 0 0,1 1,19V8A2,2 0 0,1 3,6ZM12,8A5.5,5.5 0 1,0 12,19A5.5,5.5 0 1,0 12,8ZM12,10A3.5,3.5 0 1,1 12,17A3.5,3.5 0 1,1 12,10Z"),
    Back("M20,11H7.8L13.4,5.4L12,4L4,12L12,20L13.4,18.6L7.8,13H20Z"),
    Expand("M6,9L12,15L18,9L19.4,10.4L12,17.8L4.6,10.4Z"),
    ;

    val vector by lazy {
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(
                PathParser().parsePathString(path).toNodes(),
                pathFillType = PathFillType.EvenOdd,
                fill = SolidColor(Color.Black),
            )
            .build()
    }
}

@Composable
internal fun Glyph(icon: PanelIcon, description: String? = null) = Icon(icon.vector, description, Modifier.size(22.dp))

@Composable
internal fun PanelIconButton(
    icon: PanelIcon,
    label: String,
    enabled: Boolean = true,
    selected: Boolean = false,
    tooltip: String = label,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    PanelTooltip(tooltip, hovered) {
        FilledTonalIconButton(
            onClick = onClick,
            modifier = Modifier.size(48.dp).hoverable(interaction, enabled = !enabled)
                .clip(CircleShape).border(
                    1.dp, if (hovered) colors.primary else colors.outlineVariant, CircleShape,
                ),
            enabled = enabled,
            interactionSource = interaction,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = when {
                    hovered -> colors.surfaceContainerHighest
                    selected -> colors.primaryContainer
                    else -> colors.surfaceContainer
                },
                contentColor = colors.onSurface,
                disabledContainerColor = colors.surfaceContainerLow,
                disabledContentColor = colors.onSurfaceVariant,
            ),
        ) { Glyph(icon, label) }
    }
}

@Composable
internal fun PanelButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: PanelIcon? = null,
    tooltip: String? = null,
    enabled: Boolean = true,
    selected: Boolean? = null,
    primary: Boolean = false,
    alert: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val highlight = hovered && enabled
    val button: @Composable (Modifier) -> Unit = { buttonModifier ->
        Button(
            onClick = onClick,
            modifier = buttonModifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).semantics {
                if (selected != null) this.selected = selected
            },
            enabled = enabled,
            interactionSource = interaction,
            shape = CircleShape,
            border = BorderStroke(
                1.dp,
                when {
                    highlight && alert -> colors.onError
                    highlight && primary -> colors.onPrimary
                    highlight || selected == true -> colors.primary
                    !enabled || (!primary && !alert) -> colors.outlineVariant
                    else -> Color.Transparent
                },
            ),
            colors = ButtonDefaults.buttonColors(
                containerColor = when {
                    alert -> if (highlight) colors.onErrorContainer else colors.error
                    primary -> if (highlight) colors.onPrimaryContainer else colors.primary
                    selected == true -> if (highlight) lerp(colors.primaryContainer, colors.primary, 0.15f) else colors.primaryContainer
                    highlight -> colors.surfaceContainerHighest
                    else -> colors.surfaceContainer
                },
                contentColor = when {
                    alert -> colors.onError
                    primary -> colors.onPrimary
                    selected == true -> colors.onPrimaryContainer
                    else -> colors.onSurface
                },
                disabledContainerColor = colors.surfaceContainerLow,
                disabledContentColor = colors.onSurfaceVariant,
            ),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) Glyph(icon)
                Text(label, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
    if (tooltip == null) button(modifier) else PanelTooltip(tooltip, highlight, modifier) { button(Modifier) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PanelTooltip(
    text: String,
    hovered: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val state = rememberTooltipState(isPersistent = true)
    // Use the control's hover interaction so XR pointer events need no mouse-specific handling.
    LaunchedEffect(hovered, state) {
        if (hovered) {
            delay(450)
            state.show()
        } else {
            state.dismiss()
        }
    }
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = {
            PlainTooltip(
                containerColor = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            ) { Text(text) }
        },
        state = state,
        modifier = modifier,
        focusable = false,
        enableUserInput = false,
        content = content,
    )
}

@Composable
internal fun PanelSurface(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = colors.surface.copy(alpha = 0.96f),
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.outlineVariant),
        content = content,
    )
}

@Composable
internal fun StatusPill(label: String, color: Color) {
    Surface(shape = CircleShape, color = color.copy(alpha = 0.13f), contentColor = color) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(Modifier.size(7.dp), shape = CircleShape, color = color) { Box(Modifier.size(7.dp)) }
            Spacer(Modifier.width(7.dp))
            Text(label, style = MaterialTheme.typography.labelMedium)
        }
    }
}
