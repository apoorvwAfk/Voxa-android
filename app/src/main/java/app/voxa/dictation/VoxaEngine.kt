package app.voxa.dictation

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

object VoxaEngine {
    interface Listener {
        fun onPhaseChanged(phase: String, statusText: String, liveText: String?) {}
        fun onAmplitude(level: Float) {}
        fun onDataUpdated() {}
        fun onLog(message: String) {}
    }

    private const val NOTIFY_CHANNEL_ID = "voxa_paste_channel"
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val listeners = CopyOnWriteArraySet<Listener>()

    @Volatile
    var phase: String = "idle" // "idle" | "rec" | "busy"
        private set

    private var appContext: Context? = null
    private var recorder: VoxaRecorder? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var speechStartMs: Long = 0L
    private var speechFinals = StringBuilder()
    private var speechPartial = ""

    // Hold-to-talk & double-tap hands-free state machine (mirrors desktop HOLD_PS)
    private var isHolding = false
    @Volatile
    private var handsFreeLocked = false
    private var stopOnRelease = false
    private var pressDownMs = 0L
    private var lastTapMs = -100_000L

    fun isHandsFreeLocked(): Boolean = handsFreeLocked

    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
            recorder = VoxaRecorder(appContext!!)
        }
    }

    fun addListener(l: Listener) {
        listeners.add(l)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    fun logExternal(msg: String) = log(msg)

    private fun log(msg: String) {
        mainHandler.post { listeners.forEach { it.onLog(msg) } }
    }

    private fun emitPhase(newPhase: String, status: String, live: String? = null) {
        phase = newPhase
        mainHandler.post {
            listeners.forEach { it.onPhaseChanged(newPhase, status, live) }
        }
    }

    private fun emitAmplitude(level: Float) {
        mainHandler.post {
            listeners.forEach { it.onAmplitude(level) }
        }
    }

    private fun emitDataUpdated() {
        mainHandler.post {
            listeners.forEach { it.onDataUpdated() }
        }
    }

    fun hasMicPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun listMicrophones(context: Context): List<Pair<String, String>> {
        init(context)
        return recorder?.listInputDevices().orEmpty()
    }

    fun onTriggerDown(context: Context) {
        init(context)
        val now = SystemClock.uptimeMillis()
        if (handsFreeLocked) {
            stopOnRelease = true
            return
        }
        if (phase != "idle") return
        isHolding = true
        pressDownMs = now
        startDictation(context)
    }

    fun onTriggerUp(context: Context) {
        init(context)
        val now = SystemClock.uptimeMillis()
        if (handsFreeLocked) {
            if (stopOnRelease) {
                handsFreeLocked = false
                stopOnRelease = false
                isHolding = false
                stopDictation(context)
            }
            return
        }
        if (!isHolding) return
        isHolding = false

        val state = VoxaStore.load(context)
        val heldMs = now - pressDownMs
        if (state.cfg.hands && heldMs < 300L && (now - lastTapMs) < 700L) {
            handsFreeLocked = true
            lastTapMs = -100_000L
            log("Hands-free locked — press talk key again to stop, or Esc to cancel")
            emitPhase("rec", "Listening (hands-free)…", "Hands-free locked. Tap talk key to finish, or Esc to cancel.")
            return
        }
        if (heldMs < 300L) {
            lastTapMs = now
        }
        stopDictation(context)
    }

    fun toggleDictation(context: Context) {
        try {
            init(context)
            when (phase) {
            "busy" -> return
            "rec" -> {
                handsFreeLocked = false
                stopOnRelease = false
                isHolding = false
                stopDictation(context)
            }
            else -> {
                handsFreeLocked = true
                startDictation(context)
            }
        }
        } catch (e: Exception) {
            log("toggleDictation crash prevented: ${e.javaClass.simpleName}: ${e.message}")
            emitPhase("idle", "Ready to listen", "Error: ${e.message}")
        }
    }

    fun cancelDictation() {
        handsFreeLocked = false
        stopOnRelease = false
        isHolding = false
        recorder?.cancel()
        mainHandler.post {
            try {
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
            } catch (_: Exception) {
            }
            speechRecognizer = null
        }
        emitPhase("idle", "Ready to listen", "Cancelled.")
    }

    private fun startDictation(context: Context) {
        if (!hasMicPermission(context)) {
            emitPhase("idle", "Ready to listen", "Microphone permission is required.")
            return
        }
        val state = VoxaStore.load(context)
        if (state.cfg.engine == "groq") {
            if (!Regex("^[A-Za-z0-9_\\-]{20,}$").matches(state.cfg.groqKey)) {
                emitPhase("idle", "Ready to listen", "Add your Groq API key in Settings first.")
                return
            }
            emitPhase(
                "rec",
                "Listening…",
                if (handsFreeLocked) "Speaking… click or tap talk key to finish (Esc to cancel)." else "Keep holding while you talk. Let go to paste (Esc to cancel)."
            )
            executor.execute {
                val started = recorder?.start(state.cfg.mic) { level -> emitAmplitude(level) } ?: false
                if (!started) {
                    emitPhase("idle", "Ready to listen", "Could not initialize microphone.")
                } else {
                    log("Recording started (Groq Whisper)")
                }
            }
        } else {
            startAndroidSpeech(context, state.cfg.lang)
        }
    }

    private fun stopDictation(context: Context) {
        if (phase != "rec") return
        val state = VoxaStore.load(context)
        if (state.cfg.engine == "groq") {
            emitPhase("busy", "Transcribing…", null)
            executor.execute {
                val tStart = SystemClock.elapsedRealtime()
                try {
                    val wav = recorder?.stopAndSave()
                    if (wav == null || wav.secs < 0.4) {
                        emitPhase("idle", "Ready to listen", "Too short — hold a moment longer.")
                        return@execute
                    }
                    log("Recorded ${String.format(Locale.US, "%.1f", wav.secs)}s")
                    val hint = VoxaTextProcessor.buildPromptHint(state.dict)
                    val raw = VoxaGroqClient.transcribe(state.cfg.groqKey, wav.file, state.cfg.lang, hint)
                    log("Heard in ${SystemClock.elapsedRealtime() - tStart} ms: $raw")
                    if (raw.isBlank()) {
                        emitPhase("idle", "Ready to listen", "Heard nothing. Check your microphone.")
                        return@execute
                    }
                    finishPipeline(context, raw, wav.secs, tStart)
                } catch (e: Exception) {
                    log("Error: ${e.message}")
                    emitPhase("idle", "Ready to listen", "Something went wrong: ${e.message}")
                }
            }
        } else {
            emitPhase("busy", "Working…", null)
            mainHandler.post {
                try {
                    speechRecognizer?.stopListening()
                } catch (_: Exception) {
                    finishAndroidSpeech(context)
                }
            }
        }
    }

    private fun speechErrorName(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "NETWORK_TIMEOUT"
        SpeechRecognizer.ERROR_NETWORK -> "NETWORK"
        SpeechRecognizer.ERROR_AUDIO -> "AUDIO"
        SpeechRecognizer.ERROR_SERVER -> "SERVER"
        SpeechRecognizer.ERROR_CLIENT -> "CLIENT"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "SPEECH_TIMEOUT"
        SpeechRecognizer.ERROR_NO_MATCH -> "NO_MATCH"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "RECOGNIZER_BUSY"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "INSUFFICIENT_PERMISSIONS"
        else -> "CODE_$code"
    }

    @Volatile
    private var cachedRecCandidates: List<ComponentName?>? = null

    internal fun findRecognitionServiceCandidates(context: Context): List<ComponentName?> {
        cachedRecCandidates?.let { return it }
        val pm = context.packageManager
        val queryIntent = Intent(RecognitionService.SERVICE_INTERFACE)
        val resolved = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentServices(queryIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentServices(queryIntent, 0)
            }
        } catch (_: Exception) {
            emptyList()
        }

        val scored = mutableListOf<Pair<Int, ComponentName>>()
        for (ri in resolved) {
            val si = ri.serviceInfo ?: continue
            val pkg = si.packageName ?: continue
            val cls = si.name ?: continue
            if (!si.exported) continue
            // Skip third-party assistant services that reject third-party SpeechRecognizer binding
            if (pkg.contains("anthropic", ignoreCase = true) || pkg.contains("claude", ignoreCase = true)) continue
            val priority = when {
                pkg == "com.google.android.tts" -> 1
                pkg == "com.google.android.as" -> 2
                pkg == "com.google.android.googlequicksearchbox" -> 3
                pkg.startsWith("com.google.") -> 4
                pkg.startsWith("com.samsung.") -> 5
                else -> 10
            }
            scored.add(priority to ComponentName(pkg, cls))
        }
        val list = scored.sortedBy { it.first }.map<Pair<Int, ComponentName>, ComponentName?> { it.second }.toMutableList()
        list.add(null) // system default as final fallback
        cachedRecCandidates = list
        return list
    }

    private fun startAndroidSpeech(context: Context, lang: String) {
        mainHandler.post {
            val appCtx = context.applicationContext
            try {
                speechRecognizer?.destroy()
            } catch (_: Exception) {
            }
            speechRecognizer = null
            speechFinals = StringBuilder()
            speechPartial = ""
            speechStartMs = SystemClock.elapsedRealtime()

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appCtx.packageName)
                if (lang.isNotBlank() && lang != "auto") {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                }
            }

            val listener = object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {
                    val norm = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                    emitAmplitude(norm)
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    log("Android Speech error: ${speechErrorName(error)} ($error)")
                    if (phase == "rec" || phase == "busy") {
                        finishAndroidSpeech(context)
                    }
                }
                override fun onResults(results: Bundle?) {
                    val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val best = list?.firstOrNull().orEmpty()
                    if (best.isNotBlank()) {
                        if (speechFinals.isNotEmpty()) speechFinals.append(' ')
                        speechFinals.append(best)
                    }
                    speechPartial = ""
                    finishAndroidSpeech(context)
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val list = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val part = list?.firstOrNull().orEmpty()
                    if (part.isNotBlank()) {
                        speechPartial = part
                        val combined = (speechFinals.toString() + " " + speechPartial).trim()
                        emitPhase("rec", "Listening…", combined)
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            }

            val candidates = findRecognitionServiceCandidates(appCtx)
            var startedName: String? = null
            var lastError: String? = null

            for (comp in candidates) {
                var sr: SpeechRecognizer? = null
                try {
                    sr = if (comp != null) {
                        SpeechRecognizer.createSpeechRecognizer(appCtx, comp)
                    } else {
                        SpeechRecognizer.createSpeechRecognizer(appCtx)
                    }
                    sr.setRecognitionListener(listener)
                    sr.startListening(intent)
                    speechRecognizer = sr
                    startedName = comp?.flattenToShortString() ?: "system-default"
                    break
                } catch (e: Exception) {
                    lastError = "${comp?.packageName ?: "default"}: ${e.message}"
                    log("Skipped speech service ($lastError)")
                    try { sr?.destroy() } catch (_: Exception) {}
                }
            }

            if (startedName == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (SpeechRecognizer.isOnDeviceRecognitionAvailable(appCtx)) {
                    var sr: SpeechRecognizer? = null
                    try {
                        sr = SpeechRecognizer.createOnDeviceSpeechRecognizer(appCtx)
                        sr.setRecognitionListener(listener)
                        sr.startListening(intent)
                        speechRecognizer = sr
                        startedName = "on-device"
                    } catch (e: Exception) {
                        lastError = "on-device: ${e.message}"
                        log("Skipped on-device speech ($lastError)")
                        try { sr?.destroy() } catch (_: Exception) {}
                    }
                }
            }

            if (startedName != null) {
                emitPhase("rec", "Listening…", "Listening via Android Speech…")
                log("Recording started (Android Speech: $startedName)")
            } else {
                handsFreeLocked = false
                emitPhase(
                    "idle",
                    "Ready to listen",
                    "No usable Android Speech service found. Set default Voice Input to Google in Android Settings, or add a free Groq API key."
                )
            }
        }
    }

    private fun finishAndroidSpeech(context: Context) {
        val raw = (speechFinals.toString() + " " + speechPartial).trim()
        val secs = ((SystemClock.elapsedRealtime() - speechStartMs) / 1000.0).coerceAtLeast(0.5)
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null

        if (raw.isBlank()) {
            emitPhase("idle", "Ready to listen", "Heard nothing. Check your microphone.")
            return
        }
        executor.execute {
            try {
                finishPipeline(context, raw, secs, SystemClock.elapsedRealtime())
            } catch (e: Exception) {
                log("Error: ${e.message}")
                emitPhase("idle", "Ready to listen", "Something went wrong: ${e.message}")
            }
        }
    }

    private fun finishPipeline(context: Context, raw: String, secs: Double, tStart: Long) {
        val st = VoxaStore.load(context)
        val c = st.cfg
        val hasGroq = Regex("^[A-Za-z0-9_\\-]{20,}$").matches(c.groqKey)
        var enter = false
        var out: String

        val wakeInstr = VoxaTextProcessor.matchWakeCommand(raw, c.wake)
        if (wakeInstr != null) {
            emitPhase("busy", "Thinking…", null)
            if (!hasGroq) {
                emitPhase("idle", "Ready to listen", "Command Mode requires a Groq API key in Settings.")
                return
            }
            val sel = VoxaAccessibilityService.instance?.getSelectedText().orEmpty()
            val prompt = if (sel.isNotBlank()) {
                "You are a writing assistant inside a dictation app. Apply this spoken instruction to the selected text and return ONLY the rewritten text, nothing else.\nInstruction: $wakeInstr\nSelected text:\n\"\"\"$sel\"\"\""
            } else {
                "You are a writing assistant inside a dictation app. Do what this spoken instruction asks and return ONLY the text to insert at the cursor, nothing else (no preamble, no quotes).\nInstruction: $wakeInstr"
            }
            val reply = try {
                VoxaGroqClient.chat(c.groqKey, prompt, true)
            } catch (e: Exception) {
                log("Command Mode failed: ${e.message}")
                null
            }
            if (reply == null) {
                emitPhase("idle", "Ready to listen", "Command Mode could not reach Groq. Check your key.")
                return
            }
            out = reply
        } else {
            val vc = VoxaTextProcessor.extractVoiceCommands(raw)
            enter = vc.pressEnter
            val replaced = VoxaTextProcessor.applySnips(
                VoxaTextProcessor.applyDict(vc.text, st.dict),
                st.snips
            )
            val (body, trail) = VoxaTextProcessor.stripTrailingNewlineTokens(replaced)

            if (!VoxaTextProcessor.needsAiCleanup(body, c) || !hasGroq) {
                out = if (c.mode == "raw") body else VoxaTextProcessor.basicClean(body)
            } else {
                emitPhase("busy", "Polishing…", null)
                val instr = if (c.mode == "custom") c.custom else (VoxaTextProcessor.MODE_PROMPTS[c.mode] ?: "")
                val terms = st.dict.joinToString(", ") { it.to }.ifBlank { "(none)" }
                val prompt = "$instr\nSpell these terms exactly: $terms.\nKeep any URLs or snippet text exactly as written. ${VoxaTextProcessor.SMART_INSTRUCTIONS}\nReturn ONLY the final text with no preamble, quotes or explanation.\nDictated text:\n\"\"\"$body\"\"\""
                val big = c.mode == "email" || c.mode == "custom"
                val polished = try {
                    VoxaGroqClient.chat(c.groqKey, prompt, big)
                } catch (e: Exception) {
                    log("AI cleanup failed: ${e.message}")
                    null
                }
                out = VoxaTextProcessor.applyDict(polished ?: VoxaTextProcessor.basicClean(body), st.dict)
            }
            out = VoxaTextProcessor.restoreTokens(out) + trail
        }

        val now = System.currentTimeMillis()
        val wc = VoxaTextProcessor.countWords(out)
        val rwc = VoxaTextProcessor.countWords(raw)
        st.hist.add(0, HistEntry(now, raw, out, wc, rwc, secs, c.mode))
        while (st.hist.size > 500) st.hist.removeAt(st.hist.lastIndex)
        if (c.engine == "groq") {
            st.use.add(UsageEntry(now, secs))
            st.use.sortBy { it.t }
        }
        VoxaStore.save(context, st)
        emitDataUpdated()

        if (c.autoPaste) {
            emitPhase("busy", "Pasting…", null)
            val pasted = pasteOutput(context, out, enter)
            log("Total ${SystemClock.elapsedRealtime() - tStart} ms (${if (pasted) "pasted" else "copied to clipboard — press Ctrl+V"})")
            if (c.notify && pasted) {
                showPasteNotification(context, "Pasted $wc words")
            }
        }
        emitPhase("idle", "Ready to listen", out)
    }

    fun pasteOutput(context: Context, text: String, pressEnter: Boolean): Boolean {
        val acc = VoxaAccessibilityService.instance
        if (acc != null) {
            val ok = acc.pasteTextAtCursor(text, pressEnter)
            if (ok) return true
        }
        copyToClipboard(context, text)
        return false
    }

    fun copyToClipboard(context: Context, text: String) {
        mainHandler.post {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Voxa", text))
        }
    }

    private fun showPasteNotification(context: Context, body: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(NOTIFY_CHANNEL_ID, "Voxa Dictation", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val n = NotificationCompat.Builder(context, NOTIFY_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Voxa")
            .setContentText(body)
            .setAutoCancel(true)
            .build()
        nm.notify(2026, n)
    }
}
