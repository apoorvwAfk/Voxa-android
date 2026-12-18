package app.voxa.dictation

import java.util.regex.Pattern

object VoxaTextProcessor {
    private val FILL = Regex("""\b(um+|uh+|erm|uhm|you know|i mean|sort of|kind of)\b[,.]?\s*""", RegexOption.IGNORE_CASE)
    private val NEED_AI = Regex("""\b(actually|i mean|no wait|scratch that|rather)\b|\b(one|first)\b.*\b(two|second)\b""", RegexOption.IGNORE_CASE)
    private val PRESS_ENTER = Regex("""[\s,.]*\b(press|hit)\s+enter\b[\s.!]*$""", RegexOption.IGNORE_CASE)
    private val NEW_PARA = Regex("""[\s,.]*\bnew\s+paragraph\b[\s,.]*""", RegexOption.IGNORE_CASE)
    private val NEW_LINE = Regex("""[\s,.]*\b(new\s+line|next\s+line)\b[\s,.]*""", RegexOption.IGNORE_CASE)
    private val TRAILING_NL = Regex("""(\[\[N[PL]\]\]\s*)+$""")

    const val SMART_INSTRUCTIONS =
        "Also: if the speaker corrects themselves (\"actually\", \"I mean\", \"no wait\", \"scratch that\"), keep only the corrected version. " +
        "If they list things with number or sequence words (\"one … two …\", \"first … second …\"), format them as a numbered list with one item per line. " +
        "Keep the tokens [[NL]] and [[NP]] exactly as written."

    val MODE_PROMPTS = mapOf(
        "clean" to "Clean up this dictated text: remove filler words (um, uh, like, you know), false starts and repetitions, fix punctuation, capitalization and obvious mis-hearings. Keep the speaker's wording, tone and meaning. If the speaker corrects themselves (\"no wait, I mean…\"), keep only the correction.",
        "email" to "Turn this dictated text into a polished, friendly, professional email body. Use short paragraphs. Keep every fact and request. Do not invent a subject, names or a signature that were not said.",
        "chat" to "Turn this dictated text into a short, casual chat message for Slack or a text. Lowercase is fine, no greeting or sign-off, keep it brief and natural.",
        "prompt" to "Turn this dictated text into a clear, well-structured prompt for an AI coding assistant. Keep every requirement, file name and technical term exactly. Use short paragraphs or a numbered list of steps where it helps. Do not add requirements that were not said.",
        "notes" to "Turn this dictated text into concise bullet-point notes using \"- \" bullets. Keep every fact, number, name and action item.",
        "custom" to "",
        "raw" to ""
    )

    fun countWords(s: String): Int = s.trim().split(Regex("\\s+")).count { it.isNotEmpty() }

    private val HEY_VOXA_MERGED = Regex(
        "\\b(?:hey|hay|he)\\s*(?:voxa|boxa|foxa|voksa|woksa|boksa|baksa|vaksa|vauxa|voxer|boxer|boxsa|waksha|vaksha|vox\\s+a|box\\s+a)\\b",
        RegexOption.IGNORE_CASE
    )
    private val VOXA_ASR_VARIANTS = Regex(
        "\\b(voxa|boxa|foxa|voksa|woksa|boksa|baksa|vaksa|vauxa|voxer|boxer|boxsa|waksha|vaksha|vox\\s+a|vox\\s+sa|box\\s+a)\\b",
        RegexOption.IGNORE_CASE
    )

    fun applyDict(input: String, dict: List<DictEntry>): String {
        var s = HEY_VOXA_MERGED.replace(input, "Hey Voxa")
        s = VOXA_ASR_VARIANTS.replace(s, "Voxa")
        for (d in dict) {
            if (d.from.isBlank()) continue
            val pat = Regex("\\b" + Pattern.quote(d.from) + "\\b", RegexOption.IGNORE_CASE)
            s = pat.replace(s) { Regex.escapeReplacement(d.to) }
        }
        return s
    }

    fun applySnips(input: String, snips: List<SnipEntry>): String {
        var s = input
        for (n in snips) {
            if (n.trigger.isBlank()) continue
            val pat = Regex("\\b" + Pattern.quote(n.trigger) + "\\b[.!]?", RegexOption.IGNORE_CASE)
            s = pat.replace(s) { Regex.escapeReplacement(n.text) }
        }
        return s
    }

    fun basicClean(input: String): String {
        var s = FILL.replace(input, "")
            .replace(Regex("""\s+([,.!?])"""), "$1")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
        if (s.isEmpty()) return s
        s = s[0].uppercaseChar() + s.substring(1)
        if (!Regex("""[.!?]$""").containsMatchIn(s)) s += "."
        return s
    }

    data class VoiceCmdResult(val text: String, val pressEnter: Boolean)

    fun extractVoiceCommands(input: String): VoiceCmdResult {
        var enter = false
        var s = PRESS_ENTER.replace(input) {
            enter = true
            ""
        }
        s = NEW_PARA.replace(s, " [[NP]] ")
        s = NEW_LINE.replace(s, " [[NL]] ")
        return VoiceCmdResult(s.trim(), enter)
    }

    fun stripTrailingNewlineTokens(input: String): Pair<String, String> {
        var trail = ""
        val cleaned = TRAILING_NL.replace(input) { m ->
            trail = if (m.value.contains("NP")) "\n\n" else "\n"
            ""
        }
        return cleaned to trail
    }

    fun restoreTokens(input: String): String {
        var s = input
            .replace(Regex("""\s*\[\[NP\]\]\s*"""), "\n\n")
            .replace(Regex("""\s*\[\[NL\]\]\s*"""), "\n")
        s = Regex("""(\n)([a-z])""").replace(s) { m ->
            m.groupValues[1] + m.groupValues[2].uppercase()
        }
        return s.trim()
    }

    fun matchWakeCommand(raw: String, wakeName: String): String? {
        val safeWake = wakeName.replace(Regex("""[^\w]"""), "").ifEmpty { "Voxa" }
        val wakePattern = if (safeWake.equals("Voxa", ignoreCase = true)) {
            "(?:voxa|boxa|foxa|voksa|woksa|boksa|baksa|vaksa|vauxa|voxer|vox|boxa)"
        } else {
            safeWake
        }
        val re = Regex("""^\s*(hey|hay|ok|okay|hi)[,]?\s+$wakePattern[,.!]?\s*""", RegexOption.IGNORE_CASE)
        return if (re.containsMatchIn(raw)) re.replaceFirst(raw, "").trim() else null
    }

    fun needsAiCleanup(text: String, cfg: VoxaConfig): Boolean {
        if (cfg.mode == "raw" || !cfg.aiClean) return false
        if (cfg.mode == "clean" && countWords(text) < 7 && !NEED_AI.containsMatchIn(text)) return false
        return true
    }

    fun buildPromptHint(dict: List<DictEntry>): String {
        val terms = listOf("Voxa") + dict.map { it.to }
        return terms.distinct().joinToString(", ")
            .replace(Regex("""[^\w ,.\-]"""), "")
            .take(400)
    }
}
