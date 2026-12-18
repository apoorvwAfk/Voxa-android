package app.voxa.dictation.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.voxa.dictation.VoxaConfig
import app.voxa.dictation.VoxaState
import kotlin.math.roundToInt

data class VoxaPermissions(
    val mic: Boolean = false,
    val overlay: Boolean = false,
    val accessibility: Boolean = false,
    val notifications: Boolean = true,
    val overlayRunning: Boolean = false
)

interface VoxaHostActions {
    fun requestMicAndNotif()
    fun openOverlaySettings()
    fun openAccessibilitySettings()
    fun showFloatingAssistant()
    fun stopFloatingAssistant()
    fun toggleDictation()
    fun cancelDictation()
    fun copyText(text: String)
    fun testPasteIn3s()
    fun listMicrophones(): List<Pair<String, String>>
    fun refreshOverlayAndHotkeys()
    fun showToast(msg: String)
}

private val LANGUAGES = listOf(
    "en" to "English",
    "hi" to "Hindi",
    "auto" to "Auto / Hinglish",
    "es" to "Spanish",
    "fr" to "French",
    "de" to "German",
    "pt" to "Portuguese",
    "ko" to "Korean",
    "ja" to "Japanese",
    "zh" to "Chinese"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    state: VoxaState,
    perms: VoxaPermissions,
    logs: List<String>,
    actions: VoxaHostActions,
    onUpdateConfig: ((VoxaConfig) -> Unit) -> Unit
) {
    val cfg = state.cfg
    var showKey by remember { mutableStateOf(false) }
    var keyDraft by remember(cfg.groqKey) { mutableStateOf(cfg.groqKey) }
    var mics by remember { mutableStateOf(actions.listMicrophones()) }
    var showDiag by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Settings",
            color = VoxaColors.Ink,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold
        )

        // 1. Setup & Permissions
        VoxaCard {
            VoxaSectionHeader(
                title = "Setup & Permissions",
                subtitle = "Accessibility enables global auto-paste at cursor, Alt+V hotkeys, and Volume-Down hold."
            )
            Spacer(Modifier.height(10.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VoxaStatusChip(
                    label = if (perms.mic) "Mic: Allowed" else "1. Allow Mic",
                    granted = perms.mic,
                    onClick = { actions.requestMicAndNotif() }
                )
                VoxaStatusChip(
                    label = if (perms.overlay) "Overlay: Allowed" else "2. Allow Overlay",
                    granted = perms.overlay,
                    onClick = { actions.openOverlaySettings() }
                )
                VoxaStatusChip(
                    label = if (perms.accessibility) "Accessibility: On" else "3. Accessibility (Auto-Paste)",
                    granted = perms.accessibility,
                    onClick = { actions.openAccessibilitySettings() }
                )
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = { actions.showFloatingAssistant() },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VoxaColors.Pink,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Show Assistant", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                }
                OutlinedButton(
                    onClick = { actions.stopFloatingAssistant() },
                    border = BorderStroke(1.dp, VoxaColors.DangerBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = VoxaColors.DangerBg,
                        contentColor = VoxaColors.Danger
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Stop Service", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                }
            }
        }

        // 2. Floating Assistant
        VoxaCard {
            VoxaSectionHeader(title = "Floating Assistant")
            VoxaSwitchRow(
                title = "Enable floating overlay assistant",
                subtitle = "Keep the 3D glass orb or Edge Tab available over any app",
                checked = cfg.overlay,
                onCheckedChange = { enabled ->
                    onUpdateConfig { it.overlay = enabled }
                    if (enabled) actions.showFloatingAssistant() else actions.stopFloatingAssistant()
                }
            )
            Spacer(Modifier.height(10.dp))
            Text("Style", color = VoxaColors.Mute, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VoxaSelectTile(
                    title = "Floating Ball",
                    subtitle = "Drag & fling to edge",
                    selected = cfg.overlayMode == "ball",
                    onClick = {
                        onUpdateConfig {
                            it.overlayMode = "ball"
                            it.pillInteractive = true
                            it.overlay = true
                        }
                        actions.refreshOverlayAndHotkeys()
                    },
                    modifier = Modifier.weight(1f)
                )
                VoxaSelectTile(
                    title = "Edge Tab",
                    subtitle = "Slim tab on edge",
                    selected = cfg.overlayMode == "edge_tab",
                    onClick = {
                        onUpdateConfig {
                            it.overlayMode = "edge_tab"
                            it.pillInteractive = true
                            it.overlay = true
                        }
                        actions.refreshOverlayAndHotkeys()
                    },
                    modifier = Modifier.weight(1f)
                )
                VoxaSelectTile(
                    title = "Hidden",
                    subtitle = "Quick Settings / Alt+V",
                    selected = cfg.overlayMode == "hidden",
                    onClick = {
                        onUpdateConfig {
                            it.overlayMode = "hidden"
                            it.pillInteractive = false
                        }
                        actions.refreshOverlayAndHotkeys()
                    },
                    modifier = Modifier.weight(1f)
                )
            }

            if (cfg.overlayMode == "edge_tab") {
                Spacer(Modifier.height(14.dp))
                Text("Edge Tab gesture", color = VoxaColors.Mute, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    VoxaSelectTile(
                        title = "Pull to talk",
                        subtitle = "~40dp tug + haptic",
                        selected = cfg.edgeTabGesture == "pull",
                        onClick = {
                            onUpdateConfig { it.edgeTabGesture = "pull" }
                            actions.refreshOverlayAndHotkeys()
                        },
                        modifier = Modifier.weight(1f)
                    )
                    VoxaSelectTile(
                        title = "Tap to talk",
                        subtitle = "Instant pop & morph",
                        selected = cfg.edgeTabGesture == "tap",
                        onClick = {
                            onUpdateConfig { it.edgeTabGesture = "tap" }
                            actions.refreshOverlayAndHotkeys()
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Floating Ball size", color = VoxaColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text("${cfg.ballSizeDp} dp", color = VoxaColors.Pink, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
            }
            Slider(
                value = cfg.ballSizeDp.toFloat().coerceIn(44f, 72f),
                onValueChange = { v ->
                    val dpVal = (v / 2f).roundToInt() * 2
                    if (dpVal != cfg.ballSizeDp) {
                        onUpdateConfig { it.ballSizeDp = dpVal }
                    }
                },
                onValueChangeFinished = { actions.refreshOverlayAndHotkeys() },
                valueRange = 44f..72f,
                colors = SliderDefaults.colors(
                    thumbColor = VoxaColors.Pink,
                    activeTrackColor = VoxaColors.Pink,
                    inactiveTrackColor = VoxaColors.SurfaceHi
                )
            )
        }

        // 3. Speech Engine & Language
        VoxaCard {
            VoxaSectionHeader(title = "Speech Engine & Language")
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                VoxaSelectTile(
                    title = "Android Speech",
                    subtitle = "Free · Built-in · Zero setup",
                    selected = cfg.engine == "android",
                    onClick = { onUpdateConfig { it.engine = "android" } },
                    modifier = Modifier.weight(1f)
                )
                VoxaSelectTile(
                    title = "Cloud Whisper (Groq)",
                    subtitle = "Ultra-fast Whisper + AI cleanup",
                    selected = cfg.engine != "android",
                    onClick = { onUpdateConfig { it.engine = "groq" } },
                    modifier = Modifier.weight(1f)
                )
            }

            if (cfg.engine != "android") {
                Spacer(Modifier.height(14.dp))
                VoxaTextField(
                    value = keyDraft,
                    onValueChange = {
                        keyDraft = it
                        onUpdateConfig { c -> c.groqKey = it.trim() }
                    },
                    label = "Groq API Key",
                    placeholder = "gsk_...",
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                imageVector = if (showKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = "Toggle key visibility",
                                tint = VoxaColors.Mute
                            )
                        }
                    }
                )
            }

            Spacer(Modifier.height(14.dp))
            Text("Language", color = VoxaColors.Mute, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LANGUAGES.forEach { (code, label) ->
                    val active = cfg.lang == code
                    FilterChip(
                        selected = active,
                        onClick = { onUpdateConfig { it.lang = code } },
                        label = { Text(label, fontSize = 12.5.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = VoxaColors.PinkDim,
                            selectedLabelColor = Color.White,
                            containerColor = VoxaColors.SurfaceHi,
                            labelColor = VoxaColors.Mute
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = active,
                            borderColor = VoxaColors.Border,
                            selectedBorderColor = VoxaColors.Pink
                        )
                    )
                }
            }
        }

        // 4. Triggers & Behaviour
        VoxaCard {
            VoxaSectionHeader(title = "Triggers & Behaviour")
            VoxaSwitchRow(
                title = "Hands-free \"Hey ${cfg.wake.ifBlank { "Voxa" }}\" wake word",
                subtitle = "Android Speech · phonetic matching · auto-pauses when screen is off",
                checked = cfg.wakeWordEnabled,
                onCheckedChange = { enabled ->
                    onUpdateConfig {
                        it.wakeWordEnabled = enabled
                        if (enabled) it.overlay = true
                    }
                    if (enabled) {
                        when {
                            !perms.mic -> {
                                actions.showToast("Allow Microphone permission for \"Hey ${cfg.wake.ifBlank { "Voxa" }}\"")
                                actions.requestMicAndNotif()
                            }
                            !perms.overlay && !perms.accessibility -> {
                                actions.showToast("Allow Overlay permission so \"Hey ${cfg.wake.ifBlank { "Voxa" }}\" can listen")
                                actions.openOverlaySettings()
                            }
                            else -> {
                                actions.showFloatingAssistant()
                                actions.showToast("\"Hey ${cfg.wake.ifBlank { "Voxa" }}\" wake word enabled")
                            }
                        }
                    } else {
                        actions.refreshOverlayAndHotkeys()
                        actions.showToast("Wake word disabled")
                    }
                }
            )
            if (cfg.wakeWordEnabled) {
                HorizontalDivider(color = VoxaColors.Border.copy(alpha = 0.35f))
                VoxaSwitchRow(
                    title = "Only listen when a text box is on screen",
                    subtitle = "0% CPU & no mic dot on videos, games, or home screen (uses Accessibility)",
                    checked = cfg.wakeSmartTextFieldOnly,
                    onCheckedChange = { v ->
                        onUpdateConfig { it.wakeSmartTextFieldOnly = v }
                        actions.refreshOverlayAndHotkeys()
                    }
                )
            }
            HorizontalDivider(color = VoxaColors.Border.copy(alpha = 0.55f))
            VoxaSwitchRow(
                title = "Auto-paste at cursor",
                subtitle = "Inserts directly into the active text box (always copies to clipboard too)",
                checked = cfg.autoPaste,
                onCheckedChange = { v -> onUpdateConfig { it.autoPaste = v } }
            )
            HorizontalDivider(color = VoxaColors.Border.copy(alpha = 0.55f))
            VoxaSwitchRow(
                title = "AI clean-up via Groq",
                subtitle = "Removes filler words, handles backtracking, and formats lists",
                checked = cfg.aiClean,
                onCheckedChange = { v -> onUpdateConfig { it.aiClean = v } }
            )
            HorizontalDivider(color = VoxaColors.Border.copy(alpha = 0.55f))
            VoxaSwitchRow(
                title = "Hold Volume Down (>400ms) to talk",
                subtitle = "Requires Accessibility enabled",
                checked = cfg.volumeHoldTrigger,
                onCheckedChange = { v ->
                    onUpdateConfig { it.volumeHoldTrigger = v }
                    actions.refreshOverlayAndHotkeys()
                }
            )
            HorizontalDivider(color = VoxaColors.Border.copy(alpha = 0.55f))
            VoxaSwitchRow(
                title = "Double-tap talk key to lock hands-free",
                subtitle = "Hardware keyboard shortcut (${cfg.holdKeys.joinToString(" + ")})",
                checked = cfg.hands,
                onCheckedChange = { v -> onUpdateConfig { it.hands = v } }
            )
            HorizontalDivider(color = VoxaColors.Border.copy(alpha = 0.55f))
            VoxaSwitchRow(
                title = "Notify when text is pasted",
                checked = cfg.notify,
                onCheckedChange = { v -> onUpdateConfig { it.notify = v } }
            )

            Spacer(Modifier.height(12.dp))
            Text("Microphone", color = VoxaColors.Mute, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val options = listOf("" to "System default") + mics
                options.forEach { (id, label) ->
                    val active = cfg.mic == id
                    FilterChip(
                        selected = active,
                        onClick = { onUpdateConfig { it.mic = id } },
                        label = { Text(label, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = VoxaColors.CyanDim,
                            selectedLabelColor = VoxaColors.Cyan,
                            containerColor = VoxaColors.SurfaceHi,
                            labelColor = VoxaColors.Mute
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = active,
                            borderColor = VoxaColors.Border,
                            selectedBorderColor = VoxaColors.Cyan
                        )
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = {
                        mics = actions.listMicrophones()
                        actions.showToast("Refreshed microphones")
                    },
                    border = BorderStroke(1.dp, VoxaColors.BorderHi),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Refresh Mics", color = VoxaColors.Ink, fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = { actions.testPasteIn3s() },
                    border = BorderStroke(1.dp, VoxaColors.BorderHi),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Test Paste in 3s", color = VoxaColors.Ink, fontSize = 13.sp)
                }
            }
        }

        // 5. Usage & Diagnostics
        val now = System.currentTimeMillis()
        val hrSecs = state.use.filter { now - it.t < 3_600_000L }.sumOf { it.secs }
        val daySecs = state.use.filter { now - it.t < 86_400_000L }.sumOf { it.secs }
        VoxaCard {
            VoxaSectionHeader(
                title = "Groq Audio Usage",
                subtitle = "Free tier reference: 7,200 s/hr · 28,800 s/day"
            )
            Spacer(Modifier.height(10.dp))
            UsageBarRow("Last hour", hrSecs, 7200.0)
            Spacer(Modifier.height(8.dp))
            UsageBarRow("Last 24 hours", daySecs, 28800.0)
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = { showDiag = !showDiag }) {
                Text(
                    text = if (showDiag) "Hide Diagnostics" else "Show Diagnostics (${logs.size})",
                    color = VoxaColors.Mute,
                    fontSize = 12.5.sp
                )
            }
            if (showDiag) {
                Surface(
                    color = VoxaColors.Bg,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, VoxaColors.Border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (logs.isEmpty()) "No events logged yet." else logs.takeLast(25).joinToString("\n"),
                        color = VoxaColors.Mute,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun UsageBarRow(label: String, secs: Double, cap: Double) {
    val pct = (secs / cap).coerceIn(0.0, 1.0).toFloat()
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, color = VoxaColors.Mute, fontSize = 12.5.sp)
            Text("${secs.roundToInt()}s / ${cap.roundToInt()}s", color = VoxaColors.Ink, fontSize = 12.5.sp)
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { pct },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp),
            color = VoxaColors.Pink,
            trackColor = VoxaColors.SurfaceHi
        )
    }
}
