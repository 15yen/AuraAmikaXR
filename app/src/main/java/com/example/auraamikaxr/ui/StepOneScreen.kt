package com.example.auraamikaxr.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.xr.compose.platform.LocalSession
import androidx.xr.compose.platform.LocalSpatialCapabilities
import androidx.xr.compose.platform.LocalSpatialConfiguration
import androidx.xr.compose.subspace.SpatialPanel
import androidx.xr.compose.subspace.layout.SubspaceModifier
import androidx.xr.compose.subspace.layout.height
import androidx.xr.compose.subspace.layout.movable
import androidx.xr.compose.subspace.layout.offset
import androidx.xr.compose.subspace.layout.width
import androidx.xr.scenecore.scene
import com.example.auraamikaxr.BuildConfig
import com.example.auraamikaxr.audio.AudioRoute
import com.example.auraamikaxr.audio.AudioSessionController
import com.example.auraamikaxr.audio.MicPhase
import com.example.auraamikaxr.avatar.AvatarController
import com.example.auraamikaxr.avatar.AvatarFraming
import com.example.auraamikaxr.avatar.AvatarWebStage
import com.example.auraamikaxr.avatar.FramingPreset
import com.example.auraamikaxr.avatar.WebViewHost
import com.example.auraamikaxr.avatar.WebViewSlot
import com.example.auraamikaxr.diagnostics.DiagnosticCategory
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import com.example.auraamikaxr.diagnostics.DiagnosticReportExporter
import com.example.auraamikaxr.dialog.DialogController
import com.example.auraamikaxr.dialog.DialogConnection
import com.example.auraamikaxr.network.OpenAmikaHealth
import com.example.auraamikaxr.network.ServerEndpoint
import com.example.auraamikaxr.tracking.ArCoreConfigStatus
import com.example.auraamikaxr.tracking.SpatialParentTarget
import com.example.auraamikaxr.tracking.SpatialTrackingController
import com.example.auraamikaxr.ui.theme.AuraTheme
import com.example.auraamikaxr.vision.VisionContextController
import com.example.auraamikaxr.vision.VisionPhase
import com.example.auraamikaxr.xr.XrSessionController
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SETUP_SERVER = "設定で接続先の Base URL を保存してください。"

private data class ProbeRequest(val endpoint: ServerEndpoint, val spatial: Boolean)
private val navigationSaver = listSaver<WorkspaceNavigation, Any>(
    save = { listOf(it.page.name, it.visionVisible) },
    restore = { WorkspaceNavigation(WorkspacePage.valueOf(it[0] as String), it[1] as Boolean) },
)

@Composable
internal fun StepOneScreen(
    xr: XrSessionController,
    tracking: SpatialTrackingController,
    dialog: DialogController,
    vision: VisionContextController,
    audio: AudioSessionController,
    avatar: AvatarController,
    avatarStage: AvatarWebStage,
    logger: DiagnosticLogger,
    requestTrackingPermissions: () -> Unit,
    withNetworkPermission: ((Boolean) -> Unit) -> Unit,
    withCameraPermission: (() -> Unit) -> Unit,
    withMicPermission: (() -> Unit) -> Unit,
    canAccessLan: () -> Boolean,
    onEchoGateEnabled: (Boolean) -> Unit,
    onRecordingAudioEnabled: (Boolean) -> Unit,
) {
    val session = LocalSession.current
    val hasSpatialFeature = LocalSpatialConfiguration.current.hasXrSpatialFeature
    val capabilities = LocalSpatialCapabilities.current
    val spatial = capabilities.isSpatialUiEnabled
    val canPlaceAvatar = spatial && capabilities.isContent3dEnabled
    val xrState by xr.uiState.collectAsStateWithLifecycle()
    val trackingSnapshot = tracking.uiState.collectAsStateWithLifecycle()
    val trackingState by trackingSnapshot
    val parent = tracking.parentTarget.collectAsStateWithLifecycle()
    val entries by logger.entries.collectAsStateWithLifecycle()
    val dialogState by dialog.state.collectAsStateWithLifecycle()
    val visionState by vision.state.collectAsStateWithLifecycle()
    val micState by audio.mic.collectAsStateWithLifecycle()
    val playbackState by audio.playback.collectAsStateWithLifecycle()
    val micGate by audio.micGate.collectAsStateWithLifecycle()
    val audioRoute by audio.audioRoute.collectAsStateWithLifecycle()

    val app = LocalContext.current.applicationContext
    val prefs = remember(app) { app.getSharedPreferences("server", Context.MODE_PRIVATE) }
    var savedEndpoint by remember {
        mutableStateOf(ServerEndpoint.fromPreference(prefs.getString("base_url", null), BuildConfig.DEBUG))
    }
    var draftUrl by rememberSaveable { mutableStateOf(savedEndpoint?.baseUrl.orEmpty()) }
    var healthResult by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var navigation by rememberSaveable(stateSaver = navigationSaver) { mutableStateOf(WorkspaceNavigation()) }
    val hudPreferences = remember(app) { app.getSharedPreferences("workspace", Context.MODE_PRIVATE) }
    var mode by remember { mutableStateOf(WorkspaceMode.restore(hudPreferences.getString("mode", null))) }
    var companionPrefs by remember {
        mutableStateOf(CompanionPreferences(
            onRight = hudPreferences.getBoolean("avatar_right", false),
            edgePlacement = CompanionEdgePlacement.restore(
                hudPreferences.getString(CompanionEdgePlacement.PREFERENCE_KEY, null),
                legacyInset = hudPreferences.getBoolean("inset", false),
            ),
            captions = hudPreferences.getBoolean("captions", true),
            distance = CompanionDistance.restore(hudPreferences.getString(CompanionDistance.PREFERENCE_KEY, null)),
            avatarSize = CompanionAvatarSize.restore(hudPreferences.getString(CompanionAvatarSize.PREFERENCE_KEY, null)),
        ))
    }
    var hudShift by remember { mutableStateOf(HudShift()) }
    var framing by remember { mutableStateOf(AvatarFraming.restore(prefs.getString(AvatarFraming.PREF_KEY, null))) }
    var visionFeedback by remember { mutableStateOf<String?>(null) }
    var conversationInput by remember { mutableStateOf("") }
    var connectionFeedback by remember { mutableStateOf<String?>(null) }
    var transparent by rememberSaveable { mutableStateOf(false) }
    var probe by remember { mutableStateOf<ProbeRequest?>(null) }
    val probeSlot = remember(logger) {
        WebViewSlot { logger.info(DiagnosticCategory.WEBVIEW, "CLOSED", "/use") }
    }
    var avatarStatus by remember { mutableStateOf<String?>(null) }
    var avatarReload by remember { mutableStateOf(0) }
    var avatarLanAllowed by remember { mutableStateOf(canAccessLan()) }
    val followRequested = rememberSaveable { mutableStateOf(false) }
    var placementRevision by remember { mutableStateOf(0) }
    var webResult by remember { mutableStateOf("") }
    var exportResult by remember { mutableStateOf("") }
    var exporting by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val subtitle = remember(scope) { CompanionCaption(scope) }
    val subtitleText by subtitle.state.collectAsStateWithLifecycle()
    val health = remember(logger) { OpenAmikaHealth(logger) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val presentation = WorkspacePresentation(spatial, session != null, navigation.page, mode)
    val showAvatar = presentation.avatarVisible
    val showHud = presentation.companionVisible
    val forwardDistance = presentation.forwardDistanceMeters(companionPrefs.distance)
    val effectiveFraming = if (showHud) framing.copy(transparent = true) else framing
    val canFollow = remember(trackingSnapshot) {
        derivedStateOf {
            val snapshot = trackingSnapshot.value
            snapshot.arCoreConfigStatus == ArCoreConfigStatus.CONFIGURED && snapshot.deviceTrackingState == "TRACKING"
        }
    }
    val anchor = remember(parent, trackingSnapshot) {
        derivedStateOf {
            val snapshot = trackingSnapshot.value
            (parent.value as? SpatialParentTarget.WorldAnchor)?.anchor?.takeIf {
                snapshot.anchorSpaceState == "ANCHORED" && snapshot.anchorTrackingState != "STOPPED"
            }
        }
    }
    val placementStatus = remember(followRequested, canFollow, anchor) {
        derivedStateOf(structuralEqualityPolicy()) {
            val requested = followRequested.value
            WorkspacePlacementStatus(requested, resolveWorkspacePlacement(requested, canFollow.value, anchor.value != null))
        }
    }
    val placement = placementStatus.value

    LaunchedEffect(session, hasSpatialFeature) {
        xr.attachSession(session, hasSpatialFeature)
        tracking.attachSession(session)
    }
    LaunchedEffect(canPlaceAvatar, session) {
        tracking.onSpatial3dCapabilityChanged(canPlaceAvatar)
    }
    LaunchedEffect(navigation.probeActive) {
        dialog.setWebProbeActive(navigation.probeActive)
    }
    LaunchedEffect(showAvatar, placement, placementRevision, forwardDistance) {
        if (showAvatar) {
            logger.info(DiagnosticCategory.AVATAR, "AVATAR_PLACEMENT",
                "mode=${placement.actual.logMode}, requested=${placement.requestLabel}, panels=workspace, distance_m=$forwardDistance")
        }
    }
    LaunchedEffect(spatial) {
        if (spatial) navigation = navigation.enterFullSpace()
        if (probe?.spatial != spatial && probe != null) {
            probe = null
            webResult = "Space を切り替えました。続けるには /use を開いてください。"
        }
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_DESTROY) {
                avatarStage.close()
                probeSlot.close()
                if (probe != null) {
                    probe = null
                    webResult = "画面を離れたため /use を閉じました。"
                }
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            avatarStage.close()
            probeSlot.close()
        }
    }
    LaunchedEffect(resumed) {
        if (resumed) avatarLanAllowed = canAccessLan()
    }
    val avatarEndpoint = presentation.activeAvatarEndpoint(savedEndpoint, resumed, avatarLanAllowed)
    DisposableEffect(avatarEndpoint, avatarReload) {
        if (avatarEndpoint != null) {
            avatarStatus = null
            avatarStage.setFraming(effectiveFraming)
            avatarStage.open(avatarEndpoint) { avatarStatus = it }
        }
        onDispose { avatarStage.close() }
    }
    SideEffect { avatarStage.setFraming(effectiveFraming) }
    LaunchedEffect(avatarStage, avatar, audio) {
        combine(avatar.state, audio.rms) { frame, rms -> frame to rms }.collect { (frame, rms) ->
            avatarStage.render(frame, rms)
        }
    }
    LaunchedEffect(subtitle, dialog, audio) {
        combine(dialog.state, audio.playback, audio.mic, audio.micGate) { conversation, playback, mic, gate ->
            Triple(
                conversation,
                playback.busy,
                conversation.interimSpeech.takeIf { mic.phase == MicPhase.Recording && conversation.recognizing && !gate.closed }
                    .orEmpty(),
            )
        }.collect { (conversation, busy, partial) ->
            subtitle.update(conversation.turns, conversation.voiceOutput, busy, partial)
        }
    }
    LaunchedEffect(subtitle, showHud, companionPrefs.captions, resumed) {
        subtitle.setEnabled(showHud && companionPrefs.captions && resumed)
    }
    val visibleProbe = probe?.takeIf { resumed && navigation.probeActive && it.spatial == spatial }
    DisposableEffect(visibleProbe) {
        if (visibleProbe != null) {
            probeSlot.open { context ->
                createUseWebViewProbe(
                    context, visibleProbe.endpoint, transparent, logger,
                    onResult = { if (probe == visibleProbe) webResult = it },
                    onRendererGone = {
                        if (probe == visibleProbe) {
                            probeSlot.close()
                            probe = null
                            webResult = "WebView が終了しました。再度 /use を開いてください。"
                        }
                    },
                )
            }
        }
        onDispose { probeSlot.close() }
    }
    SideEffect {
        probeSlot.view?.setProbeTransparency(transparent)
    }

    fun withLanPermission(action: (Boolean) -> Unit) {
        withNetworkPermission { allowed ->
            avatarLanAllowed = allowed
            action(allowed)
        }
    }

    fun selectPage(page: WorkspacePage) {
        if (navigation.page == page) return
        dialog.cancelConversationStart()
        if (navigation.probeActive) probeSlot.close()
        probe = null
        if (page == WorkspacePage.Probe) vision.close("tab_change")
        dialog.setWebProbeActive(page == WorkspacePage.Probe)
        navigation = navigation.copy(page = page)
    }

    fun saveFraming(next: AvatarFraming) {
        framing = next
        avatarStage.setFraming(if (showHud) next.copy(transparent = true) else next)
        prefs.edit().putString(AvatarFraming.PREF_KEY, next.preferenceValue()).apply()
    }

    fun changeMode(next: WorkspaceMode) {
        if (mode == next) {
            navigation = navigation.copy(page = WorkspacePage.Chat)
            return
        }
        logger.info(DiagnosticCategory.XR_SESSION, "WORKSPACE_MODE_CHANGED", "from=${mode.name}, to=${next.name}")
        mode = next
        navigation = navigation.copy(page = WorkspacePage.Chat)
        hudPreferences.edit().putString("mode", next.name).apply()
    }

    fun saveCompanionPrefs(next: CompanionPreferences) {
        if (companionPrefs.onRight != next.onRight || companionPrefs.edgePlacement != next.edgePlacement ||
            companionPrefs.distance != next.distance || companionPrefs.avatarSize != next.avatarSize
        ) hudShift = HudShift()
        companionPrefs = next
        hudPreferences.edit().putBoolean("avatar_right", next.onRight)
            .putString(CompanionEdgePlacement.PREFERENCE_KEY, next.edgePlacement.preferenceValue)
            .putBoolean("captions", next.captions)
            .putString(CompanionDistance.PREFERENCE_KEY, next.distance.preferenceValue)
            .putString(CompanionAvatarSize.PREFERENCE_KEY, next.avatarSize.preferenceValue).apply()
    }

    fun recenter() {
        hudShift = HudShift()
        if (!placementStatus.value.followActive) tracking.placeOrRecenterInFrontOfUser()
        placementRevision++
    }

    fun toggleFollow() {
        val previous = placementStatus.value
        followRequested.value = !previous.followRequested
        val next = placementStatus.value
        logger.info(DiagnosticCategory.XR_SESSION, "WORKSPACE_PLACEMENT_TOGGLE",
            "requested=${next.requestLabel}, previous_actual=${previous.actual.logMode}, actual=${next.actual.logMode}")
        if (!next.followRequested && (canFollow.value || anchor.value == null)) {
            tracking.placeOrRecenterInFrontOfUser(reason = "follow_disabled")
        }
    }

    fun toggleConversation() {
        if (dialog.state.value.conversationPending || audio.mic.value.phase != MicPhase.Off) {
            dialog.finishConversation()
            return
        }
        val endpoint = savedEndpoint ?: run {
            selectPage(WorkspacePage.Settings)
            return
        }
        fun canStart() = navigation.operationsPage(spatial) == WorkspacePage.Chat && probe == null && savedEndpoint == endpoint
        connectionFeedback = null
        withLanPermission { allowed ->
            if (canStart()) {
                if (allowed) {
                    withMicPermission {
                        if (canStart()) dialog.startConversation(endpoint)
                    }
                } else {
                    connectionFeedback = "ローカルネットワークへのアクセスが許可されていません。"
                }
            }
        }
    }

    fun parseDraft(): ServerEndpoint? = try {
        ServerEndpoint.parse(draftUrl, BuildConfig.DEBUG)
    } catch (error: IllegalArgumentException) {
        healthResult = error.message.orEmpty()
        null
    }

    fun sendQuestion(text: String): Boolean {
        val currentVision = vision.state.value
        if (!dialog.state.value.canSend || currentVision.awaitingHandoff) return false
        val manualVision = !currentVision.autoEnabled && currentVision.phase == VisionPhase.Described
        if (!manualVision && !currentVision.autoEnabled && currentVision.active) vision.close("text_without_vision")
        if (!dialog.send(text)) return false
        if (manualVision) vision.afterQuestion(dialog.questionHandoff(dialog.state.value.turns.last().key))
        return true
    }

    val operationPage = navigation.operationsPage(spatial)
    val showVisionPane = navigation.showsVisionPane(spatial)
    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    fun setAutoVision(enabled: Boolean) {
        if (enabled && savedEndpoint == null) {
            selectPage(WorkspacePage.Settings)
            return
        }
        visionFeedback = null
        vision.setAutoEnabled(enabled)
        if (enabled && !vision.state.value.permissionGranted) withCameraPermission { }
    }
    val visionContent: @Composable () -> Unit = {
        VisionControls(
            state = visionState,
            feedback = if (savedEndpoint == null) SETUP_SERVER else visionFeedback,
            dialogReady = dialogState.connection == DialogConnection.Ready,
            onCapture = capture@{
                val endpoint = savedEndpoint ?: return@capture selectPage(WorkspacePage.Settings)
                visionFeedback = null
                withLanPermission { allowed ->
                    if (navigation.canCapture(spatial)) {
                        if (allowed) {
                            withCameraPermission {
                                if (navigation.canCapture(spatial) && savedEndpoint == endpoint) vision.capture(endpoint)
                            }
                        } else {
                            visionFeedback = "ローカルネットワークへのアクセスが許可されていません。"
                        }
                    }
                }
            },
            onClose = { visionFeedback = null; vision.stopSharing() },
            onKeepWarm = vision::setKeepWarm,
            onAutoEnabled = ::setAutoVision,
        )
    }
    val content: @Composable () -> Unit = {
        when (operationPage) {
            WorkspacePage.Chat -> Column(
                Modifier.fillMaxSize().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ChatHeader(
                    state = dialogState,
                    feedback = if (savedEndpoint == null) SETUP_SERVER else connectionFeedback,
                    onConnect = connect@{
                        val endpoint = savedEndpoint ?: return@connect selectPage(WorkspacePage.Settings)
                        connectionFeedback = null
                        withLanPermission { allowed ->
                            if (navigation.operationsPage(spatial) == WorkspacePage.Chat && probe == null && savedEndpoint == endpoint) {
                                if (allowed) dialog.connect(endpoint)
                                else connectionFeedback = "ローカルネットワークへのアクセスが許可されていません。"
                            }
                        }
                    },
                    onDisconnect = {
                        vision.close("dialog_disconnect")
                        dialog.disconnect()
                    },
                ) {
                    if (spatial) {
                        WorkspaceToolbar(
                            visionVisible = showVisionPane,
                            autoVisionActive = visionState.autoActive,
                            onToggleVision = { navigation = navigation.toggleVision() },
                            canPlace = session != null,
                            placement = placementStatus.value,
                            onRecenter = ::recenter,
                            onToggleFollow = ::toggleFollow,
                            framing = framing,
                            onFraming = ::saveFraming,
                            onSettings = { selectPage(WorkspacePage.Settings) },
                            onCompanion = { changeMode(WorkspaceMode.COMPANION_HUD) },
                        )
                    } else if (visionState.autoActive) {
                        StatusPill("自動共有中", MaterialTheme.colorScheme.primary)
                    }
                }
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (showVisionPane) {
                        Surface(
                            Modifier.width(WorkspacePanelLayout.VISION_WIDTH_DP.dp).fillMaxHeight(),
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ) { visionContent() }
                        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        ConversationPage(
                            state = dialogState,
                            input = conversationInput,
                            onInput = { conversationInput = it },
                            vision = visionState,
                            mic = micState,
                            playback = playbackState,
                            micGateClosed = micGate.closed,
                            micLevel = audio.micLevel,
                            rms = audio.rms,
                            onVoiceOutput = dialog::setVoiceOutput,
                            onMicToggle = ::toggleConversation,
                            onStopPlayback = dialog::stopPlayback,
                            onSend = { if (sendQuestion(conversationInput)) conversationInput = "" },
                            visionBesideChat = showVisionPane,
                        )
                    }
                }
            }
            WorkspacePage.Vision -> visionContent()
            WorkspacePage.Probe -> Column(Modifier.fillMaxSize()) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PanelIconButton(PanelIcon.Back, "設定・診断へ戻る", onClick = { selectPage(WorkspacePage.Settings) })
                            Text("/use 検証", style = MaterialTheme.typography.titleLarge)
                        }
                        Text(savedEndpoint?.baseUrl ?: SETUP_SERVER, style = MaterialTheme.typography.bodySmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PanelButton(
                                label = "/use を開く",
                                onClick = open@{
                                    val endpoint = savedEndpoint ?: return@open
                                    withLanPermission { allowed ->
                                        if (allowed && savedEndpoint == endpoint && navigation.probeActive && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                                            dialog.setWebProbeActive(true)
                                            webResult = "/use を読み込んでいます…"
                                            probe = ProbeRequest(endpoint, spatial)
                                        } else if (!allowed) {
                                            webResult = "ローカルネットワークへのアクセスが許可されていません。"
                                        }
                                    }
                                },
                                enabled = probe == null && savedEndpoint != null,
                                primary = true,
                            )
                            PanelButton("閉じる", onClick = { probe = null; webResult = "/use を閉じました。" },
                                enabled = probe != null)
                            LabeledSwitch("透過背景", transparent) { transparent = it }
                        }
                        if (webResult.isNotEmpty()) Text(webResult)
                    }
                }
                if (visibleProbe != null) {
                    Box(Modifier.fillMaxWidth().weight(1f).background(if (transparent) Color.Transparent else Color(0xFF121926))) {
                        if (transparent) {
                            Box(Modifier.align(Alignment.BottomStart).padding(12.dp).size(32.dp).background(Color(0xFF27D2AA)))
                        }
                        WebViewHost(probeSlot, Modifier.fillMaxSize())
                    }
                }
            }
            WorkspacePage.Settings -> SettingsPage(
                spatial = spatial,
                autoVisionActive = visionState.autoActive,
                companion = companionPrefs,
                onCompanionPreferences = ::saveCompanionPrefs,
                echoGateEnabled = micGate.enabled,
                onEchoGateEnabled = onEchoGateEnabled,
                recordingAudioEnabled = audioRoute == AudioRoute.MediaCapture,
                onRecordingAudioEnabled = onRecordingAudioEnabled,
                xrState = xrState,
                trackingState = trackingState,
                entries = entries,
                draftUrl = draftUrl,
                onUrlChange = { draftUrl = it; healthResult = "" },
                healthResult = healthResult,
                checking = checking,
                serverConfigured = savedEndpoint != null,
                onSaveUrl = {
                    parseDraft()?.let { endpoint ->
                        if (savedEndpoint?.baseUrl != endpoint.baseUrl) {
                            vision.close("server_changed")
                            dialog.disconnect("server_changed")
                            savedEndpoint = endpoint
                            connectionFeedback = null
                            visionFeedback = null
                        }
                        draftUrl = endpoint.baseUrl
                        prefs.edit().putString("base_url", endpoint.baseUrl).apply()
                        healthResult = "接続先を保存しました。"
                    }
                },
                onCheckHealth = {
                    parseDraft()?.let { endpoint ->
                        withLanPermission { allowed ->
                            if (allowed) {
                                checking = true
                                healthResult = "GET /health を確認しています…"
                                scope.launch {
                                    try { healthResult = health.check(endpoint) }
                                    finally { checking = false }
                                }
                            } else {
                                healthResult = "ローカルネットワークへのアクセスが許可されていません。"
                            }
                        }
                    }
                },
                onPermission = requestTrackingPermissions,
                canRecenter = canPlaceAvatar,
                onRecenter = ::recenter,
                onSpaceToggle = { if (spatial) xr.requestHomeSpace() else xr.requestFullSpace() },
                onBack = { selectPage(WorkspacePage.Chat) },
                framing = framing,
                onFraming = ::saveFraming,
                avatarStatus = if (savedEndpoint == null) SETUP_SERVER else avatarStatus,
                onAvatarRecovery = when {
                    savedEndpoint == null -> null
                    spatial && !avatarLanAllowed -> ({ withLanPermission { } })
                    spatial && avatarStatus != null -> ({ avatarReload++ })
                    else -> null
                },
                avatarRecoveryLabel = if (avatarLanAllowed) "Live2D を再読込" else "Live2D の LAN 接続を許可",
                onOpenProbe = if (BuildConfig.DEBUG) ({ selectPage(WorkspacePage.Probe) }) else null,
                exportResult = exportResult,
                exporting = exporting,
                onExport = {
                    exporting = true
                    val report = DiagnosticReportExporter.format(
                        xrState, trackingState, entries, vision = visionState, mic = micState, playback = playbackState,
                    )
                    scope.launch {
                        try {
                            val file = withContext(Dispatchers.IO) {
                                DiagnosticReportExporter.save(app.getExternalFilesDir(null) ?: app.filesDir, report)
                            }
                            exportResult = "保存しました · ${file.name}"
                            logger.info(DiagnosticCategory.DIAGNOSTICS, "EXPORT_SAVED", file.name)
                        } catch (_: IOException) {
                            exportResult = "診断ログを保存できませんでした。"
                            logger.warn(DiagnosticCategory.DIAGNOSTICS, "EXPORT_FAILED", "io")
                        } finally {
                            exporting = false
                        }
                    }
                },
            )
        }
    }

    if (spatial && session != null) {
        val panelWidth = if (navigation.probeActive) 800 else WorkspacePanelLayout.dashboardWidthDp(showVisionPane)
        val panelHeight = if (navigation.probeActive) 655 else WorkspacePanelLayout.DASHBOARD_HEIGHT_DP
        val density = LocalDensity.current
        val hudLayout = remember(session, density, companionPrefs) {
            runCatching {
                val scene = session.scene
                val dpPerMeter = scene.virtualPixelDensity.pixelsPerMeter / density.density
                CompanionLayout(companionPrefs, dpPerMeter)
            }.getOrElse { CompanionLayout(companionPrefs) }
        }
        val sharedShift = hudLayout.clamp(hudShift)
        LaunchedEffect(session, density) {
            runCatching {
                val scene = session.scene
                val box = scene.activitySpace.recommendedContentBoxInFullSpace
                val extent = box.max - box.min
                val dpPerMeter = scene.virtualPixelDensity.pixelsPerMeter / density.density
                val recommended = "${(extent.x * dpPerMeter).roundToInt()}x${(extent.y * dpPerMeter).roundToInt()}"
                logger.info(DiagnosticCategory.AVATAR, "WORKSPACE_BOUNDS",
                    "recommended_dp=$recommended, dp_per_meter=${dpPerMeter.roundToInt()}, " +
                        "app_max_dp=${WorkspacePanelLayout.MAX_WIDTH_DP}x${WorkspacePanelLayout.MAX_HEIGHT_DP}")
            }
        }
        fun reportSize(panel: String, size: IntSize) {
            val width = (size.width / density.density).roundToInt()
            val height = (size.height / density.density).roundToInt()
            logger.debug(DiagnosticCategory.AVATAR, "WORKSPACE_PANEL_SIZE", "panel=$panel, size_dp=${width}x$height")
        }
        // Open toward the left so the conversation pane keeps its position.
        val panelCenter = if (navigation.probeActive) 0 else WorkspacePanelLayout.dashboardCenterDp(panelWidth)
        val panelPlacement = if (navigation.probeActive) WorkspacePlacement.ActivitySpace else placement.actual
        val avatarMove = rememberPanelMovePolicy("avatar", panelPlacement, logger)
        val hudMove = rememberCompanionMovePolicy(hudLayout, sharedShift) { hudShift = it }
        val dashboardMove = rememberPanelMovePolicy(if (navigation.probeActive) "use_probe" else "dashboard", panelPlacement, logger)
        WorkspaceSubspace(
            placement = panelPlacement,
            anchor = anchor.value,
            recenterRevision = placementRevision,
            forwardDistanceMeters = forwardDistance,
        ) {
            if (showAvatar && savedEndpoint != null) {
                AvatarSpatialPanel(
                    avatarStage.slot,
                    if (showHud) hudMove else avatarMove,
                    hudLayout.avatar.shifted(sharedShift).takeIf { showHud },
                ) { reportSize("avatar", it) }
            }
            if (showHud) {
                if (companionPrefs.captions && resumed) {
                    CompanionCaptionPanel(subtitleText, hudLayout, sharedShift, subtitle::updateReadingPosition)
                }
                CompanionControlsPanel(
                    layout = hudLayout,
                    shift = sharedShift,
                    connection = dialogState.connection,
                    mic = micState.phase,
                    conversationPending = dialogState.conversationPending,
                    micMuted = micGate.closed,
                    ttsBusy = playbackState.busy,
                    ttsPlaying = playbackState.playing != null,
                    autoEnabled = visionState.autoEnabled,
                    autoActive = visionState.autoActive,
                    placement = placement,
                    error = listOf(
                        dialogState.connection.name.takeIf {
                            dialogState.connection == DialogConnection.Error || dialogState.connection == DialogConnection.Occupied
                        },
                        visionState.detail.takeIf { visionState.phase == VisionPhase.Error },
                        connectionFeedback, micState.error, playbackState.errorCode, avatarStatus,
                    ),
                    onConversation = ::toggleConversation,
                    onStop = dialog::stopPlayback,
                    onAutoVision = { setAutoVision(!vision.state.value.autoEnabled) },
                    onPlacement = ::toggleFollow,
                    onRecenter = ::recenter,
                    onDashboard = { changeMode(WorkspaceMode.DASHBOARD) },
                )
            } else {
                SpatialPanel(
                    SubspaceModifier.offset(x = panelCenter.dp).width(panelWidth.dp).height(panelHeight.dp)
                        .movable(movePolicy = dashboardMove),
                ) {
                    AuraTheme {
                        if (navigation.probeActive) {
                            content()
                        } else {
                            val textDensity = LocalDensity.current.run {
                                Density(this.density, fontScale * WorkspacePanelLayout.TEXT_SCALE)
                            }
                            CompositionLocalProvider(LocalDensity provides textDensity) {
                                PanelSurface(Modifier.fillMaxSize().onSizeChanged { reportSize("dashboard", it) }, content = content)
                            }
                        }
                    }
                }
            }
        }
    } else {
        Column(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().imePadding(),
        ) {
            Box(Modifier.fillMaxWidth().weight(1f)) { content() }
            if (!keyboardVisible) {
                NavigationBar(
                    modifier = Modifier.height(68.dp),
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    tonalElevation = 0.dp,
                ) {
                    listOf(
                        Triple(WorkspacePage.Chat, PanelIcon.Chat, "会話・音声"),
                        Triple(WorkspacePage.Vision, PanelIcon.Vision, "Vision"),
                        Triple(WorkspacePage.Settings, PanelIcon.Settings, "設定・診断"),
                    ).forEach { (page, icon, label) ->
                        NavigationBarItem(
                            selected = operationPage == page || (page == WorkspacePage.Settings && navigation.probeActive),
                            onClick = { selectPage(page) },
                            icon = { Glyph(icon) },
                            label = { Text(label) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkspaceToolbar(
    visionVisible: Boolean,
    autoVisionActive: Boolean,
    onToggleVision: () -> Unit,
    canPlace: Boolean,
    placement: WorkspacePlacementStatus,
    onRecenter: () -> Unit,
    onToggleFollow: () -> Unit,
    framing: AvatarFraming,
    onFraming: (AvatarFraming) -> Unit,
    onSettings: () -> Unit,
    onCompanion: () -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        PanelButton(if (autoVisionActive) "Vision · 自動共有中" else "Vision", onToggleVision,
            icon = PanelIcon.Vision, selected = visionVisible || autoVisionActive,
            tooltip = if (visionVisible) "Vision ペインを隠す" else "Vision ペインを表示する")
        PanelButton("正面へ", onRecenter, icon = PanelIcon.Recenter, enabled = canPlace,
            tooltip = "Amika と操作パネルを目の前に戻す")
        PanelButton(placement.label, onToggleFollow, icon = placement.icon, enabled = canPlace,
            selected = placement.followActive, tooltip = placement.hint)
        Box {
            var expanded by remember { mutableStateOf(false) }
            PanelButton("表示サイズ", onClick = { expanded = true }, icon = PanelIcon.Framing,
                tooltip = "表示範囲を選ぶ · ${framing.preset.label}")
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                FramingPreset.entries.forEach { preset ->
                    val selected = preset == framing.preset
                    DropdownMenuItem(
                        text = { Text(preset.label, color = MaterialTheme.colorScheme.onSurface) },
                        onClick = {
                            if (!selected) onFraming(framing.withPreset(preset))
                            expanded = false
                        },
                        modifier = Modifier.semantics { this.selected = selected },
                    )
                }
            }
        }
        PanelButton("設定", onSettings, icon = PanelIcon.Settings, tooltip = "接続先・XR・診断を開く")
        PanelButton("生活モード", onCompanion, icon = PanelIcon.Expand, tooltip = "会話を続けたまま生活モードへ戻る")
    }
}
