package app.voxa.dictation.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.voxa.dictation.*
import app.voxa.dictation.R
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.max
import kotlin.math.roundToInt

enum class VoxaTab(val label: String, val shortLabel: String, val icon: ImageVector) {
    HOME("Home", "Home", Icons.Outlined.Home),
    HISTORY("History", "History", Icons.Outlined.History),
    STYLE("Style", "Style", Icons.Outlined.AutoAwesome),
    WORDS("Words & Snippets", "Words", Icons.Outlined.MenuBook),
    SETTINGS("Settings", "Settings", Icons.Outlined.Tune)
}

private data class StyleModeInfo(
    val id: String,
    val title: String,
    val desc: String
)

private val STYLE_MODES = listOf(
    StyleModeInfo("clean", "Clean", "Removes fillers, fixes grammar & punctuation"),
    StyleModeInfo("email", "Email", "Polished greeting, concise body & sign-off"),
    StyleModeInfo("chat", "Chat", "Natural, punchy, casual messaging tone"),
    StyleModeInfo("prompt", "AI Prompt", "Structured, clear instructions for LLMs"),
    StyleModeInfo("notes", "Notes", "Crisp bullet points & action items"),
    StyleModeInfo("custom", "Custom", "Follows your custom system instruction"),
    StyleModeInfo("raw", "Raw", "Exact transcript with zero AI edits")
)

@Composable
fun VoxaApp(
    state: VoxaState,
    perms: VoxaPermissions,
    phase: String,
    statusText: String,
    liveText: String?,
    amplitude: Float,
    logs: List<String>,
    actions: VoxaHostActions,
    onMutateState: ((VoxaState) -> Unit) -> Unit
) {
    var activeTab by remember { mutableStateOf(VoxaTab.HOME) }

    val onUpdateConfig: ((VoxaConfig) -> Unit) -> Unit = { block ->
        onMutateState { st -> block(st.cfg) }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(VoxaColors.Bg)
            .windowInsetsPadding(WindowInsets.systemBars)
    ) {
        val isWide = maxWidth >= 680.dp

        if (isWide) {
            Row(modifier = Modifier.fillMaxSize()) {
                VoxaSidebar(
                    activeTab = activeTab,
                    onSelect = { activeTab = it },
                    perms = perms,
                    phase = phase,
                    actions = actions
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .background(VoxaColors.Bg),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Box(modifier = Modifier.widthIn(max = 840.dp).fillMaxSize()) {
                        VoxaTabContent(
                            activeTab = activeTab,
                            state = state,
                            perms = perms,
                            phase = phase,
                            statusText = statusText,
                            liveText = liveText,
                            amplitude = amplitude,
                            logs = logs,
                            actions = actions,
                            onUpdateConfig = onUpdateConfig,
                            onMutateState = onMutateState,
                            onNavigate = { activeTab = it }
                        )
                    }
                }
            }
        } else {
            Scaffold(
                containerColor = VoxaColors.Bg,
                topBar = {
                    VoxaCompactTopBar(
                        perms = perms,
                        phase = phase,
                        actions = actions
                    )
                },
                bottomBar = {
                    VoxaBottomBar(
                        activeTab = activeTab,
                        onSelect = { activeTab = it }
                    )
                }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    VoxaTabContent(
                        activeTab = activeTab,
                        state = state,
                        perms = perms,
                        phase = phase,
                        statusText = statusText,
                        liveText = liveText,
                        amplitude = amplitude,
                        logs = logs,
                        actions = actions,
                        onUpdateConfig = onUpdateConfig,
                        onMutateState = onMutateState,
                        onNavigate = { activeTab = it }
                    )
                }
            }
        }
    }
}

@Composable
private fun VoxaTabContent(
    activeTab: VoxaTab,
    state: VoxaState,
    perms: VoxaPermissions,
    phase: String,
    statusText: String,
    liveText: String?,
    amplitude: Float,
    logs: List<String>,
    actions: VoxaHostActions,
    onUpdateConfig: ((VoxaConfig) -> Unit) -> Unit,
    onMutateState: ((VoxaState) -> Unit) -> Unit,
    onNavigate: (VoxaTab) -> Unit
) {
    when (activeTab) {
        VoxaTab.HOME -> HomeScreen(
            state = state,
            perms = perms,
            phase = phase,
            statusText = statusText,
            liveText = liveText,
            amplitude = amplitude,
            actions = actions,
            onNavigate = onNavigate
        )
        VoxaTab.HISTORY -> HistoryScreen(
            state = state,
            actions = actions,
            onDeleteEntry = { idx ->
                onMutateState { st ->
                    if (idx in st.hist.indices) st.hist.removeAt(idx)
                }
            },
            onClearAll = {
                onMutateState { st -> st.hist.clear() }
            }
        )
        VoxaTab.STYLE -> StyleScreen(
            state = state,
            perms = perms,
            actions = actions,
            onUpdateConfig = onUpdateConfig
        )
        VoxaTab.WORDS -> WordsSnippetsScreen(
            state = state,
            actions = actions,
            onMutateState = onMutateState
        )
        VoxaTab.SETTINGS -> SettingsScreen(
            state = state,
            perms = perms,
            logs = logs,
            actions = actions,
            onUpdateConfig = onUpdateConfig
        )
    }
}

@Composable
private fun VoxaSidebar(
    activeTab: VoxaTab,
    onSelect: (VoxaTab) -> Unit,
    perms: VoxaPermissions,
    phase: String,
    actions: VoxaHostActions
) {
    Column(
        modifier = Modifier
            .width(232.dp)
            .fillMaxHeight()
            .background(VoxaColors.SidebarBg)
            .border(width = 1.dp, color = VoxaColors.Border)
            .padding(horizontal = 14.dp, vertical = 18.dp)
    ) {
        // Brand Header
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
        ) {
            Image(
                painter = painterResource(R.drawable.ic_voxa),
                contentDescription = "Voxa",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
            )
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Voxa",
                        color = VoxaColors.Ink,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Surface(
                        color = VoxaColors.PinkDim,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, VoxaColors.Pink.copy(alpha = 0.5f))
                    ) {
                        Text(
                            text = "2.1",
                            color = VoxaColors.Pink,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
                Text(
                    text = when {
                        phase == "rec" -> "Listening..."
                        phase == "busy" -> "Polishing..."
                        perms.overlayRunning -> "Assistant active"
                        else -> "Assistant paused"
                    },
                    color = if (perms.overlayRunning) VoxaColors.Green else VoxaColors.Mute,
                    fontSize = 11.5.sp
                )
            }
        }

        Spacer(Modifier.height(22.dp))

        // Nav items
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            VoxaTab.entries.forEach { tab ->
                val selected = tab == activeTab
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) VoxaColors.PinkDim else Color.Transparent)
                        .border(
                            width = if (selected) 1.dp else 0.dp,
                            color = if (selected) VoxaColors.Pink.copy(alpha = 0.55f) else Color.Transparent,
                            shape = RoundedCornerShape(12.dp)
                        )
                        .clickable { onSelect(tab) }
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(11.dp)
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = tab.label,
                        tint = if (selected) VoxaColors.Pink else VoxaColors.Mute,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = tab.label,
                        color = if (selected) Color.White else VoxaColors.Ink.copy(alpha = 0.85f),
                        fontSize = 14.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(Modifier.weight(1f))

        // Kill switch / Start button
        if (perms.overlayRunning) {
            OutlinedButton(
                onClick = { actions.stopFloatingAssistant() },
                border = BorderStroke(1.dp, VoxaColors.DangerBorder),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = VoxaColors.DangerBg,
                    contentColor = VoxaColors.Danger
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Stop Assistant", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        } else {
            Button(
                onClick = { actions.showFloatingAssistant() },
                colors = ButtonDefaults.buttonColors(
                    containerColor = VoxaColors.Pink,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(6.dp))
                Text("Start Assistant", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun VoxaCompactTopBar(
    perms: VoxaPermissions,
    phase: String,
    actions: VoxaHostActions
) {
    Surface(
        color = VoxaColors.SidebarBg,
        border = BorderStroke(0.5.dp, VoxaColors.Border)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_voxa),
                    contentDescription = "Voxa",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                )
                Column {
                    Text(
                        text = "Voxa",
                        color = VoxaColors.Ink,
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = when {
                            phase == "rec" -> "Listening..."
                            phase == "busy" -> "Polishing..."
                            perms.overlayRunning -> "Assistant active"
                            else -> "Assistant off"
                        },
                        color = if (perms.overlayRunning) VoxaColors.Green else VoxaColors.Mute,
                        fontSize = 11.sp
                    )
                }
            }

            if (perms.overlayRunning) {
                Surface(
                    color = VoxaColors.DangerBg,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, VoxaColors.DangerBorder),
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { actions.stopFloatingAssistant() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            Icons.Outlined.PowerSettingsNew,
                            contentDescription = "Stop",
                            tint = VoxaColors.Danger,
                            modifier = Modifier.size(14.dp)
                        )
                        Text("Stop", color = VoxaColors.Danger, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            } else {
                Surface(
                    color = VoxaColors.Pink,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { actions.showFloatingAssistant() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.Outlined.PlayArrow,
                            contentDescription = "Start",
                            tint = Color.White,
                            modifier = Modifier.size(15.dp)
                        )
                        Text("Start Ball", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun VoxaBottomBar(
    activeTab: VoxaTab,
    onSelect: (VoxaTab) -> Unit
) {
    NavigationBar(
        containerColor = VoxaColors.SidebarBg,
        tonalElevation = 0.dp
    ) {
        VoxaTab.entries.forEach { tab ->
            val selected = tab == activeTab
            NavigationBarItem(
                selected = selected,
                onClick = { onSelect(tab) },
                icon = {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = tab.shortLabel,
                        modifier = Modifier.size(21.dp)
                    )
                },
                label = {
                    Text(
                        text = tab.shortLabel,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = VoxaColors.Pink,
                    selectedTextColor = VoxaColors.Pink,
                    unselectedIconColor = VoxaColors.Mute,
                    unselectedTextColor = VoxaColors.Mute,
                    indicatorColor = VoxaColors.PinkDim
                )
            )
        }
    }
}

// ============================================================================
// 1. HOME SCREEN
// ============================================================================

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeScreen(
    state: VoxaState,
    perms: VoxaPermissions,
    phase: String,
    statusText: String,
    liveText: String?,
    amplitude: Float,
    actions: VoxaHostActions,
    onNavigate: (VoxaTab) -> Unit
) {
    val cfg = state.cfg
    val now = System.currentTimeMillis()
    val weekAgo = now - 7L * 86_400_000L
    val weekHist = state.hist.filter { it.t >= weekAgo }
    val totalWords = weekHist.sumOf { it.words }
    val totalCount = weekHist.size
    val totalSecs = weekHist.sumOf { it.secs }
    val typingSecs = (totalWords / 40.0) * 60.0
    val savedMin = max(0, ((typingSecs - totalSecs) / 60.0).roundToInt())

    val orbScale by animateFloatAsState(
        targetValue = if (phase == "rec") 1.0f + (amplitude.coerceIn(0f, 1f) * 0.16f) else 1.0f,
        animationSpec = tween(durationMillis = 90),
        label = "orbScale"
    )
    val glowScale by animateFloatAsState(
        targetValue = if (phase == "rec") 1.18f + (amplitude.coerceIn(0f, 1f) * 0.28f) else 1.0f,
        animationSpec = tween(durationMillis = 90),
        label = "glowScale"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Missing permissions quick banner
        if (!perms.mic || !perms.overlay || !perms.accessibility) {
            VoxaCard(highlighted = true, contentPadding = PaddingValues(14.dp)) {
                Text(
                    text = "Finish quick setup",
                    color = Color.White,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Grant these permissions so Voxa can float over any app and paste right at your cursor.",
                    color = VoxaColors.Ink.copy(alpha = 0.8f),
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
                Spacer(Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!perms.mic) {
                        VoxaStatusChip("1. Allow Mic", false) { actions.requestMicAndNotif() }
                    }
                    if (!perms.overlay) {
                        VoxaStatusChip("2. Allow Overlay", false) { actions.openOverlaySettings() }
                    }
                    if (!perms.accessibility) {
                        VoxaStatusChip("3. Enable Accessibility", false) { actions.openAccessibilitySettings() }
                    }
                }
            }
        }

        // Hero Dictation Orb Card
        VoxaCard(highlighted = phase != "idle") {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(6.dp))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(124.dp)
                ) {
                    if (phase != "idle") {
                        Box(
                            modifier = Modifier
                                .size(110.dp)
                                .scale(glowScale)
                                .clip(CircleShape)
                                .background(
                                    Brush.radialGradient(
                                        colors = listOf(
                                            (if (phase == "rec") VoxaColors.Pink else VoxaColors.Cyan).copy(alpha = 0.42f),
                                            Color.Transparent
                                        )
                                    )
                                )
                        )
                    }
                    val orbRes = when (phase) {
                        "rec" -> R.drawable.ic_voxa_stop_ball
                        "busy" -> R.drawable.ic_voxa_polishing_ball
                        else -> R.drawable.ic_voxa_floating
                    }
                    Image(
                        painter = painterResource(orbRes),
                        contentDescription = "Dictate",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .size(92.dp)
                            .scale(orbScale)
                            .clip(CircleShape)
                            .clickable { actions.toggleDictation() }
                    )
                }

                Spacer(Modifier.height(10.dp))
                Text(
                    text = when {
                        phase == "rec" -> statusText.ifBlank { "Listening..." }
                        phase == "busy" -> statusText.ifBlank { "Polishing..." }
                        else -> "Tap orb to dictate"
                    },
                    color = VoxaColors.Ink,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = when (phase) {
                        "rec" -> "Tap again when finished, or speak naturally"
                        "busy" -> "Applying style rules and dictionary..."
                        else -> "Or pull the floating assistant from any app"
                    },
                    color = VoxaColors.Mute,
                    fontSize = 12.5.sp
                )

                if (!liveText.isNullOrBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        color = VoxaColors.Bg,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, VoxaColors.BorderHi),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = liveText,
                            color = VoxaColors.Ink,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Active pills row
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val modeLabel = STYLE_MODES.find { it.id == cfg.mode }?.title ?: cfg.mode
                    MiniInfoPill(
                        text = "Style: $modeLabel",
                        accent = VoxaColors.Pink,
                        onClick = { onNavigate(VoxaTab.STYLE) }
                    )
                    MiniInfoPill(
                        text = if (cfg.engine == "android") "Android Speech" else "Groq Whisper",
                        accent = VoxaColors.Cyan,
                        onClick = { onNavigate(VoxaTab.SETTINGS) }
                    )
                    if (cfg.wakeWordEnabled) {
                        val kwsSt = VoxaWakeWordManager.liveStatus
                        MiniInfoPill(
                            text = "\"Hey ${cfg.wake.ifBlank { "Voxa" }}\": $kwsSt",
                            accent = if (kwsSt == "Listening") VoxaColors.Green else VoxaColors.Cyan,
                            onClick = { onNavigate(VoxaTab.SETTINGS) }
                        )
                    }
                }

                if (phase != "idle") {
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = { actions.cancelDictation() },
                        border = BorderStroke(1.dp, VoxaColors.DangerBorder),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = VoxaColors.DangerBg,
                            contentColor = VoxaColors.Danger
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Cancel", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                }
            }
        }

        // Weekly Stats Strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            StatCard(
                value = totalWords.toString(),
                label = "Words (7d)",
                accent = VoxaColors.Pink,
                modifier = Modifier.weight(1f)
            )
            StatCard(
                value = totalCount.toString(),
                label = "Dictations",
                accent = VoxaColors.Violet,
                modifier = Modifier.weight(1f)
            )
            StatCard(
                value = "${savedMin}m",
                label = "Time saved",
                accent = VoxaColors.Cyan,
                modifier = Modifier.weight(1f)
            )
        }

        // Recent Dictations
        VoxaCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Recent Dictations",
                    color = VoxaColors.Ink,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                if (state.hist.isNotEmpty()) {
                    TextButton(onClick = { onNavigate(VoxaTab.HISTORY) }) {
                        Text("View all", color = VoxaColors.Pink, fontSize = 12.5.sp)
                    }
                }
            }
            if (state.hist.isEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Your dictated transcripts will show up here with 1-tap copy.",
                    color = VoxaColors.Mute,
                    fontSize = 13.sp
                )
            } else {
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    state.hist.take(5).forEach { entry ->
                        Surface(
                            color = VoxaColors.SurfaceHi,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, VoxaColors.Border)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        text = entry.out,
                                        color = VoxaColors.Ink,
                                        fontSize = 13.5.sp,
                                        lineHeight = 19.sp,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = "${formatTime(entry.t)} · ${entry.words}w · ${entry.mode}",
                                        color = VoxaColors.Mute,
                                        fontSize = 11.sp
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        actions.copyText(entry.out)
                                        actions.showToast("Copied to clipboard")
                                    },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        Icons.Outlined.ContentCopy,
                                        contentDescription = "Copy",
                                        tint = VoxaColors.Mute,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun StatCard(
    value: String,
    label: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = VoxaColors.Surface,
        border = BorderStroke(1.dp, VoxaColors.Border)
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp)) {
            Text(
                text = value,
                color = accent,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                color = VoxaColors.Mute,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MiniInfoPill(
    text: String,
    accent: Color,
    onClick: () -> Unit
) {
    Surface(
        color = accent.copy(alpha = 0.14f),
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
    ) {
        Text(
            text = text,
            color = VoxaColors.Ink,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp)
        )
    }
}

// ============================================================================
// 2. HISTORY SCREEN
// ============================================================================

@Composable
private fun HistoryScreen(
    state: VoxaState,
    actions: VoxaHostActions,
    onDeleteEntry: (Int) -> Unit,
    onClearAll: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }

    val indexed = state.hist.mapIndexed { idx, entry -> idx to entry }
    val filtered = if (query.isBlank()) {
        indexed
    } else {
        val q = query.trim().lowercase()
        indexed.filter { (_, e) ->
            e.out.lowercase().contains(q) || e.raw.lowercase().contains(q) || e.mode.lowercase().contains(q)
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = VoxaColors.Surface,
            title = { Text("Clear all history?", color = VoxaColors.Ink) },
            text = { Text("This deletes all ${state.hist.size} saved dictations.", color = VoxaColors.Mute) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    onClearAll()
                }) {
                    Text("Clear", color = VoxaColors.Danger, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text("Cancel", color = VoxaColors.Ink)
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 18.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "History",
                color = VoxaColors.Ink,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold
            )
            if (state.hist.isNotEmpty()) {
                TextButton(onClick = { confirmClear = true }) {
                    Text("Clear all", color = VoxaColors.Danger, fontSize = 13.sp)
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        VoxaTextField(
            value = query,
            onValueChange = { query = it },
            label = "Search transcripts",
            placeholder = "Filter by text or style..."
        )
        Spacer(Modifier.height(14.dp))

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (state.hist.isEmpty()) "No dictations recorded yet." else "No matches for \"$query\".",
                    color = VoxaColors.Mute,
                    fontSize = 14.sp
                )
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                itemsIndexed(filtered, key = { _, pair -> "${pair.second.t}_${pair.first}" }) { _, (origIdx, entry) ->
                    var showRaw by remember { mutableStateOf(false) }
                    VoxaCard(contentPadding = PaddingValues(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${formatTime(entry.t)} · ${entry.words} words · ${entry.mode}",
                                color = VoxaColors.Mute,
                                fontSize = 11.5.sp
                            )
                            Row {
                                IconButton(
                                    onClick = {
                                        actions.copyText(entry.out)
                                        actions.showToast("Copied")
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Outlined.ContentCopy, "Copy", tint = VoxaColors.Ink, modifier = Modifier.size(16.dp))
                                }
                                IconButton(
                                    onClick = { onDeleteEntry(origIdx) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Outlined.DeleteOutline, "Delete", tint = VoxaColors.Danger, modifier = Modifier.size(17.dp))
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = entry.out,
                            color = VoxaColors.Ink,
                            fontSize = 14.sp,
                            lineHeight = 20.sp
                        )
                        if (entry.raw.isNotBlank() && entry.raw.trim() != entry.out.trim()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = if (showRaw) "Hide raw" else "Show raw transcript",
                                color = VoxaColors.Pink,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.clickable { showRaw = !showRaw }
                            )
                            if (showRaw) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = entry.raw,
                                    color = VoxaColors.Mute,
                                    fontSize = 12.5.sp,
                                    lineHeight = 17.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ============================================================================
// 3. STYLE SCREEN
// ============================================================================

@Composable
private fun StyleScreen(
    state: VoxaState,
    perms: VoxaPermissions,
    actions: VoxaHostActions,
    onUpdateConfig: ((VoxaConfig) -> Unit) -> Unit
) {
    val cfg = state.cfg
    var customDraft by remember(cfg.custom) { mutableStateOf(cfg.custom) }
    var wakeDraft by remember(cfg.wake) { mutableStateOf(cfg.wake) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Writing Style",
            color = VoxaColors.Ink,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold
        )

        VoxaCard {
            VoxaSectionHeader(
                title = "Output Style",
                subtitle = "Choose how Voxa cleans and formats your spoken text."
            )
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                STYLE_MODES.chunked(2).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        rowItems.forEach { mode ->
                            VoxaSelectTile(
                                title = mode.title,
                                subtitle = mode.desc,
                                selected = cfg.mode == mode.id,
                                onClick = { onUpdateConfig { it.mode = mode.id } },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (rowItems.size == 1) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        VoxaCard {
            VoxaSectionHeader(
                title = "Custom Style Prompt",
                subtitle = "Used when Custom mode is active."
            )
            Spacer(Modifier.height(10.dp))
            VoxaTextField(
                value = customDraft,
                onValueChange = {
                    customDraft = it
                    onUpdateConfig { c -> c.custom = it }
                },
                label = "Custom instruction",
                placeholder = "Write like a confident founder: short sentences, no fluff.",
                singleLine = false,
                minLines = 3
            )
        }

        VoxaCard {
            VoxaSectionHeader(
                title = "Wake Word & Command Name",
                subtitle = "Say \"Hey ${wakeDraft.ifBlank { "Voxa" }}\" to start hands-free dictation."
            )
            Spacer(Modifier.height(10.dp))
            VoxaTextField(
                value = wakeDraft,
                onValueChange = {
                    wakeDraft = it
                    onUpdateConfig { c -> c.wake = it.trim().ifEmpty { "Voxa" } }
                    actions.refreshOverlayAndHotkeys()
                },
                label = "Assistant wake name",
                placeholder = "Voxa"
            )
            Spacer(Modifier.height(8.dp))
            VoxaSwitchRow(
                title = "Enable \"Hey ${wakeDraft.ifBlank { "Voxa" }}\" listener",
                subtitle = if (perms.mic) "Runs when floating assistant is active" else "Needs Microphone permission",
                checked = cfg.wakeWordEnabled,
                onCheckedChange = { enabled ->
                    onUpdateConfig {
                        it.wakeWordEnabled = enabled
                        if (enabled) it.overlay = true
                    }
                    if (enabled && !perms.mic) {
                        actions.requestMicAndNotif()
                    } else if (enabled) {
                        actions.showFloatingAssistant()
                    } else {
                        actions.refreshOverlayAndHotkeys()
                    }
                }
            )
        }

        Spacer(Modifier.height(24.dp))
    }
}

// ============================================================================
// 4. WORDS & SNIPPETS SCREEN
// ============================================================================

@Composable
private fun WordsSnippetsScreen(
    state: VoxaState,
    actions: VoxaHostActions,
    onMutateState: ((VoxaState) -> Unit) -> Unit
) {
    var subTab by remember { mutableIntStateOf(0) } // 0 = Dictionary, 1 = Snippets
    var spoken by remember { mutableStateOf("") }
    var replace by remember { mutableStateOf("") }
    var trigger by remember { mutableStateOf("") }
    var expansion by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Words & Snippets",
            color = VoxaColors.Ink,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold
        )

        // 2-Segment Toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(VoxaColors.Surface)
                .border(1.dp, VoxaColors.Border, RoundedCornerShape(14.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf(
                "Dictionary (${state.dict.size})",
                "Snippets (${state.snips.size})"
            ).forEachIndexed { i, title ->
                val active = subTab == i
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(11.dp))
                        .background(if (active) VoxaColors.PinkDim else Color.Transparent)
                        .border(
                            width = if (active) 1.dp else 0.dp,
                            color = if (active) VoxaColors.Pink else Color.Transparent,
                            shape = RoundedCornerShape(11.dp)
                        )
                        .clickable { subTab = i }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = title,
                        color = if (active) Color.White else VoxaColors.Mute,
                        fontSize = 13.5.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                    )
                }
            }
        }

        if (subTab == 0) {
            VoxaCard {
                VoxaSectionHeader(
                    title = "Add Word Replacement",
                    subtitle = "Automatically fixes names, jargon, or acronyms."
                )
                Spacer(Modifier.height(10.dp))
                VoxaTextField(
                    value = spoken,
                    onValueChange = { spoken = it },
                    label = "Heard as",
                    placeholder = "e.g. claude code"
                )
                Spacer(Modifier.height(10.dp))
                VoxaTextField(
                    value = replace,
                    onValueChange = { replace = it },
                    label = "Replace with",
                    placeholder = "e.g. Claude Code"
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        val f = spoken.trim()
                        val t = replace.trim()
                        if (f.isNotEmpty() && t.isNotEmpty()) {
                            onMutateState { st -> st.dict.add(0, DictEntry(f, t)) }
                            spoken = ""
                            replace = ""
                            actions.showToast("Added to dictionary")
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VoxaColors.Pink,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Add Replacement", fontWeight = FontWeight.SemiBold)
                }
            }

            VoxaCard {
                VoxaSectionHeader(title = "Saved Replacements")
                if (state.dict.isEmpty()) {
                    Text("No custom words yet.", color = VoxaColors.Mute, fontSize = 13.sp)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.dict.forEachIndexed { idx, entry ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(VoxaColors.SurfaceHi)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(entry.to, color = VoxaColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    Text("from \"${entry.from}\"", color = VoxaColors.Mute, fontSize = 12.sp)
                                }
                                IconButton(
                                    onClick = { onMutateState { st -> if (idx in st.dict.indices) st.dict.removeAt(idx) } },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Outlined.DeleteOutline, "Delete", tint = VoxaColors.Danger, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        } else {
            VoxaCard {
                VoxaSectionHeader(
                    title = "Add Voice Snippet",
                    subtitle = "Speak a short trigger phrase to insert a full block of text."
                )
                Spacer(Modifier.height(10.dp))
                VoxaTextField(
                    value = trigger,
                    onValueChange = { trigger = it },
                    label = "Trigger phrase",
                    placeholder = "e.g. my booking link"
                )
                Spacer(Modifier.height(10.dp))
                VoxaTextField(
                    value = expansion,
                    onValueChange = { expansion = it },
                    label = "Expanded text",
                    placeholder = "https://cal.com/your-link",
                    singleLine = false,
                    minLines = 2
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        val tr = trigger.trim()
                        val ex = expansion.trim()
                        if (tr.isNotEmpty() && ex.isNotEmpty()) {
                            onMutateState { st -> st.snips.add(0, SnipEntry(tr, ex)) }
                            trigger = ""
                            expansion = ""
                            actions.showToast("Snippet added")
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VoxaColors.Pink,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Add Snippet", fontWeight = FontWeight.SemiBold)
                }
            }

            VoxaCard {
                VoxaSectionHeader(title = "Saved Snippets")
                if (state.snips.isEmpty()) {
                    Text("No voice snippets yet.", color = VoxaColors.Mute, fontSize = 13.sp)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.snips.forEachIndexed { idx, entry ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(VoxaColors.SurfaceHi)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        text = "\"${entry.trigger}\"",
                                        color = VoxaColors.Pink,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        text = entry.text,
                                        color = VoxaColors.Ink,
                                        fontSize = 13.sp,
                                        lineHeight = 18.sp
                                    )
                                }
                                IconButton(
                                    onClick = { onMutateState { st -> if (idx in st.snips.indices) st.snips.removeAt(idx) } },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Outlined.DeleteOutline, "Delete", tint = VoxaColors.Danger, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

private fun formatTime(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    val fmt = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
    return fmt.format(Date(epochMs))
}
