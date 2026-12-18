package app.voxa.dictation

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale
import kotlin.math.min

/**
 * Hands-free "Hey Voxa" wake-word listener powered by Android's built-in SpeechRecognizer
 * with N-best phonetic, merged-word, and consonant-skeleton matching.
 *
 * Reliability & power guarantees:
 * - Never binds SpeechRecognizer when wakeWordEnabled == false (0% CPU, 0 MB extra RAM).
 * - Automatically pauses on ACTION_SCREEN_OFF and resumes on ACTION_SCREEN_ON / ACTION_USER_PRESENT.
 * - Optionally sleeps whenever no editable text box or keyboard is visible on screen.
 * - Reuses the active SpeechRecognizer across re-arms to avoid Samsung binder churn.
 * - Rotates RecognitionService candidates on hard errors and recovers from silent hangs via watchdog.
 * - Destroys its SpeechRecognizer synchronously before triggering VoxaEngine for conflict-free dictation.
 */
class VoxaWakeWordManager(
    private val context: Context,
    private val onWakeTriggered: () -> Unit
) {
    companion object {
        @Volatile
        var liveStatus: String = "Off"
            private set

        private const val COOLDOWN_MS = 1600L
        private const val FAST_REARM_MS = 70L
        private const val BUSY_REARM_MS = 650L
        private const val ERROR_REARM_MS = 1100L
        private const val WATCHDOG_MS = 12_000L

        private val VOXA_VARIANTS = setOf(
            "voxa", "boxa", "foxa", "voksa", "woksa", "boksa", "baksa", "vaksa",
            "vauxa", "voxer", "boxer", "boxers", "boxsa", "waksha", "vaksha",
            "vox", "box", "foxer", "vocksa", "bocksa", "voixa", "voksha", "boksha",
            "vaxa", "waksa", "voka", "boka", "woka", "vosa", "bosa", "fosa",
            "voca", "bossa", "roxa", "moxa", "loxa", "buxa", "baxa", "baxter",
            "volksa", "volks", "faux", "fox"
        )

        private val TWO_WORD_VOXA = setOf(
            "vox a", "vox sa", "vok sa", "box a", "box of", "box are", "box at",
            "fox a", "fox are", "walk so", "walks a", "works a"
        )

        private val GREETING_WORDS = setOf(
            "hey", "hay", "hi", "he", "ok", "okay", "yo", "a", "eh", "oh",
            "they", "say", "way", "pay"
        )

        private val STRICT_GREETINGS = setOf("hey", "hay", "hi", "ok", "okay", "he", "yo")

        private val MERGED_VOXA_RE = Regex(
            "\\b(?:hey|hay|hi|he|ok|okay|yo|a|eh)\\s*(?:voxa|boxa|foxa|voksa|woksa|boksa|baksa|vaksa|vauxa|voxer|boxer|boxsa|waksha|vaksha|vocksa|bocksa|voixa|voksha|boksha|vaxa|waksa|voka|boka|woka|vosa|bosa|bossa|voca|baxter|volksa|vox\\s+a|vox\\s+sa|vok\\s+sa|box\\s+a|fox\\s+a)\\b",
            RegexOption.IGNORE_CASE
        )

        private val PHONETIC_BLOCKLIST = setOf(
            "because", "focus", "focused", "backup", "bucket", "pocket", "picture",
            "factor", "vector", "doctor", "bigger", "worker", "walker", "backer"
        )
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var enabled = false
    @Volatile private var listening = false
    @Volatile private var screenOn = true
    @Volatile private var smartTextFieldOnly = true
    @Volatile private var editableOnScreen = true
    @Volatile private var wakeWord = "voxa"
    @Volatile private var lastTriggerMs = 0L

    private var recognizer: SpeechRecognizer? = null
    private var recognizerBoundIndex = -1
    private var screenReceiverRegistered = false
    private var candidateIndex = 0
    private var consecutiveHardErrors = 0

    private val rearmRunnable = Runnable {
        startListeningIfAllowed(forceRecreate = false)
    }

    private val watchdogRunnable = Runnable {
        if (enabled && shouldListenNow()) {
            listening = false
            destroyRecognizerOnMain()
            scheduleRearm(200L)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenOn = false
                    liveStatus = "Screen off"
                    mainHandler.removeCallbacks(rearmRunnable)
                    mainHandler.removeCallbacks(watchdogRunnable)
                    stopRecognizer()
                }
                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_USER_PRESENT -> {
                    screenOn = isScreenInteractive()
                    if (smartTextFieldOnly) {
                        editableOnScreen = VoxaAccessibilityService.instance?.checkHasVisibleEditableOnScreen() ?: true
                    }
                    if (shouldListenNow()) {
                        mainHandler.removeCallbacks(rearmRunnable)
                        mainHandler.postDelayed(rearmRunnable, 250L)
                    } else if (enabled && smartTextFieldOnly && !editableOnScreen) {
                        liveStatus = "Sleeping (no text box)"
                    }
                }
            }
        }
    }

    private fun shouldListenNow(): Boolean {
        if (!enabled || !screenOn || VoxaEngine.phase != "idle") return false
        if (smartTextFieldOnly && VoxaAccessibilityService.instance != null && !editableOnScreen) {
            return false
        }
        return true
    }

    private fun isScreenInteractive(): Boolean {
        return try {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isInteractive
        } catch (_: Exception) {
            true
        }
    }

    fun configure(isEnabled: Boolean, wakeName: String, smartOnly: Boolean = true) {
        val newWake = wakeName.trim().lowercase(Locale.US).ifBlank { "voxa" }
        wakeWord = newWake
        smartTextFieldOnly = smartOnly
        enabled = isEnabled
        screenOn = isScreenInteractive()

        if (!enabled) {
            liveStatus = "Off"
            stop()
            return
        }

        registerScreenReceiverIfNeeded()
        if (smartTextFieldOnly) {
            val acc = VoxaAccessibilityService.instance
            editableOnScreen = acc?.checkHasVisibleEditableOnScreen() ?: true
            VoxaAccessibilityService.onEditablePresenceChanged = { hasBox ->
                onEditableContextChanged(hasBox)
            }
        } else {
            VoxaAccessibilityService.onEditablePresenceChanged = null
            editableOnScreen = true
        }

        if (shouldListenNow()) {
            mainHandler.removeCallbacks(rearmRunnable)
            mainHandler.postDelayed(rearmRunnable, 150L)
        } else {
            liveStatus = when {
                !screenOn -> "Screen off"
                VoxaEngine.phase != "idle" -> "Paused (dictating)"
                else -> "Sleeping (no text box)"
            }
            mainHandler.removeCallbacks(rearmRunnable)
            mainHandler.removeCallbacks(watchdogRunnable)
            stopRecognizer()
        }
    }

    private fun onEditableContextChanged(hasEditable: Boolean) {
        editableOnScreen = hasEditable
        if (!enabled || !smartTextFieldOnly) return
        if (shouldListenNow()) {
            mainHandler.removeCallbacks(rearmRunnable)
            mainHandler.postDelayed(rearmRunnable, 60L)
        } else {
            liveStatus = "Sleeping (no text box)"
            mainHandler.removeCallbacks(rearmRunnable)
            mainHandler.removeCallbacks(watchdogRunnable)
            stopRecognizer()
        }
    }

    fun onEnginePhaseChanged(phase: String) {
        if (!enabled) return
        if (phase == "idle") {
            screenOn = isScreenInteractive()
            if (smartTextFieldOnly) {
                editableOnScreen = VoxaAccessibilityService.instance?.checkHasVisibleEditableOnScreen() ?: true
            }
            if (shouldListenNow()) {
                mainHandler.removeCallbacks(rearmRunnable)
                mainHandler.postDelayed(rearmRunnable, 420L)
            } else {
                liveStatus = if (!screenOn) "Screen off" else "Sleeping (no text box)"
            }
        } else {
            liveStatus = "Paused (dictating)"
            mainHandler.removeCallbacks(rearmRunnable)
            mainHandler.removeCallbacks(watchdogRunnable)
            stopRecognizer()
        }
    }

    fun stop() {
        enabled = false
        liveStatus = "Off"
        mainHandler.removeCallbacks(rearmRunnable)
        mainHandler.removeCallbacks(watchdogRunnable)
        VoxaAccessibilityService.onEditablePresenceChanged = null
        unregisterScreenReceiverIfNeeded()
        stopRecognizer()
    }

    private fun registerScreenReceiverIfNeeded() {
        if (screenReceiverRegistered) return
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            appContext.registerReceiver(screenReceiver, filter)
            screenReceiverRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterScreenReceiverIfNeeded() {
        if (!screenReceiverRegistered) return
        try {
            appContext.unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
        screenReceiverRegistered = false
    }

    private fun destroyRecognizerOnMain() {
        listening = false
        val r = recognizer
        recognizer = null
        recognizerBoundIndex = -1
        if (r != null) {
            try { r.cancel() } catch (_: Exception) {}
            try { r.destroy() } catch (_: Exception) {}
        }
    }

    private fun stopRecognizer() {
        listening = false
        mainHandler.post {
            destroyRecognizerOnMain()
        }
    }

    private fun scheduleRearm(delayMs: Long, forceRecreate: Boolean = false) {
        mainHandler.removeCallbacks(rearmRunnable)
        if (!shouldListenNow()) return
        if (forceRecreate) {
            mainHandler.postDelayed({ startListeningIfAllowed(forceRecreate = true) }, delayMs)
        } else {
            mainHandler.postDelayed(rearmRunnable, delayMs)
        }
    }

    private fun resetWatchdog() {
        mainHandler.removeCallbacks(watchdogRunnable)
        if (shouldListenNow()) {
            mainHandler.postDelayed(watchdogRunnable, WATCHDOG_MS)
        }
    }

    private fun createRecognizer(candidates: List<ComponentName?>): SpeechRecognizer? {
        for (offset in candidates.indices) {
            val idx = (candidateIndex + offset) % candidates.size
            val comp = candidates[idx]
            try {
                val sr = if (comp != null) {
                    SpeechRecognizer.createSpeechRecognizer(appContext, comp)
                } else {
                    SpeechRecognizer.createSpeechRecognizer(appContext)
                }
                candidateIndex = idx
                recognizerBoundIndex = idx
                return sr
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun buildListenIntent(): Intent {
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 8)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 2800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1400L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1100L)
        }
    }

    private fun startListeningIfAllowed(forceRecreate: Boolean) {
        mainHandler.post {
            if (!shouldListenNow() || listening) return@post
            if (!VoxaEngine.hasMicPermission(appContext)) {
                liveStatus = "Needs mic permission"
                return@post
            }

            val candidates = VoxaEngine.findRecognitionServiceCandidates(appContext)
            if (forceRecreate || recognizer == null || recognizerBoundIndex != candidateIndex) {
                destroyRecognizerOnMain()
                val sr = createRecognizer(candidates)
                if (sr == null) {
                    liveStatus = "Recognizer unavailable"
                    VoxaEngine.logExternal("Wake: SpeechRecognizer unavailable")
                    return@post
                }
                sr.setRecognitionListener(recognitionListener)
                recognizer = sr
            }

            val sr = recognizer ?: return@post
            listening = true
            resetWatchdog()

            try {
                sr.startListening(buildListenIntent())
                liveStatus = "Listening"
            } catch (e: Exception) {
                listening = false
                liveStatus = "Retrying…"
                VoxaEngine.logExternal("Wake startListening error: ${e.message}")
                destroyRecognizerOnMain()
                if (candidates.size > 1) {
                    candidateIndex = (candidateIndex + 1) % candidates.size
                }
                scheduleRearm(ERROR_REARM_MS, forceRecreate = true)
            }
        }
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            consecutiveHardErrors = 0
            if (listening) {
                liveStatus = "Listening"
                resetWatchdog()
            }
        }

        override fun onBeginningOfSpeech() {
            resetWatchdog()
        }

        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            resetWatchdog()
        }

        override fun onError(error: Int) {
            listening = false
            mainHandler.removeCallbacks(watchdogRunnable)
            if (!shouldListenNow()) return

            val isBenign = error == SpeechRecognizer.ERROR_NO_MATCH ||
                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            if (isBenign) {
                consecutiveHardErrors = 0
                scheduleRearm(FAST_REARM_MS, forceRecreate = false)
                return
            }

            consecutiveHardErrors++
            if (consecutiveHardErrors <= 3 || consecutiveHardErrors % 5 == 0) {
                VoxaEngine.logExternal("Wake SpeechRecognizer error code=$error")
            }

            // Rotate recognition service candidate on hard errors (e.g. CLIENT/AUDIO/SERVER/LANGUAGE)
            val candidates = VoxaEngine.findRecognitionServiceCandidates(appContext)
            val shouldRotate = error != SpeechRecognizer.ERROR_RECOGNIZER_BUSY && candidates.size > 1
            destroyRecognizerOnMain()
            if (shouldRotate) {
                candidateIndex = (candidateIndex + 1) % candidates.size
            }

            val delay = when (error) {
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> BUSY_REARM_MS
                else -> (ERROR_REARM_MS * consecutiveHardErrors.coerceAtMost(3))
            }
            liveStatus = if (consecutiveHardErrors >= 3) "Retrying (err $error)" else "Listening"
            scheduleRearm(delay, forceRecreate = true)
        }

        override fun onResults(results: Bundle?) {
            listening = false
            mainHandler.removeCallbacks(watchdogRunnable)
            consecutiveHardErrors = 0
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            if (checkMatches(matches)) return
            scheduleRearm(FAST_REARM_MS, forceRecreate = false)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            resetWatchdog()
            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            checkMatches(matches)
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun checkMatches(candidates: List<String>): Boolean {
        if (!shouldListenNow()) return false
        for (raw in candidates) {
            if (isWakePhrase(raw)) {
                val now = System.currentTimeMillis()
                if (now - lastTriggerMs < COOLDOWN_MS) return true
                lastTriggerMs = now
                VoxaEngine.logExternal("Wake triggered: \"$raw\"")
                liveStatus = "Triggered"
                mainHandler.removeCallbacks(rearmRunnable)
                mainHandler.removeCallbacks(watchdogRunnable)
                destroyRecognizerOnMain()
                mainHandler.post {
                    if (VoxaEngine.phase == "idle") {
                        onWakeTriggered()
                    }
                }
                return true
            }
        }
        return false
    }

    private fun looksPhoneticallyLikeVoxa(word: String): Boolean {
        if (word.length !in 3..8) return false
        if (word in PHONETIC_BLOCKLIST) return false
        if (word in VOXA_VARIANTS) return true
        if (levenshtein(word, "voxa") <= 1 || levenshtein(word, "boxa") <= 1 || levenshtein(word, "voxer") <= 1) {
            return true
        }
        // Consonant skeleton check: starts with v/w/b/f, followed by x/ks/k/c/s sound
        val first = word[0]
        if (first != 'v' && first != 'w' && first != 'b' && first != 'f') return false
        val hasVelarOrX = word.contains('x') || word.contains("ks") || word.contains("cs") ||
            word.contains("ck") || word.contains("ksh") || word.contains("ka") || word.contains("ca")
        if (hasVelarOrX && word.length in 4..7) return true
        return false
    }

    private fun isWakePhrase(raw: String): Boolean {
        val cleaned = raw.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty()) return false

        val target = wakeWord.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")
        val isDefaultVoxa = target.isEmpty() || target == "voxa"

        if (isDefaultVoxa) {
            if (MERGED_VOXA_RE.containsMatchIn(cleaned)) return true
            val words = cleaned.split(" ")

            // Check two-word splits like "hey box of", "hey vox a", "ok box are"
            for (i in 0 until words.size - 1) {
                val pair = "${words[i]} ${words[i + 1]}"
                if (pair in TWO_WORD_VOXA) {
                    if (i > 0 && words[i - 1] in GREETING_WORDS) return true
                    if (words.size <= 3 && (pair.startsWith("vox") || pair.startsWith("vok"))) return true
                }
            }

            for (i in words.indices) {
                val w = words[i]
                // Preceded by greeting word
                if (i > 0 && words[i - 1] in GREETING_WORDS && looksPhoneticallyLikeVoxa(w)) {
                    return true
                }
                // Standalone short utterance (e.g. "voxa", "boxa", "voksa" when "hey" was clipped)
                if (words.size <= 2 && w.length >= 4 && w in VOXA_VARIANTS && w != "boxer" && w != "boxers" && w != "faux" && w != "volks") {
                    return true
                }
                // Merged token like "heyboxa" / "hayvoxa" / "heyboxer" / "okvoxa"
                for (g in STRICT_GREETINGS) {
                    if (w.startsWith(g) && w.length > g.length + 2) {
                        val rest = w.substring(g.length)
                        if (looksPhoneticallyLikeVoxa(rest)) return true
                    }
                }
            }
            return false
        }

        // Custom wake word matching with greeting prefix + fuzzy edit distance
        val compact = cleaned.replace(" ", "")
        if (compact.contains("hey$target") || compact.contains("hay$target") ||
            compact.contains("ok$target") || compact.contains("okay$target")
        ) {
            return true
        }
        val words = cleaned.split(" ")
        val maxDist = if (target.length <= 5) 1 else 2
        for (i in words.indices) {
            if (i > 0 && words[i - 1] in GREETING_WORDS && levenshtein(words[i], target) <= maxDist) {
                return true
            }
        }
        return false
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in a.indices) {
            curr[0] = i + 1
            for (j in b.indices) {
                val cost = if (a[i] == b[j]) 0 else 1
                curr[j + 1] = min(min(curr[j] + 1, prev[j + 1] + 1), prev[j] + cost)
            }
            System.arraycopy(curr, 0, prev, 0, prev.size)
        }
        return prev[b.length]
    }
}
