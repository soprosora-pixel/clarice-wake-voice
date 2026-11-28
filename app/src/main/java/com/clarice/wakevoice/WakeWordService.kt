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
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.sqrt

class WakeWordService : Service() {

    companion object {
        const val CHANNEL_ID = "clarice_wake_channel"
        const val NOTIFICATION_ID = 1
        const val ENDPOINT_URL = "http://127.0.0.1:8000/audio"
        const val PREFS_NAME = "clarice_wake_prefs"
        const val KEY_ENDPOINT_URL = "endpoint_url"
        const val KEY_TRANSCRIPT_LOG = "transcript_log"

        const val ACTION_TRANSCRIPT = "com.clarice.wakevoice.ACTION_TRANSCRIPT"
        const val ACTION_STATUS = "com.clarice.wakevoice.ACTION_STATUS"
        const val EXTRA_TEXT = "extra_text"
        const val EXTRA_STATUS_MSG = "extra_status_msg"
        const val EXTRA_IS_RUNNING = "extra_is_running"

        const val SAMPLE_RATE = 16000
        private const val FRAME_MS = 100
        private const val PRE_ROLL_FRAMES = 6
        private const val SILENCE_END_FRAMES = 9
        private const val MIN_SPEECH_FRAMES = 3
        private const val MAX_UTTERANCE_FRAMES = 100
        private const val COMMAND_WINDOW_MS = 16000L
        private const val MAX_LOG_LINES = 50

        private val WAKE_REGEX = Regex(
            """^(?:(?:oi|ei|ol[aá]|ok|hey|al[oô])\s+)?(claric[ea]|clariss[ea]|claris|clarece|laric[ea])\b[,.:;!?\s]*(.*)$""",
            RegexOption.IGNORE_CASE
        )
        private val ANYWHERE_WAKE_REGEX = Regex(
            """\b(?:oi|ei|ol[aá]|ok)\s+(claric[ea]|clariss[ea]|claris|clarece|laric[ea])\b[,.:;!?\s]*(.*)$""",
            RegexOption.IGNORE_CASE
        )
        private val END_CONVERSATION_REGEX = Regex(
            """^(?:obrigad[oa]|tchau|encerrar|parar(?:\s+conversa)?|pode\s+parar)\b""",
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
    private var agcEffect: AutomaticGainControl? = null
    private var nsEffect: NoiseSuppressor? = null
    private var recordingThread: Thread? = null
    private var uploadExecutor: ExecutorService? = null

    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady = false
    private var activeMediaPlayer: MediaPlayer? = null

    @Volatile
    private var isRecording = false
    @Volatile
    private var isSpeaking = false
    @Volatile
    private var speakCooldownUntilMs = 0L
    @Volatile
    private var commandWindowUntilMs = 0L

    private val conversationHistory = mutableListOf<Pair<String, String>>()

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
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
        initLocalTts()
    }

    private fun initLocalTts() {
        try {
            tts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val res = tts?.setLanguage(Locale("pt", "BR"))
                    ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
                    tts?.setSpeechRate(1.05f)
                }
            }
        } catch (_: Exception) {}
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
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
        broadcastStatus("🎙️ Ouvindo… diga \"Oi Clarice\"", running = true)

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

        var inSpeech = false
        var speechFrames = 0
        var silenceFrames = 0
        var totalUtteranceFrames = 0
        var noiseFloorRms = 40.0
        var lastMeterMs = 0L

        while (isRecording && !Thread.currentThread().isInterrupted) {
            val read = audioRecord?.read(buffer, 0, buffer.size) ?: -1
            if (read <= 0) continue

            val now = System.currentTimeMillis()
            if (isSpeaking || now < speakCooldownUntilMs) {
                preRoll.clear()
                if (inSpeech) {
                    speechBuffer.reset()
                    inSpeech = false
                    speechFrames = 0
                    silenceFrames = 0
                    totalUtteranceFrames = 0
                }
                continue
            }

            val rms = computeRms(buffer, read)
            val threshold = max(55.0, noiseFloorRms * 2.1)
            val isVoice = rms >= threshold

            if (!inSpeech && !isVoice) {
                noiseFloorRms = (noiseFloorRms * 0.92 + rms * 0.08).coerceIn(20.0, 180.0)
            }

            if (now - lastMeterMs >= 450L && !inSpeech) {
                lastMeterMs = now
                val modeTag = if (now < commandWindowUntilMs) "💬 Pode falar seu comando…" else "🎙️ Diga \"Oi Clarice\""
                broadcastStatus("$modeTag (mic RMS: ${rms.toInt()})", running = true)
            }

            val pcmBytes = shortsToLittleEndianBytes(buffer, read)

            if (!inSpeech) {
                if (preRoll.size >= PRE_ROLL_FRAMES) {
                    preRoll.removeFirst()
                }
                preRoll.addLast(pcmBytes)

                if (isVoice) {
                    inSpeech = true
                    speechFrames = 1
                    silenceFrames = 0
                    totalUtteranceFrames = preRoll.size
                    speechBuffer.reset()
                    for (frame in preRoll) {
                        speechBuffer.write(frame)
                    }
                    preRoll.clear()
                    broadcastStatus("🎤 Captando fala…", running = true)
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
        executor.execute {
            processUtterance(url, pcmBytes)
        }
    }

    private fun processUtterance(audioUrl: String, pcmBytes: ByteArray) {
        val request = Request.Builder()
            .url(audioUrl)
            .post(pcmBytes.toRequestBody("audio/pcm;rate=16000".toMediaType()))
            .build()

        val text = try {
            client.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    broadcastStatus("Erro HTTP ${response.code} em $audioUrl", running = isServiceRunning)
                    return
                }
                JSONObject(rawBody).optString("text", "").trim()
            }
        } catch (e: Exception) {
            broadcastStatus("Falha ao enviar áudio para $audioUrl: ${e.message ?: "offline"}", running = isServiceRunning)
            return
        }

        if (text.isBlank()) return

        val (isWake, inlineCommand) = extractWakeAndCommand(text)
        val inCommandWindow = System.currentTimeMillis() < commandWindowUntilMs

        if (!isWake && !inCommandWindow) {
            logLine("🎤 $text")
            return
        }

        if (isWake && inlineCommand.isBlank()) {
            logLine("🔔 Você: $text")
            commandWindowUntilMs = System.currentTimeMillis() + COMMAND_WINDOW_MS
            updateNotificationText("Clarice ouvindo comando…")
            broadcastStatus("💬 Clarice ativada — pode falar!", running = true)
            val greet = "Oi! Estou ouvindo, pode falar."
            logLine("✨ Clarice: $greet")
            speakReply(audioUrl, greet, audioBase64 = "")
            commandWindowUntilMs = System.currentTimeMillis() + COMMAND_WINDOW_MS
            return
        }

        val commandToRun = if (isWake) inlineCommand else text
        if (END_CONVERSATION_REGEX.containsMatchIn(commandToRun.trim())) {
            commandWindowUntilMs = 0L
            logLine("🗣️ Você: $commandToRun")
            val bye = "Certo, quando precisar é só dizer Oi Clarice."
            logLine("✨ Clarice: $bye")
            speakReply(audioUrl, bye, audioBase64 = "")
            return
        }

        logLine("${if (isWake) "🔔 " else "🗣️ "}Você: $commandToRun")
        executeClariceCommand(audioUrl, commandToRun)
    }

    private fun extractWakeAndCommand(rawText: String): Pair<Boolean, String> {
        val normalized = Normalizer.normalize(rawText, Normalizer.Form.NFC).trim()
        val m1 = WAKE_REGEX.find(normalized)
        if (m1 != null) {
            return true to m1.groupValues.getOrElse(2) { "" }.trim()
        }
        val m2 = ANYWHERE_WAKE_REGEX.find(normalized)
        if (m2 != null) {
            return true to m2.groupValues.getOrElse(2) { "" }.trim()
        }
        return false to normalized
    }

    private fun executeClariceCommand(audioUrl: String, commandText: String) {
        val cmdUrl = deriveRouteUrl(audioUrl, "command")
        broadcastStatus("⏳ Clarice processando: \"$commandText\"", running = true)
        updateNotificationText("Processando: $commandText")

        val histArray = JSONArray()
        for ((role, msg) in conversationHistory.takeLast(8)) {
            histArray.put(JSONObject().put("role", role).put("text", msg))
        }
        val bodyJson = JSONObject()
            .put("text", commandText)
            .put("history", histArray)
            .put("speak", true)
            .toString()

        val req = Request.Builder()
            .url(cmdUrl)
            .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        try {
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errMsg = "Erro ao consultar Clarice (HTTP ${resp.code})."
                    logLine("⚠️ $errMsg")
                    speakReply(audioUrl, errMsg, audioBase64 = "")
                    return
                }
                val json = JSONObject(raw)
                val reply = json.optString("reply", "").trim().ifEmpty { "Pronto." }
                val audioB64 = json.optString("audio_base64", "")

                conversationHistory.add("user" to commandText)
                conversationHistory.add("assistant" to reply)
                while (conversationHistory.size > 16) {
                    conversationHistory.removeAt(0)
                }

                logLine("✨ Clarice: $reply")
                updateNotificationText("Clarice: $reply")
                speakReply(audioUrl, reply, audioBase64 = audioB64)
                commandWindowUntilMs = System.currentTimeMillis() + COMMAND_WINDOW_MS
                broadcastStatus("💬 Pode continuar ou dizer \"Oi Clarice\"", running = true)
            }
        } catch (e: Exception) {
            val errMsg = "Não consegui falar com o servidor da Clarice."
            logLine("⚠️ $errMsg (${e.message})")
            speakReply(audioUrl, errMsg, audioBase64 = "")
        }
    }

    private fun speakReply(audioUrl: String, text: String, audioBase64: String) {
        isSpeaking = true
        broadcastStatus("🔊 Clarice respondendo…", running = true)
        try {
            var b64 = audioBase64
            if (b64.isBlank()) {
                b64 = fetchTtsAudioBase64(audioUrl, text)
            }
            if (b64.isNotBlank() && playMp3Base64Blocking(b64)) {
                return
            }
            speakLocalTtsBlocking(text)
        } finally {
            speakCooldownUntilMs = System.currentTimeMillis() + 450L
            isSpeaking = false
        }
    }

    private fun fetchTtsAudioBase64(audioUrl: String, text: String): String {
        return try {
            val ttsUrl = deriveRouteUrl(audioUrl, "tts")
            val body = JSONObject().put("text", text).toString()
            val req = Request.Builder()
                .url(ttsUrl)
                .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return ""
                JSONObject(resp.body?.string().orEmpty()).optString("audio_base64", "")
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun playMp3Base64Blocking(b64: String): Boolean {
        var tmpFile: File? = null
        return try {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            tmpFile = File.createTempFile("clarice_reply_", ".mp3", cacheDir)
            tmpFile.writeBytes(bytes)

            val doneLatch = CountDownLatch(1)
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(tmpFile.absolutePath)
                setOnCompletionListener { doneLatch.countDown() }
                setOnErrorListener { _, _, _ ->
                    doneLatch.countDown()
                    true
                }
                prepare()
                start()
            }
            activeMediaPlayer = player
            doneLatch.await(45, TimeUnit.SECONDS)
            try { player.release() } catch (_: Exception) {}
            activeMediaPlayer = null
            true
        } catch (_: Exception) {
            false
        } finally {
            try { tmpFile?.delete() } catch (_: Exception) {}
        }
    }

    private fun speakLocalTtsBlocking(text: String) {
        val engine = tts
        if (engine == null || !ttsReady) return
        val clean = text.replace(Regex("""[*`#>]"""), " ").take(600)
        val uttId = "clarice_${System.currentTimeMillis()}"
        val latch = CountDownLatch(1)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (utteranceId == uttId) latch.countDown()
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == uttId) latch.countDown()
            }
        })
        engine.speak(clean, TextToSpeech.QUEUE_FLUSH, null, uttId)
        latch.await(30, TimeUnit.SECONDS)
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

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Clarice Wake Voice")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pending)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    override fun onDestroy() {
        isRecording = false
        isServiceRunning = false
        isSpeaking = false
        recordingThread?.interrupt()
        try { agcEffect?.release() } catch (_: Exception) {}
        try { nsEffect?.release() } catch (_: Exception) {}
        try { audioRecord?.stop() } catch (_: Exception) {}
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
        try { activeMediaPlayer?.release() } catch (_: Exception) {}
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        uploadExecutor?.shutdownNow()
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
