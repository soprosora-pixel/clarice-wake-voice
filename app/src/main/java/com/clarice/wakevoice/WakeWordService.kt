package com.clarice.wakevoice

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.sqrt

class WakeWordService : Service() {

    companion object {
        const val CHANNEL_ID = "clarice_wake_channel"
        const val NOTIFICATION_ID = 1
        const val ENDPOINT_URL = "http://127.0.0.1:8000/audio"
        const val CLARICE_APP_URL = "http://127.0.0.1:8080/"
        const val PREFS_NAME = "clarice_wake_prefs"
        const val KEY_ENDPOINT_URL = "endpoint_url"
        const val KEY_TRANSCRIPT_LOG = "transcript_log"

        const val ACTION_TRANSCRIPT = "com.clarice.wakevoice.ACTION_TRANSCRIPT"
        const val ACTION_STATUS = "com.clarice.wakevoice.ACTION_STATUS"
        const val ACTION_STOP_SPEAKING = "com.clarice.wakevoice.ACTION_STOP_SPEAKING"
        const val EXTRA_TEXT = "extra_text"
        const val EXTRA_STATUS_MSG = "extra_status_msg"
        const val EXTRA_IS_RUNNING = "extra_is_running"

        const val SAMPLE_RATE = 16000
        private const val FRAME_MS = 100
        private const val PRE_ROLL_FRAMES = 3
        private const val SILENCE_END_FRAMES = 4
        private const val MIN_SPEECH_FRAMES = 3
        private const val MAX_UTTERANCE_FRAMES = 65
        private const val MAX_BARGE_FRAMES = 25
        private const val BARGE_SILENCE_END_FRAMES = 3
        private const val COMMAND_WINDOW_MS = 7000L
        private const val POST_SPEECH_COOLDOWN_MS = 1000L
        private const val MAX_LOG_LINES = 50

        private val WAKE_GREETING_REGEX = Regex(
            """^(?:oi|ei|ol[aá]|ok|hey|al[oô]|fala)\s+(claric[ea]|clariss[ea]|claris|clarece|clari)\b[,.:;!?\s]*(.*)$""",
            RegexOption.IGNORE_CASE
        )
        private val WAKE_NAME_CMD_REGEX = Regex(
            """^(claric[ea]|clariss[ea]|claris|clarece)\b[,.:;!?\s]+(.+)$""",
            RegexOption.IGNORE_CASE
        )
        private val WAKE_ANYWHERE_REGEX = Regex(
            """\b(?:oi|ei|ol[aá]|ok|hey|al[oô])\s+(claric[ea]|clariss[ea]|claris|clarece)\b[,.:;!?\s]*(.*)$""",
            RegexOption.IGNORE_CASE
        )
        private val STOP_SPEAKING_REGEX = Regex(
            """\b(?:cal[ae]\s*(?:a\s*)?boc[ao]|calaboc[ao]|car[ao]\s*a?\s*boca|fic[ae]\s+quiet[ao]|quiet[ao]|sil[eê]ncio|par[ae]\s+de\s+falar|par[ae]\s+claric[ea]|pode\s+parar|chega|basta)\b""",
            RegexOption.IGNORE_CASE
        )
        private val NOISE_ONLY_REGEX = Regex(
            """^(?:obrigad[oa]\s+por\s+assistir.*|legendas?.*|inscreva-se.*|subtitles.*|am[eé]m|[eé]|ah+|hm+|sim\.?|n[aã]o\.?|tchau\.?|e\s+a[ií][.!?]*)$""",
            RegexOption.IGNORE_CASE
        )

        @Volatile
        var isServiceRunning: Boolean = false
            private set

        fun normalizeEndpointUrl(raw: String): String {
            var cleaned = raw.trim().ifEmpty { ENDPOINT_URL }
            if (!cleaned.startsWith("http://") && !cleaned.startsWith("https://")) {
                cleaned = "http://$cleaned"
            }
            cleaned = cleaned.trimEnd('/')
            if (!cleaned.endsWith("/audio") && !cleaned.contains("/audio?")) {
                cleaned = "$cleaned/audio"
            }
            return cleaned
        }

        fun getEndpointUrl(context: Context): String {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val saved = prefs.getString(KEY_ENDPOINT_URL, null)
            return if (saved.isNullOrBlank()) ENDPOINT_URL else normalizeEndpointUrl(saved)
        }

        fun setEndpointUrl(context: Context, url: String): String {
            val normalized = normalizeEndpointUrl(url)
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ENDPOINT_URL, normalized)
                .apply()
            return normalized
        }

        fun deriveRouteUrl(endpointUrl: String, route: String): String {
            val base = endpointUrl.substringBefore("?").trimEnd('/')
            val root = if (base.endsWith("/audio")) base.removeSuffix("/audio") else base
            return "$root/$route"
        }

        fun getHealthUrl(endpointUrl: String): String = deriveRouteUrl(endpointUrl, "health")

        fun getTranscriptHistory(context: Context): String {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_TRANSCRIPT_LOG, "") ?: ""
        }

        fun appendTranscriptHistory(context: Context, line: String): String {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val current = prefs.getString(KEY_TRANSCRIPT_LOG, "") ?: ""
            val lines = current.split('\n').filter { it.isNotBlank() }.toMutableList()
            lines.add(line)
            val trimmed = if (lines.size > MAX_LOG_LINES) lines.takeLast(MAX_LOG_LINES) else lines
            val updated = trimmed.joinToString("\n")
            prefs.edit().putString(KEY_TRANSCRIPT_LOG, updated).apply()
            return updated
        }

        fun clearTranscriptHistory(context: Context) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_TRANSCRIPT_LOG)
                .apply()
        }
    }

    private var audioRecord: AudioRecord? = null
    private var aecEffect: AcousticEchoCanceler? = null
    private var agcEffect: AutomaticGainControl? = null
    private var nsEffect: NoiseSuppressor? = null
    private var recordingThread: Thread? = null
    private var uploadExecutor: ExecutorService? = null
    private var bargeInExecutor: ExecutorService? = null

    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady = false
    private val playerLock = Any()
    private var activeMediaPlayer: MediaPlayer? = null
    private var activeTempAudioFile: File? = null
    @Volatile
    private var activeCommandCall: Call? = null

    @Volatile
    private var isRecording = false
    @Volatile
    private var isSpeaking = false
    @Volatile
    private var speakCooldownUntilMs = 0L
    @Volatile
    private var commandWindowUntilMs = 0L
    @Volatile
    private var openCommandWindowAfterSpeech = false
    @Volatile
    private var speechSeq = 0L

    private val activeGeneration = AtomicLong(0L)
    private val conversationHistory = mutableListOf<Pair<String, String>>()

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(50, TimeUnit.SECONDS)
        .build()

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Clarice::WakeLock").apply {
            acquire(10 * 60 * 60 * 1000L)
        }
        uploadExecutor = Executors.newSingleThreadExecutor()
        bargeInExecutor = Executors.newSingleThreadExecutor()
        initLocalTts()
    }

    private fun initLocalTts() {
        try {
            tts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val res = tts?.setLanguage(Locale("pt", "BR"))
                    ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
                    tts?.setSpeechRate(1.15f)
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) {
                            onPlaybackFinished(utteranceId)
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            onPlaybackFinished(utteranceId)
                        }
                    })
                }
            }
        } catch (_: Exception) {}
    }

    private fun onPlaybackFinished(utteranceId: String?) {
        val currentTag = "clarice_${speechSeq}"
        if (utteranceId == null || utteranceId == currentTag) {
            speakCooldownUntilMs = System.currentTimeMillis() + POST_SPEECH_COOLDOWN_MS
            isSpeaking = false
            if (openCommandWindowAfterSpeech) {
                openCommandWindowAfterSpeech = false
                commandWindowUntilMs = System.currentTimeMillis() + COMMAND_WINDOW_MS
            }
            val msg = if (System.currentTimeMillis() < commandWindowUntilMs) {
                "💬 Pode falar seu comando…"
            } else {
                "🎙️ Aguardando \"Oi Clarice\""
            }
            broadcastStatus(msg, running = isServiceRunning)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SPEAKING) {
            stopPlayback(silent = false)
            return START_STICKY
        }

        val hasMicPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasMicPerm) {
            isServiceRunning = false
            broadcastStatus("Permissão de microfone não concedida.", running = false)
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification("Diga \"Oi Clarice\"…")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            isServiceRunning = false
            broadcastStatus("Falha ao iniciar serviço de microfone: ${e.message}", running = false)
            stopSelf()
            return START_NOT_STICKY
        }

        startRecording()
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startRecording() {
        if (isRecording) return
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val frameShorts = SAMPLE_RATE * FRAME_MS / 1000
        val recordBufBytes = minBuf.coerceAtLeast(frameShorts * 2 * 4)

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            recordBufBytes
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            isServiceRunning = false
            broadcastStatus("Não foi possível inicializar o microfone (16kHz mono).", running = false)
            stopSelf()
            return
        }

        try {
            if (AcousticEchoCanceler.isAvailable()) {
                aecEffect = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
            }
            if (AutomaticGainControl.isAvailable()) {
                agcEffect = AutomaticGainControl.create(recorder.audioSessionId)?.apply { enabled = true }
            }
            if (NoiseSuppressor.isAvailable()) {
                nsEffect = NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) {}

        audioRecord = recorder
        recorder.startRecording()
        isRecording = true
        isServiceRunning = true
        broadcastStatus("🎙️ Aguardando \"Oi Clarice\"", running = true)

        recordingThread = Thread {
            captureLoop(frameShorts)
        }.apply {
            name = "ClaricePcmCapture"
            start()
        }
    }

    private fun captureLoop(frameShorts: Int) {
        val buffer = ShortArray(frameShorts)
        val preRoll = ArrayDeque<ByteArray>(PRE_ROLL_FRAMES + 1)
        val speechBuffer = ByteArrayOutputStream()
        val bargeBuffer = ByteArrayOutputStream()

        var inSpeech = false
        var speechFrames = 0
        var silenceFrames = 0
        var totalUtteranceFrames = 0

        var inBarge = false
        var bargeSpeechFrames = 0
        var bargeSilenceFrames = 0
        var bargeTotalFrames = 0
        var speakingRmsFloor = 180.0

        var noiseFloorRms = 45.0
        var lastMeterMs = 0L

        while (isRecording && !Thread.currentThread().isInterrupted) {
            val read = audioRecord?.read(buffer, 0, buffer.size) ?: -1
            if (read <= 0) continue

            val now = System.currentTimeMillis()
            val rms = computeRms(buffer, read)
            val pcmBytes = shortsToLittleEndianBytes(buffer, read)

            // Cooldown right after TTS stops to reject room echo tail
            if (!isSpeaking && now < speakCooldownUntilMs) {
                preRoll.clear()
                if (inSpeech) {
                    speechBuffer.reset()
                    inSpeech = false
                    speechFrames = 0
                    silenceFrames = 0
                    totalUtteranceFrames = 0
                }
                if (inBarge) {
                    bargeBuffer.reset()
                    inBarge = false
                    bargeSpeechFrames = 0
                    bargeSilenceFrames = 0
                    bargeTotalFrames = 0
                }
                continue
            }

            // While Clarice is speaking, monitor on a separate barge-in channel ONLY for "cala a boca" or explicit "Oi Clarice"
            if (isSpeaking) {
                if (inSpeech) {
                    speechBuffer.reset()
                    inSpeech = false
                    speechFrames = 0
                    silenceFrames = 0
                    totalUtteranceFrames = 0
                }
                speakingRmsFloor = (speakingRmsFloor * 0.90 + rms * 0.10).coerceIn(100.0, 1200.0)
                val bargeThreshold = max(220.0, speakingRmsFloor * 1.35)
                val isBargeLoud = rms >= bargeThreshold

                if (!inBarge) {
                    if (preRoll.size >= PRE_ROLL_FRAMES) preRoll.removeFirst()
                    preRoll.addLast(pcmBytes)
                    if (isBargeLoud) {
                        inBarge = true
                        bargeSpeechFrames = 1
                        bargeSilenceFrames = 0
                        bargeTotalFrames = preRoll.size
                        bargeBuffer.reset()
                        for (frame in preRoll) bargeBuffer.write(frame)
                        preRoll.clear()
                    }
                } else {
                    bargeBuffer.write(pcmBytes)
                    bargeTotalFrames += 1
                    if (isBargeLoud) {
                        bargeSpeechFrames += 1
                        bargeSilenceFrames = 0
                    } else {
                        bargeSilenceFrames += 1
                    }
                    if (bargeSilenceFrames >= BARGE_SILENCE_END_FRAMES || bargeTotalFrames >= MAX_BARGE_FRAMES) {
                        if (bargeSpeechFrames >= 3) {
                            enqueueBargeInCheck(bargeBuffer.toByteArray())
                        }
                        bargeBuffer.reset()
                        inBarge = false
                        bargeSpeechFrames = 0
                        bargeSilenceFrames = 0
                        bargeTotalFrames = 0
                    }
                }
                continue
            }

            if (inBarge) {
                bargeBuffer.reset()
                inBarge = false
                bargeSpeechFrames = 0
                bargeSilenceFrames = 0
                bargeTotalFrames = 0
            }

            val threshold = max(72.0, noiseFloorRms * 2.35)
            val isVoice = rms >= threshold

            if (!inSpeech && !isVoice) {
                noiseFloorRms = (noiseFloorRms * 0.92 + rms * 0.08).coerceIn(22.0, 180.0)
            }

            if (now - lastMeterMs >= 600L && !inSpeech) {
                lastMeterMs = now
                val modeTag = if (now < commandWindowUntilMs) "💬 Pode falar seu comando…" else "🎙️ Aguardando \"Oi Clarice\""
                broadcastStatus("$modeTag (mic: ${rms.toInt()})", running = true)
            }

            if (!inSpeech) {
                if (preRoll.size >= PRE_ROLL_FRAMES) preRoll.removeFirst()
                preRoll.addLast(pcmBytes)

                if (isVoice) {
                    inSpeech = true
                    speechFrames = 1
                    silenceFrames = 0
                    totalUtteranceFrames = preRoll.size
                    speechBuffer.reset()
                    for (frame in preRoll) speechBuffer.write(frame)
                    preRoll.clear()
                    broadcastStatus("🎤 Ouvindo fala…", running = true)
                }
            } else {
                speechBuffer.write(pcmBytes)
                totalUtteranceFrames += 1
                if (isVoice) {
                    speechFrames += 1
                    silenceFrames = 0
                } else {
                    silenceFrames += 1
                }

                val endBySilence = silenceFrames >= SILENCE_END_FRAMES
                val endByMaxLen = totalUtteranceFrames >= MAX_UTTERANCE_FRAMES
                if (endBySilence || endByMaxLen) {
                    if (speechFrames >= MIN_SPEECH_FRAMES) {
                        enqueueAudioUpload(speechBuffer.toByteArray())
                    }
                    speechBuffer.reset()
                    inSpeech = false
                    speechFrames = 0
                    silenceFrames = 0
                    totalUtteranceFrames = 0
                }
            }
        }
    }

    private fun computeRms(samples: ShortArray, length: Int): Double {
        if (length <= 0) return 0.0
        var sumSq = 0.0
        for (i in 0 until length) {
            val v = samples[i].toDouble()
            sumSq += v * v
        }
        return sqrt(sumSq / length)
    }

    private fun shortsToLittleEndianBytes(samples: ShortArray, length: Int): ByteArray {
        val out = ByteArray(length * 2)
        for (i in 0 until length) {
            val s = samples[i].toInt()
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun enqueueAudioUpload(pcmBytes: ByteArray) {
        val executor = uploadExecutor ?: return
        if (executor.isShutdown || pcmBytes.isEmpty()) return
        val url = getEndpointUrl(this)
        val gen = activeGeneration.get()
        executor.execute {
            if (gen != activeGeneration.get()) return@execute
            processUtterance(url, pcmBytes, duringPlayback = false, gen = gen)
        }
    }

    private fun enqueueBargeInCheck(pcmBytes: ByteArray) {
        val executor = bargeInExecutor ?: return
        if (executor.isShutdown || pcmBytes.isEmpty()) return
        val url = getEndpointUrl(this)
        val gen = activeGeneration.get()
        executor.execute {
            if (gen != activeGeneration.get()) return@execute
            processUtterance(url, pcmBytes, duringPlayback = true, gen = gen)
        }
    }

    private fun transcribePcmSync(audioUrl: String, pcmBytes: ByteArray): String? {
        val request = Request.Builder()
            .url(audioUrl)
            .post(pcmBytes.toRequestBody("audio/pcm;rate=16000".toMediaType()))
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    broadcastStatus("Erro HTTP ${response.code} em $audioUrl", running = isServiceRunning)
                    return null
                }
                JSONObject(rawBody).optString("text", "").trim()
            }
        } catch (_: Exception) {
            broadcastStatus("Falha de conexão com $audioUrl", running = isServiceRunning)
            null
        }
    }

    private fun processUtterance(audioUrl: String, pcmBytes: ByteArray, duringPlayback: Boolean, gen: Long) {
        val text = transcribePcmSync(audioUrl, pcmBytes)?.trim().orEmpty()
        if (text.isBlank()) return

        // Always honor stop-speaking commands immediately regardless of generation or playback state
        if (STOP_SPEAKING_REGEX.containsMatchIn(text)) {
            stopPlayback(silent = false)
            logLine("🔇 Você: $text (fala interrompida)")
            return
        }

        if (gen != activeGeneration.get()) return

        val (wakeKind, inlineCommand) = extractWakeAndCommand(text)

        // While Clarice is speaking, ignore her own TTS echo / background speech unless explicit greeting wake + command
        if (duringPlayback) {
            if (wakeKind == WakeKind.GREETING && inlineCommand.length >= 3 && !NOISE_ONLY_REGEX.matches(inlineCommand)) {
                stopPlayback(silent = true)
                val newGen = activeGeneration.get()
                logLine("🔔 Você: $inlineCommand")
                executeClariceCommand(audioUrl, inlineCommand, newGen)
            }
            return
        }

        val inCommandWindow = System.currentTimeMillis() < commandWindowUntilMs
        if (wakeKind == WakeKind.NONE && !inCommandWindow) {
            return
        }

        // Consume single-turn command window so background chatter never loops
        commandWindowUntilMs = 0L

        if (wakeKind == WakeKind.NONE) {
            val cleaned = text.trim()
            if (cleaned.length < 4 || NOISE_ONLY_REGEX.matches(cleaned)) {
                return
            }
            logLine("🗣️ Você: $cleaned")
            executeClariceCommand(audioUrl, cleaned, gen)
            return
        }

        if (inlineCommand.isBlank()) {
            logLine("🔔 Você: $text")
            updateNotificationText("Clarice ouvindo seu comando…")
            broadcastStatus("💬 Clarice ativada — pode falar!", running = true)
            speakLocalTtsAsync("Oi?", gen = gen, openWindowAfter = true)
            return
        }

        if (STOP_SPEAKING_REGEX.containsMatchIn(inlineCommand)) {
            stopPlayback(silent = false)
            logLine("🔇 Você: $inlineCommand (fala interrompida)")
            return
        }

        logLine("🔔 Você: $inlineCommand")
        executeClariceCommand(audioUrl, inlineCommand, gen)
    }

    private enum class WakeKind { NONE, GREETING, NAME_WITH_CMD }

    private fun extractWakeAndCommand(rawText: String): Pair<WakeKind, String> {
        val normalized = Normalizer.normalize(rawText, Normalizer.Form.NFC).trim()
        val m1 = WAKE_GREETING_REGEX.find(normalized)
        if (m1 != null) {
            return WakeKind.GREETING to m1.groupValues.getOrElse(2) { "" }.trim()
        }
        val m2 = WAKE_ANYWHERE_REGEX.find(normalized)
        if (m2 != null) {
            return WakeKind.GREETING to m2.groupValues.getOrElse(2) { "" }.trim()
        }
        val m3 = WAKE_NAME_CMD_REGEX.find(normalized)
        if (m3 != null) {
            val cmd = m3.groupValues.getOrElse(2) { "" }.trim()
            if (cmd.length >= 3 && !NOISE_ONLY_REGEX.matches(cmd)) {
                return WakeKind.NAME_WITH_CMD to cmd
            }
        }
        return WakeKind.NONE to normalized
    }

    private fun executeClariceCommand(audioUrl: String, commandText: String, gen: Long) {
        if (gen != activeGeneration.get()) return
        val cmdUrl = deriveRouteUrl(audioUrl, "command")
        broadcastStatus("⏳ Clarice pensando…", running = true)
        updateNotificationText("Processando: $commandText")

        val histArray = JSONArray()
        for ((role, msg) in conversationHistory.takeLast(6)) {
            histArray.put(JSONObject().put("role", role).put("text", msg))
        }
        val bodyJson = JSONObject()
            .put("text", commandText)
            .put("history", histArray)
            .put("speak", false)
            .toString()

        val req = Request.Builder()
            .url(cmdUrl)
            .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        val call = client.newCall(req)
        activeCommandCall = call

        try {
            call.execute().use { resp ->
                if (gen != activeGeneration.get()) return
                if (!resp.isSuccessful) {
                    val errMsg = "Erro ao consultar Clarice."
                    logLine("⚠️ $errMsg (HTTP ${resp.code})")
                    speakLocalTtsAsync(errMsg, gen = gen, openWindowAfter = false)
                    return
                }
                val json = JSONObject(resp.body?.string().orEmpty())
                val action = json.optString("action", "")
                if (action == "stop_speaking") {
                    stopPlayback(silent = false)
                    return
                }

                val reply = json.optString("reply", "").trim().ifEmpty { "Pronto." }
                val target = json.optString("target", "")
                val url = json.optString("url", "")
                val launchedByServer = json.optBoolean("launched_by_server", false)

                conversationHistory.add("user" to commandText)
                conversationHistory.add("assistant" to reply)
                while (conversationHistory.size > 12) {
                    conversationHistory.removeAt(0)
                }

                logLine("✨ Clarice: $reply")
                updateNotificationText("Clarice: $reply")
                commandWindowUntilMs = 0L

                if (action == "open_app" && !launchedByServer) {
                    openInstalledOrWebApp(target, url)
                }

                speakLocalTtsAsync(reply, gen = gen, openWindowAfter = false)
            }
        } catch (_: Exception) {
            if (!call.isCanceled() && gen == activeGeneration.get()) {
                val errMsg = "Sem conexão com o servidor da Clarice."
                logLine("⚠️ $errMsg")
                speakLocalTtsAsync(errMsg, gen = gen, openWindowAfter = false)
            }
        } finally {
            if (activeCommandCall === call) activeCommandCall = null
        }
    }

    private fun openInstalledOrWebApp(target: String, url: String) {
        val cleanTarget = target.trim().lowercase(Locale.getDefault())
        try {
            if (cleanTarget.contains("clarice")) {
                val targetUrl = url.ifBlank { CLARICE_APP_URL }
                val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(webIntent)
                return
            }

            val pm = packageManager
            val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = pm.queryIntentActivities(mainIntent, 0)
            val matched = apps.firstOrNull { info ->
                val label = info.loadLabel(pm).toString().lowercase(Locale.getDefault())
                val pkg = info.activityInfo.packageName.lowercase(Locale.getDefault())
                label.contains(cleanTarget) || pkg.contains(cleanTarget)
            }
            if (matched != null) {
                val launch = pm.getLaunchIntentForPackage(matched.activityInfo.packageName)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (launch != null) {
                    startActivity(launch)
                }
            }
        } catch (_: Exception) {}
    }

    private fun speakLocalTtsAsync(text: String, gen: Long, openWindowAfter: Boolean) {
        if (gen != activeGeneration.get()) return
        val clean = text.replace(Regex("""[*`#>]"""), " ").trim().take(500)
        if (clean.isEmpty()) return
        val engine = tts
        if (engine == null || !ttsReady) {
            if (openWindowAfter) {
                commandWindowUntilMs = System.currentTimeMillis() + COMMAND_WINDOW_MS
            }
            return
        }

        speechSeq += 1
        val uttId = "clarice_$speechSeq"
        openCommandWindowAfterSpeech = openWindowAfter
        isSpeaking = true
        broadcastStatus("🔊 Clarice falando… (diga \"cala a boca\" para parar)", running = true)
        engine.speak(clean, TextToSpeech.QUEUE_FLUSH, null, uttId)
    }

    fun stopPlayback(silent: Boolean = true) {
        activeGeneration.incrementAndGet()
        speechSeq += 1
        commandWindowUntilMs = 0L
        openCommandWindowAfterSpeech = false

        try {
            activeCommandCall?.cancel()
        } catch (_: Exception) {}
        activeCommandCall = null

        synchronized(playerLock) {
            try {
                if (activeMediaPlayer?.isPlaying == true) activeMediaPlayer?.stop()
            } catch (_: Exception) {}
            try { activeMediaPlayer?.release() } catch (_: Exception) {}
            activeMediaPlayer = null
            try { activeTempAudioFile?.delete() } catch (_: Exception) {}
            activeTempAudioFile = null
        }

        try {
            tts?.stop()
        } catch (_: Exception) {}

        isSpeaking = false
        speakCooldownUntilMs = System.currentTimeMillis() + POST_SPEECH_COOLDOWN_MS
        if (!silent) {
            updateNotificationText("Aguardando \"Oi Clarice\"…")
            broadcastStatus("🔇 Silenciada — aguardando \"Oi Clarice\"", running = isServiceRunning)
        }
    }

    private fun logLine(rawLine: String) {
        val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val entry = "[$timeStr] $rawLine"
        appendTranscriptHistory(this, entry)
        val intent = Intent(ACTION_TRANSCRIPT).apply {
            setPackage(packageName)
            putExtra(EXTRA_TEXT, entry)
        }
        sendBroadcast(intent)
    }

    private fun broadcastStatus(msg: String, running: Boolean) {
        val intent = Intent(ACTION_STATUS).apply {
            setPackage(packageName)
            putExtra(EXTRA_STATUS_MSG, msg)
            putExtra(EXTRA_IS_RUNNING, running)
        }
        sendBroadcast(intent)
    }

    private fun updateNotificationText(content: String) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, buildNotification(content))
        } catch (_: Exception) {}
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Clarice Wake Word",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Escuta 'Oi Clarice' em 16kHz mono e executa comandos por voz" }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)

        val stopSpeakIntent = Intent(this, WakeWordService::class.java).apply {
            action = ACTION_STOP_SPEAKING
        }
        val stopSpeakPending = PendingIntent.getService(this, 1, stopSpeakIntent, PendingIntent.FLAG_IMMUTABLE)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Clarice Wake Voice")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pending)
            .addAction(android.R.drawable.ic_media_pause, "Calar", stopSpeakPending)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    override fun onDestroy() {
        isRecording = false
        isServiceRunning = false
        stopPlayback(silent = true)
        recordingThread?.interrupt()
        try { aecEffect?.release() } catch (_: Exception) {}
        try { agcEffect?.release() } catch (_: Exception) {}
        try { nsEffect?.release() } catch (_: Exception) {}
        try { audioRecord?.stop() } catch (_: Exception) {}
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
        try { tts?.shutdown() } catch (_: Exception) {}
        uploadExecutor?.shutdownNow()
        bargeInExecutor?.shutdownNow()
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
        broadcastStatus("🔴 Parado", running = false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
