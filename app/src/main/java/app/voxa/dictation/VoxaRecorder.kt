package app.voxa.dictation

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

data class RecordedWav(val file: File, val secs: Double)

class VoxaRecorder(private val context: Context) {
    companion object {
        const val SAMPLE_RATE = 16000
        const val CHANNELS = 1
        const val BITS_PER_SAMPLE = 16
        const val BYTES_PER_SEC = SAMPLE_RATE * CHANNELS * (BITS_PER_SAMPLE / 8)
    }

    private var audioRecord: AudioRecord? = null
    private var worker: Thread? = null
    private val recording = AtomicBoolean(false)
    private val pcmBuffer = ByteArrayOutputStream()

    @SuppressLint("MissingPermission")
    fun start(micId: String, onAmplitude: (Float) -> Unit): Boolean {
        if (recording.get()) return true

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf * 2, 4096)

        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufSize
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return false
        }

        if (micId.isNotBlank()) {
            val wantedId = micId.toIntOrNull()
            if (wantedId != null) {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val dev = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
                    .firstOrNull { it.id == wantedId }
                if (dev != null) {
                    record.preferredDevice = dev
                }
            }
        }

        synchronized(pcmBuffer) { pcmBuffer.reset() }
        audioRecord = record
        recording.set(true)
        record.startRecording()

        worker = Thread({
            val chunk = ByteArray(1024)
            while (recording.get()) {
                val read = record.read(chunk, 0, chunk.size)
                if (read > 0) {
                    synchronized(pcmBuffer) {
                        pcmBuffer.write(chunk, 0, read)
                    }
                    var peak = 0f
                    var i = 0
                    while (i + 1 < read) {
                        val lo = chunk[i].toInt() and 0xFF
                        val hi = chunk[i + 1].toInt()
                        val sample = ((hi shl 8) or lo).toShort().toInt()
                        val norm = abs(sample) / 32768f
                        if (norm > peak) peak = norm
                        i += 2
                    }
                    val level = min(1f, sqrt(peak) * 1.4f)
                    onAmplitude(level)
                }
            }
        }, "VoxaRecorderThread").apply { start() }

        return true
    }

    fun stopAndSave(): RecordedWav? {
        if (!recording.compareAndSet(true, false)) return null
        val rec = audioRecord
        audioRecord = null
        try {
            rec?.stop()
        } catch (_: Exception) {
        }
        try {
            worker?.join(600)
        } catch (_: InterruptedException) {
        }
        worker = null
        try {
            rec?.release()
        } catch (_: Exception) {
        }

        val pcm = synchronized(pcmBuffer) {
            val b = pcmBuffer.toByteArray()
            pcmBuffer.reset()
            b
        }
        val secs = pcm.size.toDouble() / BYTES_PER_SEC.toDouble()
        val outFile = File(context.cacheDir, "voxa_rec.wav")
        writeWavFile(outFile, pcm)
        return RecordedWav(outFile, secs)
    }

    fun cancel() {
        if (!recording.compareAndSet(true, false)) return
        val rec = audioRecord
        audioRecord = null
        try {
            rec?.stop()
        } catch (_: Exception) {
        }
        try {
            worker?.join(400)
        } catch (_: InterruptedException) {
        }
        worker = null
        try {
            rec?.release()
        } catch (_: Exception) {
        }
        synchronized(pcmBuffer) { pcmBuffer.reset() }
    }

    private fun writeWavFile(file: File, pcm: ByteArray) {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + pcm.size)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(CHANNELS.toShort())
            putInt(SAMPLE_RATE)
            putInt(BYTES_PER_SEC)
            putShort((CHANNELS * (BITS_PER_SAMPLE / 8)).toShort())
            putShort(BITS_PER_SAMPLE.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcm.size)
        }.array()

        FileOutputStream(file).use { out ->
            out.write(header)
            out.write(pcm)
        }
    }

    fun listInputDevices(): List<Pair<String, String>> {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return am.getDevices(AudioManager.GET_DEVICES_INPUTS).map { dev ->
            val typeLabel = when (dev.type) {
                AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Built-in Mic"
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headset"
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth Mic"
                AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB Mic"
                else -> "Microphone"
            }
            val name = dev.productName?.toString()?.takeIf { it.isNotBlank() }
                ?.let { "$typeLabel ($it)" } ?: "$typeLabel #${dev.id}"
            dev.id.toString() to name
        }
    }
}
