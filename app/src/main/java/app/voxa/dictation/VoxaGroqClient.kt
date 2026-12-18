package app.voxa.dictation

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

object VoxaGroqClient {
    private const val TRANSCRIBE_URL = "https://api.groq.com/openai/v1/audio/transcriptions"
    private const val CHAT_URL = "https://api.groq.com/openai/v1/chat/completions"

    private val modelFails = mutableMapOf<String, Int>()

    fun resetFailures() {
        synchronized(modelFails) { modelFails.clear() }
    }

    fun transcribe(
        apiKey: String,
        wavFile: File,
        language: String,
        promptHint: String
    ): String {
        val boundary = "----VoxaBoundary${UUID.randomUUID().toString().replace("-", "")}"
        val conn = (URL(TRANSCRIBE_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }

        val crlf = "\r\n"
        DataOutputStream(conn.outputStream).use { out ->
            fun writeField(name: String, value: String) {
                out.writeBytes("--$boundary$crlf")
                out.writeBytes("Content-Disposition: form-data; name=\"$name\"$crlf$crlf")
                out.write(value.toByteArray(Charsets.UTF_8))
                out.writeBytes(crlf)
            }

            writeField("model", "whisper-large-v3-turbo")
            writeField("response_format", "text")
            if (language.isNotBlank() && language != "auto") {
                writeField("language", language)
            }
            if (promptHint.isNotBlank()) {
                writeField("prompt", promptHint)
            }

            out.writeBytes("--$boundary$crlf")
            out.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"$crlf")
            out.writeBytes("Content-Type: audio/wav$crlf$crlf")
            FileInputStream(wavFile).use { fis ->
                val buf = ByteArray(8192)
                var n: Int
                while (fis.read(buf).also { n = it } != -1) {
                    out.write(buf, 0, n)
                }
            }
            out.writeBytes(crlf)
            out.writeBytes("--$boundary--$crlf")
            out.flush()
        }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.let {
            BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { br -> br.readText() }
        }?.trim().orEmpty()
        conn.disconnect()

        if (code !in 200..299 || body.startsWith("{\"error\"")) {
            throw RuntimeException(body.take(200).ifBlank { "Groq transcription failed (HTTP $code)" })
        }
        return body
    }

    fun chat(apiKey: String, prompt: String, big: Boolean): String? {
        val model = if (big) "openai/gpt-oss-120b" else "openai/gpt-oss-20b"
        synchronized(modelFails) {
            if ((modelFails[model] ?: 0) >= 2) return null
        }

        val payload = JSONObject().apply {
            put("model", model)
            put("temperature", 0.2)
            put("reasoning_effort", "low")
            put("max_completion_tokens", 2000)
            put(
                "messages",
                JSONArray().put(
                    JSONObject().apply {
                        put("role", "user")
                        put("content", prompt)
                    }
                )
            )
        }.toString()

        val conn = (URL(CHAT_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 25_000
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }

        conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.let {
            BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { br -> br.readText() }
        }?.trim().orEmpty()
        conn.disconnect()

        return try {
            val json = JSONObject(body)
            val content = json.optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content")
                ?.trim()
            if (content.isNullOrEmpty()) {
                synchronized(modelFails) { modelFails[model] = (modelFails[model] ?: 0) + 1 }
                val err = json.optJSONObject("error")?.optString("message") ?: "empty reply (HTTP $code)"
                throw RuntimeException(err)
            }
            content
        } catch (e: Exception) {
            synchronized(modelFails) { modelFails[model] = (modelFails[model] ?: 0) + 1 }
            throw e
        }
    }
}
