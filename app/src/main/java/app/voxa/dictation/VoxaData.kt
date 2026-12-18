package app.voxa.dictation

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class VoxaConfig(
    var engine: String = "groq", // "groq" | "android"
    var groqKey: String = "",
    var holdKeys: List<String> = listOf("AltLeft", "KeyV"),
    var mic: String = "",
    var mode: String = "clean",
    var autoPaste: Boolean = true,
    var aiClean: Boolean = true,
    var notify: Boolean = false,
    var overlay: Boolean = true,
    var pillInteractive: Boolean = true,
    var overlayMode: String = "ball", // "ball" | "edge_tab" | "hidden"
    var edgeTabGesture: String = "pull", // "pull" (~40dp tug + haptic) | "tap"
    var edgeSide: String = "right", // "right" | "left"
    var ballSizeDp: Int = 56, // 44..72dp (18% glow/shadow scales proportionally)
    var ballAnchorXFraction: Float = 0.92f, // remembered horizontal anchor when untucked
    var ballAnchorYFraction: Float = 0.58f, // remembered vertical anchor (0.14..0.86)
    var ballTucked: Boolean = false, // whether floating ball is half-tucked at edge
    var volumeHoldTrigger: Boolean = false, // optional Volume-Down hold trigger for phones
    var custom: String = "Write like a confident founder: short sentences, no fluff.",
    var wake: String = "Voxa",
    var wakeWordEnabled: Boolean = false,
    var wakeSmartTextFieldOnly: Boolean = true,
    var lang: String = "en",
    var hands: Boolean = true
)

data class DictEntry(val from: String, val to: String)
data class SnipEntry(val trigger: String, val text: String)
data class HistEntry(
    val t: Long,
    val raw: String,
    val out: String,
    val words: Int,
    val rw: Int,
    val secs: Double,
    val mode: String
)
data class UsageEntry(val t: Long, val secs: Double)

data class VoxaState(
    var cfg: VoxaConfig = VoxaConfig(),
    val hist: MutableList<HistEntry> = mutableListOf(),
    val use: MutableList<UsageEntry> = mutableListOf(),
    val dict: MutableList<DictEntry> = mutableListOf(
        DictEntry("claude code", "Claude Code"),
        DictEntry("n eight n", "n8n"),
        DictEntry("go high level", "GoHighLevel")
    ),
    val snips: MutableList<SnipEntry> = mutableListOf(
        SnipEntry(
            "my booking link",
            "You can grab a time that works for you here: https://cal.com/your-link"
        )
    )
)

object VoxaStore {
    private const val FILE_NAME = "voxa-data.json"
    private val lock = Any()

    fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    fun readRaw(context: Context): String = synchronized(lock) {
        val f = file(context)
        if (!f.exists()) return@synchronized toJson(VoxaState()).toString()
        try {
            f.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            toJson(VoxaState()).toString()
        }
    }

    fun writeRaw(context: Context, json: String): Boolean = synchronized(lock) {
        try {
            file(context).writeText(json, Charsets.UTF_8)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun load(context: Context): VoxaState = synchronized(lock) {
        val raw = readRaw(context)
        try {
            fromJson(JSONObject(raw))
        } catch (_: Exception) {
            VoxaState()
        }
    }

    fun save(context: Context, state: VoxaState): Boolean = synchronized(lock) {
        writeRaw(context, toJson(state).toString())
    }

    fun updateConfig(context: Context, transform: (VoxaConfig) -> Unit) = synchronized(lock) {
        val st = load(context)
        transform(st.cfg)
        save(context, st)
    }

    fun fromJson(root: JSONObject): VoxaState {
        val st = VoxaState()
        root.optJSONObject("cfg")?.let { c ->
            val rawMode = c.optString("overlayMode", st.cfg.overlayMode)
            val overlayMode = when (rawMode) {
                "ball", "edge_tab", "hidden" -> rawMode
                else -> "ball"
            }
            val rawGesture = c.optString("edgeTabGesture", st.cfg.edgeTabGesture)
            val edgeTabGesture = if (rawGesture == "tap") "tap" else "pull"
            val rawSide = c.optString("edgeSide", st.cfg.edgeSide)
            val edgeSide = if (rawSide == "left") "left" else "right"

            st.cfg = VoxaConfig(
                engine = c.optString("engine", st.cfg.engine),
                groqKey = c.optString("groqKey", st.cfg.groqKey),
                holdKeys = c.optJSONArray("holdKeys")?.let { arr ->
                    (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotEmpty() } }
                }?.takeIf { it.isNotEmpty() } ?: st.cfg.holdKeys,
                mic = c.optString("mic", st.cfg.mic),
                mode = c.optString("mode", st.cfg.mode),
                autoPaste = c.optBoolean("autoPaste", st.cfg.autoPaste),
                aiClean = c.optBoolean("aiClean", st.cfg.aiClean),
                notify = c.optBoolean("notify", st.cfg.notify),
                overlay = c.optBoolean("overlay", st.cfg.overlay),
                pillInteractive = c.optBoolean("pillInteractive", overlayMode != "hidden"),
                overlayMode = overlayMode,
                edgeTabGesture = edgeTabGesture,
                edgeSide = edgeSide,
                ballSizeDp = c.optInt("ballSizeDp", st.cfg.ballSizeDp).coerceIn(44, 72),
                ballAnchorXFraction = c.optDouble("ballAnchorXFraction", st.cfg.ballAnchorXFraction.toDouble()).toFloat().coerceIn(0.0f, 1.0f),
                ballAnchorYFraction = c.optDouble("ballAnchorYFraction", st.cfg.ballAnchorYFraction.toDouble()).toFloat().coerceIn(0.14f, 0.86f),
                ballTucked = c.optBoolean("ballTucked", st.cfg.ballTucked),
                volumeHoldTrigger = c.optBoolean("volumeHoldTrigger", st.cfg.volumeHoldTrigger),
                custom = c.optString("custom", st.cfg.custom),
                wake = c.optString("wake", st.cfg.wake),
                wakeWordEnabled = c.optBoolean("wakeWordEnabled", st.cfg.wakeWordEnabled),
                wakeSmartTextFieldOnly = c.optBoolean("wakeSmartTextFieldOnly", st.cfg.wakeSmartTextFieldOnly),
                lang = c.optString("lang", st.cfg.lang),
                hands = c.optBoolean("hands", st.cfg.hands)
            )
        }
        root.optJSONArray("hist")?.let { arr ->
            st.hist.clear()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                st.hist.add(
                    HistEntry(
                        t = o.optLong("t", 0L),
                        raw = o.optString("raw", ""),
                        out = o.optString("out", ""),
                        words = o.optInt("words", 0),
                        rw = o.optInt("rw", 0),
                        secs = o.optDouble("secs", 0.0),
                        mode = o.optString("mode", "clean")
                    )
                )
            }
        }
        root.optJSONArray("use")?.let { arr ->
            st.use.clear()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                st.use.add(UsageEntry(o.optLong("t", 0L), o.optDouble("secs", 0.0)))
            }
        }
        root.optJSONArray("dict")?.let { arr ->
            st.dict.clear()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                st.dict.add(DictEntry(o.optString("from", ""), o.optString("to", "")))
            }
        }
        root.optJSONArray("snips")?.let { arr ->
            st.snips.clear()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                st.snips.add(SnipEntry(o.optString("trigger", ""), o.optString("text", "")))
            }
        }
        return st
    }

    fun toJson(st: VoxaState): JSONObject {
        val c = JSONObject().apply {
            put("engine", st.cfg.engine)
            put("groqKey", st.cfg.groqKey)
            put("holdKeys", JSONArray(st.cfg.holdKeys))
            put("mic", st.cfg.mic)
            put("mode", st.cfg.mode)
            put("autoPaste", st.cfg.autoPaste)
            put("aiClean", st.cfg.aiClean)
            put("notify", st.cfg.notify)
            put("overlay", st.cfg.overlay)
            put("pillInteractive", st.cfg.pillInteractive)
            put("overlayMode", st.cfg.overlayMode)
            put("edgeTabGesture", st.cfg.edgeTabGesture)
            put("edgeSide", st.cfg.edgeSide)
            put("ballSizeDp", st.cfg.ballSizeDp)
            put("ballAnchorXFraction", st.cfg.ballAnchorXFraction.toDouble())
            put("ballAnchorYFraction", st.cfg.ballAnchorYFraction.toDouble())
            put("ballTucked", st.cfg.ballTucked)
            put("volumeHoldTrigger", st.cfg.volumeHoldTrigger)
            put("custom", st.cfg.custom)
            put("wake", st.cfg.wake)
            put("wakeWordEnabled", st.cfg.wakeWordEnabled)
            put("wakeSmartTextFieldOnly", st.cfg.wakeSmartTextFieldOnly)
            put("lang", st.cfg.lang)
            put("hands", st.cfg.hands)
        }
        val histArr = JSONArray()
        for (h in st.hist) {
            histArr.put(JSONObject().apply {
                put("t", h.t)
                put("raw", h.raw)
                put("out", h.out)
                put("words", h.words)
                put("rw", h.rw)
                put("secs", h.secs)
                put("mode", h.mode)
            })
        }
        val useArr = JSONArray()
        for (u in st.use) {
            useArr.put(JSONObject().apply {
                put("t", u.t)
                put("secs", u.secs)
            })
        }
        val dictArr = JSONArray()
        for (d in st.dict) {
            dictArr.put(JSONObject().apply {
                put("from", d.from)
                put("to", d.to)
            })
        }
        val snipArr = JSONArray()
        for (s in st.snips) {
            snipArr.put(JSONObject().apply {
                put("trigger", s.trigger)
                put("text", s.text)
            })
        }
        return JSONObject().apply {
            put("cfg", c)
            put("hist", histArr)
            put("use", useArr)
            put("dict", dictArr)
            put("snips", snipArr)
        }
    }
}
