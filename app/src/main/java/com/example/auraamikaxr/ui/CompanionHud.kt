package com.example.auraamikaxr.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.xr.compose.subspace.SpatialPanel
import androidx.xr.compose.subspace.SubspaceComposable
import androidx.xr.compose.subspace.layout.SubspaceModifier
import androidx.xr.compose.subspace.layout.height
import androidx.xr.compose.subspace.layout.offset
import androidx.xr.compose.subspace.layout.width
import com.example.auraamikaxr.audio.MicPhase
import com.example.auraamikaxr.dialog.DialogConnection
import com.example.auraamikaxr.ui.theme.AuraTheme
import com.example.auraamikaxr.ui.theme.replyCardColors
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

internal fun HudPanel.spatialModifier() =
    SubspaceModifier.offset(x = x.dp, y = y.dp).width(width.dp).height(height.dp)

@Composable
@SubspaceComposable
internal fun CompanionCaptionPanel(
    text: CompanionCaptionText,
    layout: CompanionLayout,
    shift: HudShift,
    onReadingPosition: (Long, Boolean) -> Unit,
) {
    val panel = layout.caption
    val scale = layout.captionScale
    var lastVisible by remember { mutableStateOf(CompanionCaptionText()) }
    if (text.visible) SideEffect { lastVisible = text }
    val opacity = animateFloatAsState(if (text.visible) 1f else 0f,
        tween(CompanionCaption.FADE_MS), label = "captionOpacity")
    if (!text.visible && opacity.value == 0f) {
        if (lastVisible.visible) SideEffect { lastVisible = CompanionCaptionText() }
        return
    }
    val shown = if (text.visible) text else lastVisible
    val scroll = remember(shown.window) { ScrollState(0) }
    var userScrolled by remember(shown.window) { mutableStateOf(false) }
    var leadInDone by remember(shown.window) { mutableStateOf(false) }
    val manualScroll = remember(shown.window) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) userScrolled = true
                return Offset.Zero
            }
        }
    }
    val density = LocalDensity.current
    val bodyStyle = MaterialTheme.typography.bodyLarge.copy(
        fontSize = (24 * scale).sp, lineHeight = (34 * scale).sp, fontWeight = FontWeight.Medium,
        color = Color(0xFFF8FAFC), shadow = Shadow(Color.Black.copy(alpha = 0.65f), Offset(0f, 1f), 2f),
    )
    val partialStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = (18 * scale).sp, lineHeight = (26 * scale).sp, color = Color(0xFFCBD5E1),
    )
    val padX = (14 * scale).dp
    val padY = (10 * scale).dp
    val gap = (8 * scale).dp
    val textMeasurer = rememberTextMeasurer(cacheSize = 0)
    val widthPx = with(density) { (panel.width.dp.roundToPx() - 2 * padX.roundToPx()).coerceAtLeast(1) }
    val width = Constraints.fixedWidth(widthPx)
    val paddingPx = with(density) { 2 * padY.roundToPx() }
    val gapPx = with(density) { gap.roundToPx() }
    val bodyPx = remember(shown.entries, bodyStyle, width, paddingPx, gapPx, textMeasurer) {
        shown.entries.sumOf { entry ->
            textMeasurer.measure(AnnotatedString(entry.text), bodyStyle, constraints = width).size.height + paddingPx
        } + (shown.entries.size - 1).coerceAtLeast(0) * gapPx
    }
    val partialPx = remember(shown.partial, partialStyle, width, paddingPx, textMeasurer) {
        if (shown.partial.isBlank()) 0 else textMeasurer.measure(AnnotatedString(shown.partial), partialStyle,
            maxLines = 1, constraints = width).size.height + paddingPx
    }
    val maxPx = with(density) { panel.height.dp.roundToPx() }
    val contentPx = bodyPx + partialPx + if (bodyPx > 0 && partialPx > 0) gapPx else 0
    val measuredDp = with(density) { minOf(contentPx, maxPx).coerceAtLeast(1).toDp().value }
    val scrollLimit = scroll.maxValue
    val atEnd by remember(scroll) {
        derivedStateOf {
            scroll.maxValue != Int.MAX_VALUE && scroll.value >= scroll.maxValue
        }
    }
    LaunchedEffect(shown.window, shown.entries.isNotEmpty()) {
        if (shown.entries.isNotEmpty()) {
            delay(1_200)
            leadInDone = true
        }
    }
    LaunchedEffect(scroll, leadInDone, userScrolled, scrollLimit) {
        if (!leadInDone || userScrolled || scrollLimit == Int.MAX_VALUE) return@LaunchedEffect
        val remaining = scrollLimit - scroll.value
        if (remaining <= 0) return@LaunchedEffect
        val pxPerSecond = with(density) { (52 * scale).dp.toPx() }
        val duration = (1_000.0 * remaining / pxPerSecond).roundToInt().coerceAtLeast(1)
        scroll.animateScrollTo(scrollLimit, tween(duration, easing = LinearEasing))
    }
    LaunchedEffect(text.revision, atEnd) {
        if (text.entries.isNotEmpty()) onReadingPosition(text.revision, atEnd)
    }
    SpatialPanel(layout.captionAtHeight(measuredDp, shift).spatialModifier()) {
        AuraTheme {
            val colors = MaterialTheme.colorScheme
            val shape = MaterialTheme.shapes.large
            Column(Modifier.fillMaxSize().alpha(opacity.value), verticalArrangement = Arrangement.spacedBy(gap)) {
                if (shown.entries.isNotEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().weight(1f).nestedScroll(manualScroll).verticalScroll(scroll),
                        verticalArrangement = Arrangement.spacedBy(gap),
                    ) {
                        shown.entries.forEach { entry ->
                            val card = colors.replyCardColors(entry.layer)
                            Surface(
                                Modifier.fillMaxWidth(), shape = shape,
                                color = card.background.copy(alpha = 0.82f), border = BorderStroke(1.dp, card.border),
                            ) {
                                Text(entry.text, Modifier.padding(horizontal = padX, vertical = padY), style = bodyStyle)
                            }
                        }
                    }
                }
                if (shown.partial.isNotBlank()) {
                    Surface(Modifier.fillMaxWidth(), shape = shape, color = colors.surface.copy(alpha = 0.82f)) {
                        Text(shown.partial, Modifier.padding(horizontal = padX, vertical = padY), style = partialStyle, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
@SubspaceComposable
internal fun CompanionControlsPanel(
    layout: CompanionLayout,
    shift: HudShift,
    connection: DialogConnection,
    mic: MicPhase,
    conversationPending: Boolean,
    micMuted: Boolean,
    ttsBusy: Boolean,
    ttsPlaying: Boolean,
    autoEnabled: Boolean,
    autoActive: Boolean,
    placement: WorkspacePlacementStatus,
    error: List<String?>,
    onConversation: () -> Unit,
    onStop: () -> Unit,
    onAutoVision: () -> Unit,
    onPlacement: () -> Unit,
    onRecenter: () -> Unit,
    onDashboard: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var tapExpanded by remember { mutableStateOf(false) }
    var attention by remember { mutableStateOf(false) }
    var hoveredHint by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tapExpanded) {
        if (tapExpanded) {
            delay(6_000)
            tapExpanded = false
        }
    }
    LaunchedEffect(error) {
        attention = error.any { it != null }
        if (attention) {
            delay(3_000)
            attention = false
        }
    }
    val presentation = HudPillPresentation.resolve(hovered, tapExpanded, attention)
    LaunchedEffect(presentation.expanded) {
        if (!presentation.expanded) hoveredHint = null
    }
    val panel = (if (presentation.expanded) layout.expandedPill else layout.compactPill).shifted(shift)
    val backdropOpacity by animateFloatAsState(presentation.backgroundAlpha, tween(140), label = "hudBackdropOpacity")
    val inConversation = mic != MicPhase.Off || conversationPending
    val micStatus = when {
        micMuted && mic == MicPhase.Recording -> "応答中"
        inConversation -> "会話中"
        else -> "待機中"
    }

    SpatialPanel(panel.spatialModifier()) {
        AuraTheme {
            val colors = MaterialTheme.colorScheme
            Column(Modifier.fillMaxSize().hoverable(interaction),
                horizontalAlignment = Alignment.CenterHorizontally) {
                if (presentation.expanded) {
                    Surface(Modifier.fillMaxWidth().height(layout.controlsHeight.dp), shape = MaterialTheme.shapes.large,
                        color = colors.surfaceContainerLowest.copy(alpha = backdropOpacity),
                        contentColor = colors.onSurface.copy(alpha = presentation.contentAlpha),
                        border = BorderStroke(1.dp, colors.onSurfaceVariant.copy(alpha = 0.32f))) {
                        Row(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            @Composable
                            fun Action(icon: PanelIcon, label: String, hint: String, selected: Boolean = false,
                                enabled: Boolean = true, activeDot: Boolean = false, click: () -> Unit) {
                                HudAction(Modifier.weight(1f), icon, label, selected, enabled, activeDot, click) { hasHover ->
                                    if (hasHover) hoveredHint = hint
                                    else if (hoveredHint == hint) hoveredHint = null
                                }
                            }
                            Action(if (inConversation) PanelIcon.Stop else PanelIcon.Mic,
                                if (inConversation) "会話終了" else "会話開始",
                                if (inConversation) "マイクを停止・発話を確定" else "接続して会話を始める",
                                selected = inConversation, enabled = mic != MicPhase.Stopping, click = onConversation)
                            Action(PanelIcon.Stop, "再生停止", "再生を停止しマイクを再開",
                                selected = ttsPlaying, enabled = ttsBusy, click = onStop)
                            Action(PanelIcon.Vision, if (autoEnabled) "自動ビジョン ON" else "自動ビジョン OFF",
                                if (autoEnabled) "自動ビジョンを停止" else "自動ビジョンを開始",
                                selected = autoEnabled, activeDot = autoActive, click = onAutoVision)
                            Action(placement.icon, placement.label, placement.hint,
                                selected = placement.followActive, click = onPlacement)
                            Action(PanelIcon.Recenter, "正面へ", "すべてのパネルを正面へ戻す", click = onRecenter)
                            Action(PanelIcon.Settings, "管理パネル", "管理モードを開く", click = onDashboard)
                        }
                    }
                    hoveredHint?.let { hint ->
                        Surface(Modifier.padding(top = 3.dp), shape = CircleShape, color = colors.inverseSurface,
                            contentColor = colors.inverseOnSurface) {
                            Text(hint, Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                                style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }
                    }
                } else {
                    Row(
                        Modifier.fillMaxSize().clip(CircleShape)
                            .background(colors.surfaceContainerLowest.copy(alpha = backdropOpacity))
                            .border(1.dp, colors.onSurfaceVariant.copy(alpha = 0.32f), CircleShape)
                            .clickable(role = Role.Button, onClickLabel = "生活モードの操作を表示") { tapExpanded = true }
                            .padding(horizontal = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val connectionColor = when (connection) {
                            DialogConnection.Ready -> colors.primary
                            DialogConnection.Connecting -> colors.tertiary
                            DialogConnection.Error, DialogConnection.Occupied -> colors.error
                            DialogConnection.Disconnected -> colors.onSurfaceVariant
                        }
                        HudDot(connectionColor.copy(alpha = presentation.contentAlpha), "接続状態 " + connection.name)
                        CompositionLocalProvider(LocalContentColor provides colors.onSurface.copy(alpha = presentation.contentAlpha)) {
                            Glyph(PanelIcon.Mic)
                            Text(micStatus, style = MaterialTheme.typography.labelMedium, color = LocalContentColor.current)
                            HudVisionStatus(autoEnabled, autoActive)
                            Glyph(PanelIcon.Expand)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HudAction(
    modifier: Modifier, icon: PanelIcon, label: String, selected: Boolean, enabled: Boolean,
    activeDot: Boolean, click: () -> Unit, onHover: (Boolean) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    LaunchedEffect(hovered, label) { onHover(hovered) }
    val colors = MaterialTheme.colorScheme
    val background = when {
        hovered && enabled -> colors.surfaceContainerHighest
        selected -> colors.primaryContainer
        else -> Color.Transparent
    }
    Column(
        modifier.fillMaxHeight().clip(MaterialTheme.shapes.medium).background(background)
            .hoverable(interaction, enabled = !enabled)
            .clickable(enabled = enabled, role = Role.Button, interactionSource = interaction, indication = null,
                onClick = click),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(icon)
            if (activeDot) HudPulse()
        }
        Text(label, style = MaterialTheme.typography.labelSmall,
            color = if (enabled) colors.onSurface else colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun HudVisionStatus(enabled: Boolean, active: Boolean) {
    val alpha = if (active) {
        val transition = rememberInfiniteTransition(label = "visionStatus")
        val pulse by transition.animateFloat(0.85f, 0.95f,
            infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "visionStatusPulse")
        pulse
    } else LocalContentColor.current.alpha
    val tint = if (enabled) MaterialTheme.colorScheme.primary else LocalContentColor.current
    val label = when {
        active -> "自動共有中"
        enabled -> "自動ビジョン待機中"
        else -> "自動ビジョン OFF"
    }
    CompositionLocalProvider(LocalContentColor provides tint.copy(alpha = alpha)) {
        Glyph(PanelIcon.Vision, label)
    }
}

@Composable
private fun HudPulse() {
    val transition = rememberInfiniteTransition(label = "visionSharing")
    val alpha by transition.animateFloat(0.5f, 1f, infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "pulse")
    HudDot(MaterialTheme.colorScheme.primary.copy(alpha = alpha), "自動共有中")
}

@Composable
private fun HudDot(color: Color, label: String) =
    Box(Modifier.size(8.dp).background(color, CircleShape).semantics { contentDescription = label })
