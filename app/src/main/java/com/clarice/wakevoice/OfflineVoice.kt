package com.clarice.wakevoice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipInputStream

/** Private, local models. PCM stays in memory. No HTTP, system voice, or other microphone. */
class OfflineVoice(context: Context) {
    private val app = context.applicationContext
    private val output = Executors.newSingleThreadExecutor()
    private val epoch = AtomicLong()
    private var model: Model? = null
    private var dora: OfflineTts? = null
    private var greeting: GeneratedAudio? = null
    @Volatile private var closed = false
    @Volatile var failed = false
        private set
    @Volatile var prepared = false
        private set

    companion object {
        const val HELLO = "Oi, chefe!"
        // The voice index is specific to kokoro-int8-multi-lang-v1_0, not v1_1.
        const val PF_DORA = 42
        @Synchronized private fun unpack(app: Context): File {
            val base = app.noBackupFilesDir
            val done = File(base, "voice20-1")
            if (done.isDirectory) return done
            val temp = File(base, "voice20-tmp")
            if (temp.exists()) check(temp.deleteRecursively())
            check(temp.mkdirs())
            val prefix = temp.canonicalPath + File.separator
            ZipInputStream(app.assets.open("voice20.zip").buffered(65536)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val file = File(temp, entry.name)
                    check(file.canonicalPath.startsWith(prefix))
                    if (!entry.isDirectory) {
                        file.parentFile?.mkdirs()
                        file.outputStream().buffered().use { zip.copyTo(it, 65536) }
                    }
                    zip.closeEntry()
                }
            }
            check(File(temp, "dora/model.onnx").length() > 0 && File(temp, "pt").isDirectory)
            check(temp.renameTo(done))
            return done
        }

        fun chunks(text: String): List<String> {
            val parts = mutableListOf<String>()
            var left = text.trim()
            while (left.length > 140) {
                val end = left.lastIndexOfAny(charArrayOf('.', '?', '!', ',', ';', ':'), 139)
                var n = if (end >= 40) end+1 else left.lastIndexOf(' ', 139).takeIf { it > 0 } ?: 140
                if (Character.isHighSurrogate(left[n-1])) n--
                parts.add(left.take(n).trim())
                left = left.drop(n).trimStart()
            }
            if (left.isNotEmpty()) parts.add(left)
            return parts
        }
    }

    @Synchronized private fun speechModel(): Model {
        check(!closed)
        return model ?: Model(File(unpack(app), "pt").absolutePath).also { model = it; prepared = true; failed = false }
    }

    // Only one decoder is live. Concatenate completed and final segments instead of dropping the first.
    @Synchronized fun decode(pcm: ByteArray): String {
        val recognizer = Recognizer(speechModel(), 16000f)
        return try {
            val parts = ArrayList<String>()
            fun add(result: String) {
                val text = JSONObject(result).optString("text").trim()
                if (text.isNotEmpty()) parts.add(text)
            }
            if (recognizer.acceptWaveForm(pcm, pcm.size)) add(recognizer.result)
            add(recognizer.finalResult)
            parts.joinToString(" ")
        } finally { recognizer.close() }
    }

    // Only used by the playback worker or by the isolated instrumentation test.
    fun render(text: String): GeneratedAudio {
        check(!closed)
        if (text == HELLO) greeting?.let { return it }
        val dir = File(unpack(app), "dora")
        val tts = dora ?: OfflineTts(config = OfflineTtsConfig(model = OfflineTtsModelConfig(
            kokoro = OfflineTtsKokoroModelConfig(
                model = File(dir, "model.onnx").path,
                voices = File(dir, "voices.bin").path,
                tokens = File(dir, "tokens.txt").path,
                dataDir = File(dir, "espeak-ng-data").path,
                lang = "pt-br"
            ), numThreads = 2
        ))).also {
            check(it.numSpeakers() > PF_DORA)
            dora = it
        }
        return tts.generate(text, PF_DORA, 1.08f).also {
            check(it.sampleRate > 0 && it.samples.isNotEmpty())
            if (text == HELLO) greeting = it
        }
    }

    fun warm() {
        output.execute {
            runCatching { speechModel() }
                .onSuccess { prepared = true; MatrixSnapshot.mark(MatrixSnapshot.Event.VOSK_READY) }
                .onFailure { failed = true; MatrixSnapshot.mark(MatrixSnapshot.Event.VOSK_FAILED) }
            if (!closed) runCatching { render(HELLO) }
                .onSuccess { MatrixSnapshot.mark(MatrixSnapshot.Event.DORA_READY) }
                .onFailure { MatrixSnapshot.mark(MatrixSnapshot.Event.DORA_FAILED) }
        }
    }

    fun stop() { epoch.incrementAndGet() }

    @Synchronized fun speak(text: String, finished: (Boolean) -> Unit) {
        if (closed) return
        val request = epoch.incrementAndGet()
        output.execute {
            val ok = runCatching {
                for (part in chunks(text)) {
                    if (closed || epoch.get() != request) return@execute
                    val audio = render(part)
                    if (closed || epoch.get() != request) return@execute
                    play(audio, request)
                }
            }.isSuccess
            if (!closed && epoch.get() == request) finished(ok)
        }
    }

    private fun play(audio: GeneratedAudio, request: Long) {
        val mono = AudioFormat.CHANNEL_OUT_MONO
        val pcm = AudioFormat.ENCODING_PCM_FLOAT
        val min = AudioTrack.getMinBufferSize(audio.sampleRate, mono, pcm)
        check(min > 0)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(pcm).setSampleRate(audio.sampleRate)
                .setChannelMask(mono).build())
            .setBufferSizeInBytes(maxOf(2*min, 8192))
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        try {
            track.play()
            val samples = audio.samples
            var pos = 0
            val deadline = SystemClock.elapsedRealtime() + 3000L + samples.size*1000L/audio.sampleRate
            while (pos < samples.size && epoch.get() == request) {
                val written = track.write(samples, pos, minOf(1024, samples.size-pos), AudioTrack.WRITE_NON_BLOCKING)
                check(written >= 0 && SystemClock.elapsedRealtime() < deadline)
                if (written == 0) SystemClock.sleep(8)
                pos += written
            }
            while (epoch.get() == request && track.playbackHeadPosition < pos) {
                check(SystemClock.elapsedRealtime() < deadline)
                SystemClock.sleep(10)
            }
        } finally {
            runCatching { track.pause(); track.flush() }
            track.release()
        }
    }

    fun close() {
        closed = true
        stop()
        output.execute {
            dora?.release()
            dora = null
            greeting = null
            synchronized(this) { model?.close(); model = null }
        }
        output.shutdown()
    }
}
