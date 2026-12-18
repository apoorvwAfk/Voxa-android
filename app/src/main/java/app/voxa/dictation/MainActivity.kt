package app.voxa.dictation

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import app.voxa.dictation.ui.VoxaApp
import app.voxa.dictation.ui.VoxaHostActions
import app.voxa.dictation.ui.VoxaPermissions
import app.voxa.dictation.ui.VoxaTheme

class MainActivity : ComponentActivity(), VoxaEngine.Listener {

    private var uiState by mutableStateOf(VoxaState())
    private var uiPerms by mutableStateOf(VoxaPermissions())
    private var uiPhase by mutableStateOf("idle")
    private var uiStatus by mutableStateOf("")
    private var uiLiveText by mutableStateOf<String?>(null)
    private var uiAmplitude by mutableFloatStateOf(0f)
    private val uiLogs = mutableStateListOf<String>()

    private val mainHandler = Handler(Looper.getMainLooper())

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshPermissionsAndOverlay()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(0xFF0A080C.toInt()),
            navigationBarStyle = SystemBarStyle.dark(0xFF110D14.toInt())
        )
        super.onCreate(savedInstanceState)

        VoxaEngine.init(this)
        VoxaEngine.addListener(this)

        uiState = VoxaStore.load(this)
        uiPhase = VoxaEngine.phase
        refreshPermissionsAndOverlay()

        val hostActions = object : VoxaHostActions {
            override fun requestMicAndNotif() {
                val req = mutableListOf(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= 33) {
                    req.add(Manifest.permission.POST_NOTIFICATIONS)
                }
                permLauncher.launch(req.toTypedArray())
            }

            override fun openOverlaySettings() {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            }

            override fun openAccessibilitySettings() {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }

            override fun showFloatingAssistant() {
                VoxaStore.updateConfig(this@MainActivity) { it.overlay = true }
                uiState = VoxaStore.load(this@MainActivity)
                val hasOverlayPerm = Settings.canDrawOverlays(this@MainActivity) ||
                    VoxaAccessibilityService.instance != null
                if (!VoxaEngine.hasMicPermission(this@MainActivity)) {
                    showToast("Allow Microphone permission first")
                    requestMicAndNotif()
                    return
                }
                if (!hasOverlayPerm) {
                    showToast("Allow Display over other apps first")
                    openOverlaySettings()
                    return
                }
                VoxaOverlayService.start(this@MainActivity)
                updatePermsState()
            }

            override fun stopFloatingAssistant() {
                VoxaStore.updateConfig(this@MainActivity) { it.overlay = false }
                uiState = VoxaStore.load(this@MainActivity)
                VoxaEngine.cancelDictation()
                VoxaOverlayService.stop(this@MainActivity)
                updatePermsState()
            }

            override fun toggleDictation() {
                if (!VoxaEngine.hasMicPermission(this@MainActivity)) {
                    requestMicAndNotif()
                    return
                }
                VoxaEngine.toggleDictation(this@MainActivity)
            }

            override fun cancelDictation() {
                VoxaEngine.cancelDictation()
            }

            override fun copyText(text: String) {
                VoxaEngine.copyToClipboard(this@MainActivity, text)
            }

            override fun testPasteIn3s() {
                showToast("Switch to a text field — pasting in 3s...")
                mainHandler.postDelayed({
                    val ok = VoxaEngine.pasteOutput(
                        this@MainActivity,
                        "Voxa native Compose auto-paste works!",
                        false
                    )
                    showToast(if (ok) "Test paste sent!" else "Copied to clipboard (enable Accessibility to auto-paste)")
                }, 3000L)
            }

            override fun listMicrophones(): List<Pair<String, String>> =
                VoxaEngine.listMicrophones(this@MainActivity)

            override fun refreshOverlayAndHotkeys() {
                VoxaAccessibilityService.instance?.refreshHotkeys()
                VoxaGroqClient.resetFailures()
                val st = VoxaStore.load(this@MainActivity)
                val hasOverlayPerm = Settings.canDrawOverlays(this@MainActivity) ||
                    VoxaAccessibilityService.instance != null
                if (!st.cfg.overlay) {
                    VoxaOverlayService.stop(this@MainActivity)
                } else if (hasOverlayPerm && VoxaEngine.hasMicPermission(this@MainActivity)) {
                    if (!VoxaOverlayService.isRunning) {
                        VoxaOverlayService.start(this@MainActivity)
                    } else {
                        VoxaOverlayService.refreshMode(this@MainActivity)
                    }
                }
                updatePermsState()
            }

            override fun showToast(msg: String) {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }

        setContent {
            VoxaTheme {
                VoxaApp(
                    state = uiState,
                    perms = uiPerms,
                    phase = uiPhase,
                    statusText = uiStatus,
                    liveText = uiLiveText,
                    amplitude = uiAmplitude,
                    logs = uiLogs,
                    actions = hostActions,
                    onMutateState = { mutate ->
                        val fresh = VoxaStore.load(this@MainActivity)
                        mutate(fresh)
                        VoxaStore.save(this@MainActivity, fresh)
                        uiState = VoxaStore.load(this@MainActivity)
                        VoxaAccessibilityService.instance?.refreshHotkeys()
                        VoxaGroqClient.resetFailures()
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        uiState = VoxaStore.load(this)
        refreshPermissionsAndOverlay()
    }

    override fun onDestroy() {
        VoxaEngine.removeListener(this)
        super.onDestroy()
    }

    private fun updatePermsState() {
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val notif = if (Build.VERSION.SDK_INT >= 33) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else true
        val overlay = Settings.canDrawOverlays(this)
        val accessibility = VoxaAccessibilityService.instance != null
        uiPerms = VoxaPermissions(
            mic = mic,
            overlay = overlay,
            accessibility = accessibility,
            notifications = notif,
            overlayRunning = VoxaOverlayService.isRunning
        )
    }

    private fun refreshPermissionsAndOverlay() {
        val st = VoxaStore.load(this)
        val hasOverlayPerm = Settings.canDrawOverlays(this) || VoxaAccessibilityService.instance != null
        if (st.cfg.overlay && hasOverlayPerm && VoxaEngine.hasMicPermission(this)) {
            if (!VoxaOverlayService.isRunning) {
                VoxaOverlayService.start(this)
            } else {
                VoxaOverlayService.refreshMode(this)
            }
        }
        updatePermsState()
    }

    override fun onPhaseChanged(phase: String, statusText: String, liveText: String?) {
        runOnUiThread {
            uiPhase = phase
            uiStatus = statusText
            uiLiveText = liveText
            if (phase == "idle") uiAmplitude = 0f
            updatePermsState()
        }
    }

    override fun onAmplitude(level: Float) {
        runOnUiThread {
            uiAmplitude = level
        }
    }

    override fun onDataUpdated() {
        runOnUiThread {
            uiState = VoxaStore.load(this)
            updatePermsState()
        }
    }

    override fun onLog(message: String) {
        runOnUiThread {
            uiLogs.add(message)
            if (uiLogs.size > 100) uiLogs.removeAt(0)
        }
    }
}
