package com.example.auraamikaxr.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.auraamikaxr.avatar.AvatarFraming
import com.example.auraamikaxr.avatar.FramingPreset
import com.example.auraamikaxr.diagnostics.DiagnosticLogEntry
import com.example.auraamikaxr.tracking.SpatialTrackingUiState
import com.example.auraamikaxr.xr.XrSessionUiState
import kotlin.math.roundToInt

@Composable
internal fun SettingsPage(
    spatial: Boolean,
    autoVisionActive: Boolean,
    companion: CompanionPreferences,
    onCompanionPreferences: (CompanionPreferences) -> Unit,
    echoGateEnabled: Boolean,
    onEchoGateEnabled: (Boolean) -> Unit,
    recordingAudioEnabled: Boolean,
    onRecordingAudioEnabled: (Boolean) -> Unit,
    xrState: XrSessionUiState,
    trackingState: SpatialTrackingUiState,
    entries: List<DiagnosticLogEntry>,
    draftUrl: String,
    onUrlChange: (String) -> Unit,
    healthResult: String,
    checking: Boolean,
    serverConfigured: Boolean,
    onSaveUrl: () -> Unit,
    onCheckHealth: () -> Unit,
    onPermission: () -> Unit,
    canRecenter: Boolean,
    onRecenter: () -> Unit,
    onSpaceToggle: () -> Unit,
    onBack: () -> Unit,
    framing: AvatarFraming,
    onFraming: (AvatarFraming) -> Unit,
    avatarStatus: String?,
    onAvatarRecovery: (() -> Unit)?,
    avatarRecoveryLabel: String,
    onOpenProbe: (() -> Unit)?,
    exportResult: String,
    exporting: Boolean,
    onExport: () -> Unit,
) {
    var logsExpanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (spatial) PanelIconButton(PanelIcon.Back, "会話に戻る", onClick = onBack)
            Text("設定・診断", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (autoVisionActive) StatusPill("自動共有中", MaterialTheme.colorScheme.primary)
            if (xrState.hasXrSpatialFeature) {
                PanelButton(if (spatial) "Home Space" else "Full Space", onSpaceToggle, enabled = xrState.canSwitchSpace)
            }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item("audio") {
                SettingsSection("音声") {
                    LabeledSwitch("再生中マイク遮断（エコー対策）", echoGateEnabled, onCheckedChange = onEchoGateEnabled)
                    Text("イヤホンで発話による割り込みを使う場合は OFF にしてください。", style = MaterialTheme.typography.bodySmall)
                    LabeledSwitch("録画向け音声モード（メディア出力）", recordingAudioEnabled, onCheckedChange = onRecordingAudioEnabled)
                    Text(
                        "ON にすると、再生をメディア出力、録音を通常マイクに切り替え、AR 録画に音声を入れやすくします。音量はメディア音量で調整します。切替は録音と再生の終了後に反映します。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            item("companion") {
                SettingsSection("生活モード") {
                    Text("Amika の待機位置", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !companion.onRight, onClick = {
                            onCompanionPreferences(companion.copy(onRight = false))
                        }, label = { Text("左下") })
                        FilterChip(selected = companion.onRight, onClick = {
                            onCompanionPreferences(companion.copy(onRight = true))
                        }, label = { Text("右下") })
                    }
                    Text("配置の寄せ具合", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CompanionEdgePlacement.entries.forEach { placement ->
                            FilterChip(
                                selected = companion.edgePlacement == placement,
                                onClick = { onCompanionPreferences(companion.copy(edgePlacement = placement)) },
                                label = { Text(placement.label) },
                            )
                        }
                    }
                    LabeledSwitch("吹き出し字幕", companion.captions) {
                        onCompanionPreferences(companion.copy(captions = it))
                    }
                    Text("Amika サイズ", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CompanionAvatarSize.entries.forEach { size ->
                            FilterChip(selected = companion.avatarSize == size,
                                onClick = { onCompanionPreferences(companion.copy(avatarSize = size)) },
                                label = { Text(size.label) })
                        }
                    }
                    Text("表示距離", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CompanionDistance.entries.forEach { distance ->
                            FilterChip(
                                selected = distance == companion.distance,
                                onClick = { onCompanionPreferences(companion.copy(distance = distance)) },
                                label = { Text(distance.label + " · " + "%.2f m".format(java.util.Locale.JAPAN, distance.meters)) },
                            )
                        }
                    }
                }
            }
            item("server") {
                SettingsSection("サーバー") {
                    if (!serverConfigured) Text("使うサーバーの Base URL を入力して保存してください。")
                    OutlinedTextField(
                        value = draftUrl,
                        onValueChange = onUrlChange,
                        label = { Text("Base URL") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        singleLine = true,
                        enabled = !checking,
                        colors = OutlinedTextFieldDefaults.colors(
                            disabledTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            disabledBorderColor = MaterialTheme.colorScheme.outlineVariant,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PanelButton("接続確認", onCheckHealth, enabled = serverConfigured && !checking && draftUrl.isNotBlank(), primary = true)
                        PanelButton("保存", onSaveUrl, enabled = !checking && draftUrl.isNotBlank())
                    }
                    if (healthResult.isNotBlank()) Text(healthResult, style = MaterialTheme.typography.bodySmall)
                }
            }
            item("live2d") {
                SettingsSection("Live2D") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FramingPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = framing.preset == preset,
                                onClick = { onFraming(framing.withPreset(preset)) },
                                label = { Text(preset.label) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                    }
                    Text("倍率 ${(framing.zoom * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium)
                    Slider(
                        value = framing.zoom,
                        onValueChange = { onFraming(framing.copy(zoom = it)) },
                        valueRange = framing.zoomRange,
                        steps = if (framing.preset == FramingPreset.FULL_BODY) 3 else 8,
                    )
                    Text("縦位置 ${(framing.vertical * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium)
                    Slider(
                        value = framing.vertical,
                        onValueChange = { onFraming(framing.copy(vertical = it)) },
                        valueRange = AvatarFraming.VERTICAL_RANGE,
                        steps = 17,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        LabeledSwitch("透過背景", framing.transparent) { onFraming(framing.copy(transparent = it)) }
                        PanelButton("倍率・位置をリセット", onClick = { onFraming(framing.copy(zoom = 1f, vertical = 0f)) },
                            enabled = framing.zoom != 1f || framing.vertical != 0f)
                    }
                    if (avatarStatus != null) Text(avatarStatus, color = MaterialTheme.colorScheme.error)
                    if (onAvatarRecovery != null) {
                        PanelButton(avatarRecoveryLabel, onAvatarRecovery)
                    }
                }
            }
            item("xr") {
                SettingsSection("XR と空間トラッキング") {
                    Text("${xrState.sessionStatus.label} · ${xrState.spaceMode.label} · ${xrState.activityLifecycleState.label}")
                    Text("ARCore ${trackingState.arCoreConfigStatus.label} · ${trackingState.deviceTrackingState}")
                    Text("${trackingState.placementMode.label} · ${trackingState.anchorSpaceState}")
                    Text(trackingState.permissions.formatSummary(), style = MaterialTheme.typography.bodySmall)
                    Text(xrState.sessionDetail, style = MaterialTheme.typography.bodySmall)
                    Text("${xrState.capabilities.formatActiveList()} · ${xrState.spatialVisibility}", style = MaterialTheme.typography.bodySmall)
                    Text(trackingState.arCoreConfigDetail, style = MaterialTheme.typography.bodySmall)
                    Text(trackingState.placementDetail, style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PanelButton("XR 権限を許可", onPermission,
                            enabled = xrState.hasXrSpatialFeature && !trackingState.permissions.allGranted)
                        PanelButton("目の前に再配置", onRecenter, enabled = canRecenter)
                    }
                }
            }
            item("diagnostics") {
                SettingsSection("診断") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PanelButton("ログを保存", onExport, enabled = !exporting, primary = true)
                        PanelButton(if (logsExpanded) "ログを閉じる" else "ログを表示", onClick = { logsExpanded = !logsExpanded })
                        if (onOpenProbe != null) {
                            PanelButton("/use 検証", onOpenProbe)
                        }
                    }
                    if (exportResult.isNotBlank()) Text(exportResult)
                    if (logsExpanded) entries.takeLast(20).asReversed().forEach { entry ->
                        Text(entry.formatExportLine(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth(), color = colors.surfaceContainerLow,
        contentColor = colors.onSurface,
        shape = MaterialTheme.shapes.medium, border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = colors.primary)
            content()
        }
    }
}
