package app.aaps.ui.compose.overview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.data.model.ActiveSceneState
import app.aaps.core.data.model.RM
import app.aaps.core.data.model.TT
import app.aaps.core.interfaces.overview.SmbState
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.ui.compose.LocalClientRole
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.platform.testTag
import app.aaps.ui.compose.overview.chips.InsulinNowChip
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Row
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.LocalConfig
import app.aaps.core.ui.compose.navigation.NavigationRequest
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.ui.compose.main.TempTargetChipState
import app.aaps.ui.compose.overview.chips.InsulinNowUiState
import app.aaps.ui.compose.main.VersionOverlay
import app.aaps.ui.compose.manageSheet.ManageViewModel
import app.aaps.ui.compose.overview.aapsClient.AapsClientStatusCard
import app.aaps.ui.compose.overview.chips.ChipsViewModel
import app.aaps.ui.compose.overview.chips.spokenText
import app.aaps.ui.compose.overview.graphs.GraphViewModel
import app.aaps.ui.compose.overview.graphs.GraphsSection
import app.aaps.ui.compose.overview.statusLights.StatusViewModel
import app.aaps.ui.compose.scenes.ActiveSceneBanner

@Composable
fun OverviewScreenStacked(
    profileName: String,
    isProfileModified: Boolean,
    profileProgress: Float,
    sceneRunning: Boolean = false,
    tempTargetText: String,
    tempTargetState: TempTargetChipState,
    tempTargetProgress: Float,
    tempTargetReason: TT.Reason?,
    runningMode: RM.Mode?,
    runningModeText: String,
    runningModeRemaining: String,
    runningModeSceneManaged: Boolean = false,
    insulinNow: InsulinNowUiState = InsulinNowUiState(),
    smbState: SmbState,
    isSimpleMode: Boolean,
    graphViewModel: GraphViewModel,
    chipsViewModel: ChipsViewModel,
    manageViewModel: ManageViewModel,
    statusViewModel: StatusViewModel,
    statusLightsDef: PreferenceSubScreenDef,
    onNavigate: (NavigationRequest) -> Unit,
    onTbrChipClick: () -> Unit,
    onIobChipClick: () -> Unit,
    paddingValues: PaddingValues,
    activeSceneState: ActiveSceneState? = null,
    sceneExpired: Boolean = false,
    activeSceneChainTargetName: String? = null,
    onEndScene: () -> Unit = {},
    onOpenScenes: () -> Unit = {},
    onDismissScene: () -> Unit = {},
    endSceneEnabled: Boolean = true,
    commandsAllowed: Boolean = true,
    formatDuration: (Long) -> String = { ms -> "${(ms / 60000L).toInt()}m" },
    /** The "time to eat" bar, under the scene bar. */
    eatReminderBanner: @Composable () -> Unit = {},
    /** Height of the bars drawn over the content in preview mode (a short window, e.g. split screen); added to the end space. */
    overlaidBarsHeight: Dp = 0.dp,
    /** Progress of the IOB / graph calculation, 100 when done. Shown as a thin ring inside the BG ring. */
    calcProgress: Int = 100,
    /**
     * The menu and the settings buttons while the top bar is hidden: left and right of the profile pill. Null
     * while the bar shows.
     */
    compactTopBar: CompactTopBar? = null,
    modifier: Modifier = Modifier,
    detailedOverview: @Composable () -> Unit = {},
    detailedOverviewEnabled: Boolean = false,
    overviewSources: OverviewSources = OverviewSources(),
    pumpActivity: String? = null,
    nativeHeader: Boolean = false
) {
    val config = LocalConfig.current
    val bgInfoState by graphViewModel.bgInfoState.collectAsStateWithLifecycle()
    val sensitivityUiState by chipsViewModel.sensitivityUiState.collectAsStateWithLifecycle()
    val iobUiState by chipsViewModel.iobUiState.collectAsStateWithLifecycle()
    val cobUiState by chipsViewModel.cobUiState.collectAsStateWithLifecycle()
    val statusState by statusViewModel.uiState.collectAsStateWithLifecycle()

    val apex = detailedOverviewEnabled && !config.AAPSCLIENT
    val compact = apex && !nativeHeader
    var showTools by rememberSaveable(apex, nativeHeader) { mutableStateOf(false) }
    val clientRole = LocalClientRole.current
    val canChangeTarget = commandsAllowed && tempTargetText.isNotEmpty() && clientRole.allows(ElementType.TEMP_TARGET_MANAGEMENT.role)
    val canChangeMode = commandsAllowed && clientRole.allows(ElementType.RUNNING_MODE.role)
    val targetAction: (() -> Unit)? = if (canChangeTarget) {
        {
            if (sceneRunning && tempTargetReason != TT.Reason.HYPOGLYCEMIA) onOpenScenes()
            else onNavigate(NavigationRequest.Element(ElementType.TEMP_TARGET_MANAGEMENT))
        }
    } else null
    val modeAction: (() -> Unit)? = if (canChangeMode) {
        { onNavigate(NavigationRequest.Element(ElementType.RUNNING_MODE)) }
    } else null
    var statusExpanded by rememberSaveable { mutableStateOf(false) }

    // BG, the chips, the client card and the status lights stay at the top; only the graphs scroll, so
    // all the state stays in view while the graphs are read. That needs height, see PINNED_LAYOUT_MIN_HEIGHT:
    // in a short window everything scrolls together. Measured outside the padding, so showing and hiding
    // the top bar does not switch it. Above them the version has its own line, so it is not drawn over BG.
    // With the compact header (a large font) everything scrolls too: that header is tall, and pinned it
    // left the graphs only a strip.
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val layout = headerLayout(maxWidth, insulinNow, tempTargetText, sensitivityUiState)
        val tallHeader = layout == HeaderLayout.UNDER_BG
        // The pinned part grows with the font, the window does not
        val pinned = !apex && !tallHeader && maxHeight >= PINNED_LAYOUT_MIN_HEIGHT * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val scrollState = rememberScrollState()
        ScrollToTopOnStart(scrollState, enabled = !pinned)
        val graphs: @Composable () -> Unit = {
            if (!apex || showTools) detailedOverview()
            GraphsSection(
                graphViewModel = graphViewModel, isSimpleMode = isSimpleMode, iobText = iobUiState.text, cobText = cobUiState.spokenText(),
                showOverviewLegend = detailedOverviewEnabled,
                overviewTarget = if (apex) tempTargetText else "",
                onOverviewTools = if (apex) ({ showTools = !showTools }) else null,
                toolsOpen = showTools,
                overlaidBarsHeight = overlaidBarsHeight
            )
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .then(if (apex) Modifier.background(apexPalette().backdrop) else Modifier)
                .then(if (pinned) Modifier else Modifier.verticalScroll(scrollState))
        ) {
            // The version above the content, in its own line, so it is not drawn over BG
            Box(modifier = Modifier.fillMaxWidth()) {
                VersionOverlay(modifier = Modifier.align(Alignment.CenterEnd))
            }
            ActiveSceneBanner(
                activeState = activeSceneState,
                expired = sceneExpired,
                chainTargetName = activeSceneChainTargetName,
                onEndClick = onEndScene,
                onClick = onOpenScenes,
                onDismiss = onDismissScene,
                endEnabled = endSceneEnabled,
                formatDuration = formatDuration
            )
            eatReminderBanner()
            if (compact) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp).testTag("apex-portrait"),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    compactTopBar?.let { bar ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            CompactMenuButton(bar.onMenuClick)
                            CompactSettingsButton(bar.onSettingsClick)
                        }
                    }
                    ApexHeader(graphViewModel, chipsViewModel, tempTargetText, tempTargetState, overviewSources.info,
                        targetAction, onIobChipClick, null, calcProgress)
                    overviewSources.glucoseWarning?.takeIf { it.isNotBlank() }?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    }
                    // Keep the current mode, any pause and the insulin actually reported visible.
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        if (runningModeText.isNotBlank()) {
                            TextButton(onClick = { modeAction?.invoke() }, enabled = modeAction != null, modifier = Modifier.weight(1f)) {
                                Text(listOf(runningModeText, runningModeRemaining).filter { it.isNotBlank() }.joinToString(" "))
                            }
                        }
                        InsulinNowChip(insulinNow.direction, insulinNow.rateText, insulinNow.smbText, onTbrChipClick)
                    }
                }
            } else {
                // Right under the version line: the pill, then BG, the first thing looked at
                OverviewHeader(
                    layout = layout,
                    runningMode = runningMode,
                    runningModeText = runningModeText,
                    runningModeRemaining = runningModeRemaining,
                    runningModeSceneManaged = runningModeSceneManaged,
                    smbState = smbState,
                    profileName = profileName,
                    isProfileModified = isProfileModified,
                    profileProgress = profileProgress,
                    sceneRunning = sceneRunning,
                    tempTargetText = tempTargetText,
                    tempTargetState = tempTargetState,
                    tempTargetProgress = tempTargetProgress,
                    tempTargetReason = tempTargetReason,
                    onOpenScenes = onOpenScenes,
                    insulinNow = insulinNow,
                    iobUiState = iobUiState,
                    cobUiState = cobUiState,
                    sensitivityUiState = sensitivityUiState,
                    onNavigate = onNavigate,
                    onTbrChipClick = onTbrChipClick,
                    onIobChipClick = onIobChipClick,
                    commandsAllowed = commandsAllowed,
                    updateProgress = updateProgressOf(calcProgress),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp, bottom = 8.dp),
                    horizontalPadding = 8.dp,
                    compactTopBar = compactTopBar,
                    bg = {
                        BgInfoSection(
                            bgInfo = bgInfoState.bgInfo,
                            timeAgoText = bgInfoState.timeAgoText,
                            updateProgress = updateProgressOf(calcProgress),
                            ringArc = bgRingArc(runningMode)
                        )
                    }
                )

            }
            if (apex) {
                Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 7.dp).testTag("apex-devices"),
                    verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    ActivityPanel()
                    WatchObservations(graphViewModel)
                    ApexDeviceRow(statusViewModel, graphViewModel, overviewSources, runningModeText, profileName, insulinNow.rateText, pumpActivity,
                        onProfile = { onNavigate(NavigationRequest.Element(ElementType.PROFILE_MANAGEMENT)) }, onMode = modeAction)
                    ForecastPanel(graphViewModel, overviewSources.info)
                }
            }
            // On a client, the client status card comes before the status lights
            if (config.AAPSCLIENT) {
                val nsClientStatus by graphViewModel.nsClientStatusFlow.collectAsStateWithLifecycle()
                val flavorTint = when {
                    config.AAPSCLIENT3 -> AapsTheme.generalColors.flavorClient3Tint
                    config.AAPSCLIENT2 -> AapsTheme.generalColors.flavorClient2Tint
                    else               -> AapsTheme.generalColors.flavorClient1Tint
                }
                AapsClientStatusCard(
                    statusData = nsClientStatus,
                    flavorTint = flavorTint
                )
            }

            if (!apex || showTools) OverviewStatusSection(
                sensorStatus = statusState.sensorStatus,
                insulinStatus = statusState.insulinStatus,
                cannulaStatus = statusState.cannulaStatus,
                batteryStatus = statusState.batteryStatus,
                showFill = statusState.showFill,
                showPumpBatteryChange = statusState.showPumpBatteryChange,
                commandsAllowed = commandsAllowed,
                onNavigate = onNavigate,
                statusLightsDef = statusLightsDef,
                expanded = statusExpanded,
                onExpandedChange = { statusExpanded = it }
            )

            if (pinned) {
                // Only the graphs scroll
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(scrollState)
                ) {
                    graphs()
                }
            } else {
                graphs()
            }
        }
    }
}

/**
 * Least height of the whole overview area, also under the top and bottom bars, for BG, the chips and the
 * status lights to stay at the top while only the graphs scroll. Phones in portrait have it. Landscape
 * that is too narrow for two columns and split screen do not: there the pinned part left the graphs
 * almost no room, so the whole overview scrolls. At the normal font: with a larger one the pinned part is
 * higher, so the least height grows with the font. At font 2.0 it squeezed the status lights in a 638 dp
 * window.
 */
private val PINNED_LAYOUT_MIN_HEIGHT = 600.dp

