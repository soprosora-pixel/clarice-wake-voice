package com.clarice.wakevoice

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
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
        const val KEY_SELECTED_PROVIDER = "selected_provider"
        const val KEY_AUDIO_BOOST = "audio_boost_enabled"
        const val DEFAULT_PROVIDER = "clarice_agente"
        const val WAKE_GREETING_TEXT = "Oi, chefe, tudo bom com você?"

        const val ACTION_TRANSCRIPT = "com.clarice.wakevoice.ACTION_TRANSCRIPT"
        const val ACTION_STATUS = "com.clarice.wakevoice.ACTION_STATUS"
        const val ACTION_STOP_SPEAKING = "com.clarice.wakevoice.ACTION_STOP_SPEAKING"
        const val ACTION_END_SESSION = "com.clarice.wakevoice.ACTION_END_SESSION"
        const val EXTRA_TEXT = "extra_text"
        const val EXTRA_STATUS_MSG = "extra_status_msg"
        const val EXTRA_IS_RUNNING = "extra_is_running"

        @Volatile var micLabel = "🎙️ Aguardando “Oi, Clarice”"
            private set
        const val SAMPLE_RATE = 16000
        private const val FRAME_MS = 80
        @Volatile internal var voiceTest: ((String, Int) -> Unit)? = null
        private const val SESSION_TIMEOUT_MS = 60_000L
        private const val POST_SPEECH_COOLDOWN_MS = 240L
        private const val WAKELOCK_RENEW_MS = 4 * 60 * 60 * 1000L
        private const val MAX_LOG_LINES = 60

        private val WAKE_GREETING_REGEX = Regex(
            """^(?:oi[te]?|oie|ei|ol[aá]|ok|hey|al[oô]|fala|hoje|o\s+)?\s*[,]?\s*(?:re)?(clar[ií](?:c[ea]|ss[ea]|s[ei]|s)|clarece|clari|lice|lariss[ae])\b[,.:;!?\s]*(.*)$""",
            RegexOption.IGNORE_CASE
        )
        private val WAKE_NAME_CMD_REGEX = Regex(
            """^(?:re)?(clar[ií](?:c[ea]|ss[ea]|s[ei]|s)|clarece|clari|lice|lariss[ae])\b[,.:;!?\s]+(.+)$""",
            RegexOption.IGNORE_CASE
        )
        private val WAKE_ANYWHERE_REGEX = Regex(
            """\b(?:oi[te]?|oie|ei|ol[aá]|ok|hey|al[oô])\s*[,]?\s*(?:re)?(clar[ií](?:c[ea]|ss[ea]|s[ei]|s)|clarece|clari|lice|lariss[ae])\b[,.:;!?\s]*(.*)$""",
            RegexOption.IGNORE_CASE
        )
        private val STOP_SPEAKING_REGEX = Regex(
            """\b(?:cal[ae]\s*(?:a\s*)?boc[ao]|calaboc[ao]|car[ao]\s*a?\s*boca|fic[ae]\s+quiet[ao]|quiet[ao]|sil[eê]ncio|par[ae]\s+de\s+falar|pode\s+parar|chega|basta)\b|^\s*(?:(?:oi[, ]+)?claric[ea]\s*[, ]*)?(?:par[ae]|cancela|deixa\s+pra\s+l[aá])(?:\s+(?:tudo|com\s+isso|agora|por\s+favor))?[, .!?]*$""",
            RegexOption.IGNORE_CASE
        )
        private val NOISE_ONLY_REGEX = Regex(
            """^(?:obrigad[oa]\s+por\s+assistir.*|legendas?.*|inscreva-se.*|subtitles.*|am[eé]m|[eé]|ah+|hm+|sim\.?|n[aã]o\.?|e\s+a[ií][.!?]*)$""",
            RegexOption.IGNORE_CASE
        )

        data class TurnTrace(
            val utteranceId: Long,
            val engine: String,
            val rawTranscript: String,
            val normalizedIntent: String,
            val targetApp: String,
            val actionExecuted: String,
            val observedResult: String,
            val sttMs: Long,
            val parseMs: Long,
            val execMs: Long,
            val totalMs: Long,
        )

        private val traceBuffer = ArrayDeque<TurnTrace>()
        @Volatile var lastSpeechDiagnostics: AndroidSpeechBridge.Diagnostics? = null
            private set

        fun recentTraces(): List<TurnTrace> = synchronized(traceBuffer) { traceBuffer.toList() }

        fun clearTraces() = synchronized(traceBuffer) { traceBuffer.clear() }

        private fun recordTrace(t: TurnTrace) = synchronized(traceBuffer) {
            traceBuffer.addLast(t)
            while (traceBuffer.size > 20) traceBuffer.removeFirst()
        }

        @Volatile
        var isServiceRunning: Boolean = false
            private set

        @Volatile
        var isSessionActive: Boolean = false
            private set

        @Volatile
        var activeWatchDeadlineMs: Long = 0L

        fun isWatchAuthorized(): Boolean {
            return isServiceRunning && isSessionActive && System.currentTimeMillis() < activeWatchDeadlineMs
        }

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
            if (normalized != ENDPOINT_URL && ClariceWatchService.optedIn(context)) {
                ClariceWatchService.enableLocal(context, false)
            }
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

        fun normalizeSelectedProvider(raw: String?): String {
            return when ((raw ?: "").trim().lowercase(Locale.ROOT)) {
                "clarice_padrao", "padrao", "freellmapi" -> "clarice_padrao"
                "agy", "clarice" -> "agy"
                "agy2", "agy 2" -> "agy2"
                else -> "clarice_agente"
            }
        }

        fun getProviderDisplayName(provider: String?): String {
            return when (normalizeSelectedProvider(provider)) {
                "clarice_padrao" -> "Clarice Padrão"
                "agy" -> "AGY"
                "agy2" -> "AGY 2"
                else -> "Clarice Agente"
            }
        }

        fun getSelectedProvider(context: Context): String {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return normalizeSelectedProvider(prefs.getString(KEY_SELECTED_PROVIDER, DEFAULT_PROVIDER))
        }

        fun setSelectedProvider(context: Context, provider: String): String {
            val norm = normalizeSelectedProvider(provider)
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_SELECTED_PROVIDER, norm)
                .apply()
            return norm
        }

        fun isAudioBoostEnabled(context: Context): Boolean {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUDIO_BOOST, true)
        }

        fun setAudioBoostEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_AUDIO_BOOST, enabled)
                .apply()
        }

    }

    private var audioRecord: AudioRecord? = null
    private var aecEffect: AcousticEchoCanceler? = null
    private var nsEffect: NoiseSuppressor? = null
    @Volatile
    private var micSilencedByOs = false
    private var recordingCallback: Any? = null
    private var recordingThread: Thread? = null
    private var uploadExecutor: ExecutorService? = null
    private var bargeInExecutor: ExecutorService? = null
    private val brainLane = VoiceCapture.turnLane()
    @Volatile private var runningStt = false
    @Volatile private var activeSttCall: Call? = null
    @Volatile private var cue = ""
    @Volatile private var nativeReady = false
    @Volatile private var lastCueOwner: ClariceWatchService? = null

    // The UI and non-interactive overlay reflect the same capture state.
    private fun signal(state: String, force: Boolean = false) {
        val owner = ClariceWatchService.instance
        if (!force && state == cue && owner === lastCueOwner) return
        if (micSilencedByOs && state == "Preparando microfone") MatrixSnapshot.mark(MatrixSnapshot.Event.MIC_BLOCKED)
        cue = state
        lastCueOwner = owner
        ClariceWatchService.showVoiceState(if (isWatchAuthorized()) state else "")
        val label = when (state) {
            "FALE" -> "🟢 FALE"
            "Ouvindo" -> "🎙️ Ouvindo…"
            "" -> "🎙️ Aguardando “Oi, Clarice”"
            else -> "🟠 $state"
        }
        micLabel = label
        if (isServiceRunning) {
            broadcastStatus(label, true)
            updateNotificationText(label)
        }
    }

    private fun refreshCue(collecting: Boolean, cooling: Boolean, force: Boolean = false) {
        val state = when {
            !isServiceRunning || !isRecording || voiceTest != null -> ""
            isSpeaking -> "Falando"
            micPausedForNative && !nativeReady -> "Preparando microfone"
            runningStt -> "Entendendo"
            ClariceWatchService.runningAction() -> "Executando"
            collecting -> "Ouvindo"
            !isWatchAuthorized() -> ""
            cooling || micSilencedByOs -> "Preparando microfone"
            !streamFinishedForActiveGen -> "Pensando"
            else -> "FALE"
        }
        signal(state, force)
    }

    private var tts: TextToSpeech? = null
    private var speechBridge: AndroidSpeechBridge? = null
    private val utteranceSeq = AtomicLong(0L)
    @Volatile
    private var micPausedForNative = false
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                endConversationSession(announce = false)
            }
        }
    }
    @Volatile
    private var ttsReady = false
    private val playerLock = Any()
    private var activeMediaPlayer: MediaPlayer? = null
    private var activeLoudnessEnhancer: LoudnessEnhancer? = null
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
    private val speechSeq = AtomicLong(0L)
    @Volatile
    private var lastWakeLockRenewMs = 0L

    private val activeGeneration = AtomicLong(0L)
    private val activeServerTurnId = AtomicLong(0L)
    private val queuedSentences = ArrayDeque<QueuedSpeechChunk>()
    @Volatile
    private var streamFinishedForActiveGen = true
    private val conversationHistory = mutableListOf<Pair<String, String>>()

    private data class QueuedSpeechChunk(
        val gen: Long,
        val serverTurnId: Long,
        val text: String,
        val audioBase64: String,
        val mimeType: String,
        val openWindowAfter: Boolean,
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(100, TimeUnit.SECONDS)
        .build()

    private val localVoiceClient by lazy {
        client.newBuilder().followRedirects(false).followSslRedirects(false)
            .proxy(java.net.Proxy.NO_PROXY).build()
    }
    @Volatile private var localSpeech = false

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        MatrixSnapshot.mark(MatrixSnapshot.Event.START)
        createNotificationChannel()
        ensureWakeLockHeld()
        uploadExecutor = VoiceCapture.turnLane()
        bargeInExecutor = VoiceCapture.turnLane()
        speechBridge = AndroidSpeechBridge(this).also {
            lastSpeechDiagnostics = it.diagnostics()
        }
        try {
            ContextCompat.registerReceiver(
                this,
                screenOffReceiver,
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } catch (_: Exception) {}
        initLocalTts()
    }

    private fun ensureWakeLockHeld() {
        val now = System.currentTimeMillis()
        if (wakeLock?.isHeld == true && (now - lastWakeLockRenewMs) < WAKELOCK_RENEW_MS) {
            return
        }
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {}
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Clarice::WakeLock").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
            lastWakeLockRenewMs = now
        } catch (_: Exception) {}
    }

    private fun initLocalTts() {
        try {
            tts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val res = tts?.setLanguage(Locale("pt", "BR"))
                    ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
                    tts?.setSpeechRate(1.12f)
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
        val currentTag = "clarice_${speechSeq.get()}"
        if (utteranceId == null || utteranceId == currentTag) {
            val nextChunk: QueuedSpeechChunk? = synchronized(playerLock) {
                val curGen = activeGeneration.get()
                while (queuedSentences.isNotEmpty() && queuedSentences.first().gen != curGen) {
                    queuedSentences.removeFirst()
                }
                if (queuedSentences.isNotEmpty()) queuedSentences.removeFirst() else null
            }
            if (nextChunk != null) {
                if (nextChunk.audioBase64.isNotBlank()) {
                    val started = playBase64AudioAsync(
                        nextChunk.audioBase64,
                        nextChunk.mimeType,
                        nextChunk.text,
                        nextChunk.gen,
                        nextChunk.openWindowAfter,
                    )
                    if (started) return
                }
                speakLocalTtsAsync(nextChunk.text, gen = nextChunk.gen, openWindowAfter = nextChunk.openWindowAfter)
                return
            }

            speakCooldownUntilMs = System.currentTimeMillis() + POST_SPEECH_COOLDOWN_MS
            localSpeech = false
            isSpeaking = false
            if (openCommandWindowAfterSpeech && isSessionActive) {
                openCommandWindowAfterSpeech = false
                commandWindowUntilMs = System.currentTimeMillis() + SESSION_TIMEOUT_MS
                activeWatchDeadlineMs = commandWindowUntilMs
            } else if (!isSessionActive) {
                openCommandWindowAfterSpeech = false
                commandWindowUntilMs = 0L
                activeWatchDeadlineMs = 0L
            }
            if (isSessionActive && System.currentTimeMillis() < commandWindowUntilMs) {
                if (streamFinishedForActiveGen && !runningStt && speechBridge?.pipeSupport == AndroidSpeechBridge.PipeSupport.UNSUPPORTED) {
                    runExclusiveMicHandoffTurn(getEndpointUrl(this), activeGeneration.get())
                }
            } else {
                isSessionActive = false
                activeWatchDeadlineMs = 0L
            }
            signal(if (isSessionActive) "Preparando microfone" else "", true)
        }
    }

    private fun ensureForegroundStarted(contentText: String): Boolean {
        val notification = buildNotification(contentText)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: Exception) {
            isServiceRunning = false
            broadcastStatus("Falha ao iniciar serviço de microfone: ${e.message}", running = false)
            stopSelf()
            false
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SPEAKING) {
            stopPlayback(silent = false)
            if (!isRecording) {
                ensureForegroundStarted("Clarice Wake Voice")
                stopSelf()
                return START_NOT_STICKY
            }
            return START_STICKY
        }
        if (intent?.action == ACTION_END_SESSION) {
            if (!isRecording) {
                ensureForegroundStarted("Clarice Wake Voice")
                stopSelf()
                return START_NOT_STICKY
            }
            endConversationSession(announce = true)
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

        if (!ensureForegroundStarted("Aguardando \"Oi, Clarice\"…")) {
            return START_NOT_STICKY
        }

        startRecording()
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val frameShorts = SAMPLE_RATE * FRAME_MS / 1000
        val recordBufBytes = minBuf.coerceAtLeast(frameShorts * 2 * 4)

        var recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            recordBufBytes
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                recordBufBytes
            )
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                recordBufBytes
            )
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return null
        }

        try {
            if (AcousticEchoCanceler.isAvailable()) {
                aecEffect = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) {}
        try {
            if (NoiseSuppressor.isAvailable()) {
                nsEffect = NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) {}
        registerMicSilenceCallback(recorder.audioSessionId)

        return recorder
    }

    private fun registerMicSilenceCallback(sessionId: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val prev = recordingCallback as? AudioManager.AudioRecordingCallback
            if (prev != null) {
                am.unregisterAudioRecordingCallback(prev)
            }
            val cb = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val mine = configs.firstOrNull { it.clientAudioSessionId == sessionId }
                        if (mine != null) {
                            micSilencedByOs = mine.isClientSilenced
                        }
                    }
                }
            }
            recordingCallback = cb
            am.registerAudioRecordingCallback(cb, null)
        } catch (_: Exception) {}
    }

    private fun releaseAudioRecorderOnly() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val prev = recordingCallback as? AudioManager.AudioRecordingCallback
                if (prev != null) am.unregisterAudioRecordingCallback(prev)
            } catch (_: Exception) {}
            recordingCallback = null
        }
        micSilencedByOs = false
        try { aecEffect?.release() } catch (_: Exception) {}
        aecEffect = null
        try { nsEffect?.release() } catch (_: Exception) {}
        nsEffect = null
        try { audioRecord?.stop() } catch (_: Exception) {}
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
    }

    private fun startRecording() {
        if (isRecording) return
        val recorder = createAudioRecord()
        if (recorder == null) {
            isServiceRunning = false
            broadcastStatus("Não foi possível inicializar o microfone (16kHz mono).", running = false)
            stopSelf()
            return
        }

        audioRecord = recorder
        recorder.startRecording()
        isRecording = true
        isServiceRunning = true
        broadcastStatus("🎙️ Aguardando \"Oi, Clarice\"", running = true)

        val frameShorts = SAMPLE_RATE * FRAME_MS / 1000
        recordingThread = Thread {
            captureLoop(frameShorts)
        }.apply {
            name = "ClaricePcmCapture"
            start()
        }
    }

    private fun attemptAudioRecordRecovery(handoff: Boolean = false): Boolean {
        releaseAudioRecorderOnly()
        for (attempt in 1..4) {
            if (!isRecording || Thread.currentThread().isInterrupted) return false
            try {
                if (!handoff || attempt > 1) Thread.sleep(attempt * 500L)
            } catch (_: InterruptedException) {
                return false
            }
            val recovered = createAudioRecord()
            if (recovered != null) {
                try {
                    recovered.startRecording()
                    audioRecord = recovered
                    broadcastStatus(
                        if (isSessionActive) "💬 Microfone recuperado — sessão ativa" else "🎙️ Microfone recuperado — aguardando \"Oi, Clarice\"",
                        running = true
                    )
                    return true
                } catch (_: Exception) {
                    try { recovered.release() } catch (_: Exception) {}
                }
            }
        }
        return false
    }

    private fun captureLoop(frameShorts: Int) {
        val buffer = ShortArray(frameShorts)
        val capture = VoiceCapture(PhoneDirectory.getSttMode(this) == PhoneDirectory.STT_MODE_HYBRID)
        var probe = voiceTest
        var resumeAfter = 0L
        var lastMeterMs = 0L
        var consecutiveErrors = 0
        var consecutiveZeroRmsFrames = 0
        var recoveryFailures = 0

        while (isRecording && !Thread.currentThread().isInterrupted) {
            ensureWakeLockHeld()
            if (micPausedForNative) {
                capture.reset()
                try { Thread.sleep(60L) } catch (_: InterruptedException) { break }
                continue
            }
            val read = audioRecord?.read(buffer, 0, buffer.size) ?: -1
            if (micPausedForNative) continue
            if (read <= 0) {
                signal("Recuperando microfone")
                capture.reset()
                consecutiveErrors += 1
                if (consecutiveErrors >= 15) {
                    MatrixSnapshot.mark(MatrixSnapshot.Event.MIC_RECOVERY)
                    consecutiveErrors = 0
                    if (!attemptAudioRecordRecovery()) {
                        recoveryFailures += 1
                        if (recoveryFailures >= 3) {
                            isRecording = false
                            isServiceRunning = false
                            broadcastStatus("⚠️ Microfone indisponível — toque em Iniciar", running = false)
                            stopSelf()
                            break
                        }
                        try { Thread.sleep(1000L) } catch (_: InterruptedException) { break }
                    } else {
                        recoveryFailures = 0
                    }
                } else {
                    try { Thread.sleep(50L) } catch (_: InterruptedException) { break }
                }
                continue
            }
            consecutiveErrors = 0
            recoveryFailures = 0

            val now = System.currentTimeMillis()
            if (isSessionActive && !isSpeaking && commandWindowUntilMs > 0L && now >= commandWindowUntilMs) {
                ClariceWatchService.cancel()
                ClariceWatchService.forgetContext()
                isSessionActive = false
                commandWindowUntilMs = 0L
                activeWatchDeadlineMs = 0L
                updateNotificationText("Aguardando \"Oi, Clarice\"…")
                broadcastStatus("🎙️ Sessão expirada — diga \"Oi, Clarice\"", running = true)
            }

            val rawRms = computeRms(buffer, read)
            if (!isSpeaking && (micSilencedByOs || rawRms < 0.25)) {
                consecutiveZeroRmsFrames += 1
                if (consecutiveZeroRmsFrames >= 35) {
                    consecutiveZeroRmsFrames = 0
                    capture.reset()
                    attemptAudioRecordRecovery()
                    continue
                }
            } else {
                consecutiveZeroRmsFrames = 0
            }

            if (isAudioBoostEnabled(this)) {
                applyCleanLinearBoost(buffer, read, maxGain = 2.0)
            }
            val rms = computeRms(buffer, read)
            val pcmBytes = shortsToLittleEndianBytes(buffer, read)

            val test = voiceTest
            if (test !== probe) {
                capture.reset()
                probe = test
                if (test == null) resumeAfter = now + 1200L
            }
            if (test == null && now < resumeAfter) { signal("Preparando microfone"); continue }
            val speaking = isSpeaking
            val clip = capture.push(pcmBytes, rms, speaking, localSpeech,
                now < speakCooldownUntilMs, activeGeneration.get())
            if (clip != null) {
                if (clip.generation != activeGeneration.get() || test !== voiceTest) continue
                if (clip.tooLong) {
                    test?.invoke("", -1)
                    broadcastStatus("Fala longa demais. Repita em partes.", running = true)
                } else if (test != null) {
                    if (getEndpointUrl(this) == ENDPOINT_URL && !clip.overlap && probeBusy.compareAndSet(false, true)) {
                        uploadExecutor?.execute {
                            try {
                                if (voiceTest === test && getEndpointUrl(this) == ENDPOINT_URL) {
                                    val sttRes = transcribeHybridSync(ENDPOINT_URL, clip.pcm)
                                    val heard = sttRes.first
                                    if (voiceTest === test) test(heard, clip.pcm.size / 32)
                                }
                            } finally { probeBusy.set(false) }
                        }
                    }
                } else if (clip.overlap) {
                    enqueueBargeInCheck(clip.pcm, clip.local, clip.generation)
                } else {
                    enqueueAudioUpload(clip.pcm, clip.generation)
                }
            }
            if (test != null) { if (cue.isNotEmpty()) signal(""); continue }
            val refresh = now - lastMeterMs >= 1500L
            if (refresh) lastMeterMs = now
            refreshCue(capture.collecting(), now < speakCooldownUntilMs || capture.draining() ||
                consecutiveZeroRmsFrames >= 5, refresh && !speaking && !capture.collecting())

        }
    }

    private val probeBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun applyCleanLinearBoost(samples: ShortArray, length: Int, maxGain: Double) {
        if (length <= 0 || maxGain <= 1.05) return
        var peak = 0
        for (i in 0 until length) {
            val a = abs(samples[i].toInt())
            if (a > peak) peak = a
        }
        if (peak < 25 || peak >= 18000) return
        val gain = min(maxGain, 26000.0 / peak.toDouble())
        if (gain <= 1.05) return
        for (i in 0 until length) {
            val v = (samples[i].toDouble() * gain).roundToInt().coerceIn(-32767, 32767)
            samples[i] = v.toShort()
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

    private fun enqueueAudioUpload(pcmBytes: ByteArray, gen: Long) =
        submitClip(pcmBytes, false, false, gen)

    private fun enqueueBargeInCheck(pcmBytes: ByteArray, localAtCapture: Boolean, gen: Long) =
        submitClip(pcmBytes, true, localAtCapture, gen)

    private fun submitClip(pcm: ByteArray, overlap: Boolean, wasLocal: Boolean, gen: Long) {
        val executor = uploadExecutor ?: return
        if (executor.isShutdown || pcm.isEmpty()) return
        val url = getEndpointUrl(this)
        val submitted = SystemClock.elapsedRealtime()
        executor.execute {
            if (gen != activeGeneration.get() || voiceTest != null || !isRecording) return@execute
            if (SystemClock.elapsedRealtime() - submitted > 3000L) {
                logLine("Áudio vencido. Não executei.")
                return@execute
            }
            runningStt = true
            try {
                processUtterance(url, pcm, overlap, gen, wasLocal, submitted)
            } finally { runningStt = false }
        }
    }

    private data class HybridTranscript(
        val text: String,
        val alternatives: List<String>,
        val engine: String,
        val sttMs: Long,
    )

    private fun pickBestAlternative(alternatives: List<String>): String {
        if (alternatives.isEmpty()) return ""
        if (alternatives.size == 1) return alternatives[0]
        val first = alternatives[0]
        val (wake, primary) = extractWakeAndCommand(first)
        val original = VoiceOrder.parse(primary)
        if (original != null || VoiceOrder.key(primary).startsWith("nao ")) return first
        // An alternate transcript can repair only a search affordance, never authorize a send or tap elsewhere.
        if (VoiceOrder.labelKey(primary).contains("lupa")) {
            for (cand in alternatives.drop(1)) {
                val (otherWake, cmd) = extractWakeAndCommand(cand)
                val guess = VoiceOrder.parse(cmd) ?: continue
                if (otherWake == wake && guess.op == VoiceOrder.Op.TAP && guess.app.isEmpty()
                    && guess.text == "lupa" && guess.next == null) return cand
            }
        }
        return first
    }

    private fun transcribeHybridSync(audioUrl: String, pcmBytes: ByteArray): Pair<String, String> {
        val h = transcribeHybridDetailedSync(audioUrl, pcmBytes)
        return h.text to h.engine
    }

    private fun transcribeHybridDetailedSync(audioUrl: String, pcmBytes: ByteArray): HybridTranscript {
        val mode = PhoneDirectory.getSttMode(this)
        if (mode == PhoneDirectory.STT_MODE_LEGACY || audioUrl != ENDPOINT_URL) {
            val t0 = SystemClock.elapsedRealtime()
            val txt = transcribePcmSync(audioUrl, pcmBytes).orEmpty()
            return HybridTranscript(txt, if (txt.isEmpty()) emptyList() else listOf(txt), "gateway_legacy", SystemClock.elapsedRealtime() - t0)
        }

        val bridge = speechBridge
        val hybridStart = SystemClock.elapsedRealtime()
        lastSpeechDiagnostics = bridge?.diagnostics()
        // Primary: native on-device Android SpeechRecognizer for short commands (<= 8.0s) via EXTRA_AUDIO_SOURCE pipe
        if (bridge != null && bridge.isAnyRecognitionAvailable() && pcmBytes.size <= 256_000 && bridge.pipeSupport != AndroidSpeechBridge.PipeSupport.UNSUPPORTED) {
            val out = bridge.recognizePcmViaPipe(pcmBytes, onPartial = { partial ->
                if (voiceTest == null) broadcastStatus("🎧 $partial", running = isServiceRunning)
            })
            lastSpeechDiagnostics = bridge.diagnostics()
            if (out.text.isNotBlank()) {
                val chosen = pickBestAlternative(out.alternatives)
                return HybridTranscript(chosen, out.alternatives, out.engine, out.latencyMs)
            }
        }

        // Fallback (once, reusing the same captured PCM): strictly local Whisper (/audio?mode=local)
        val t0 = hybridStart
        val localUrl = deriveRouteUrl(audioUrl, "audio?mode=local")
        val txt = transcribePcmSync(localUrl, pcmBytes).orEmpty()
        return HybridTranscript(txt, if (txt.isEmpty()) emptyList() else listOf(txt), "whisper_local", SystemClock.elapsedRealtime() - t0)
    }

    private fun transcribePcmSync(audioUrl: String, pcmBytes: ByteArray): String? {
        val request = Request.Builder()
            .url(audioUrl)
            .post(pcmBytes.toRequestBody("audio/pcm;rate=16000".toMediaType()))
            .build()

        return try {
            val isLocal = audioUrl.startsWith("http://127.0.0.1:8000/")
            val recognizer = if (isLocal) localVoiceClient else client
            val call = recognizer.newCall(request)
            call.timeout().timeout(if (pcmBytes.size <= 256000) 6L else 15L, TimeUnit.SECONDS)
            activeSttCall = call
            call.execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    MatrixSnapshot.mark(MatrixSnapshot.Event.AUDIO_HTTP)
                    broadcastStatus("Erro HTTP ${response.code} em $audioUrl", running = isServiceRunning)
                    return null
                }
                JSONObject(rawBody).optString("text", "").trim()
            }
        } catch (_: Exception) {
            if (activeSttCall?.isCanceled() != true) MatrixSnapshot.mark(MatrixSnapshot.Event.AUDIO_UNAVAILABLE)
            if (activeSttCall?.isCanceled() != true) broadcastStatus("Falha no reconhecimento por áudio", running = isServiceRunning)
            null
        } finally { activeSttCall = null }
    }

    private fun runLocalOrder(
        order: VoiceOrder,
        gen: Long,
        uttId: Long = 0L,
        sttEngine: String = "",
        rawTranscript: String = "",
        sttMs: Long = 0L,
        parseMs: Long = 0L,
    ) {
        if (voiceTest != null || activeGeneration.get() != gen || !isServiceRunning) return
        isSessionActive = true
        commandWindowUntilMs = System.currentTimeMillis() + SESSION_TIMEOUT_MS
        activeWatchDeadlineMs = commandWindowUntilMs
        val watch = ClariceWatchService.instance
        val tExecStart = SystemClock.elapsedRealtime()
        fun active() = voiceTest == null && gen == activeGeneration.get() && isWatchAuthorized() &&
            getEndpointUrl(this) == ENDPOINT_URL && ClariceWatchService.optedIn(this)
        fun answer(message: String) {
            if (gen != activeGeneration.get() || !isServiceRunning) return
            val execMs = SystemClock.elapsedRealtime() - tExecStart
            recordTrace(TurnTrace(
                utteranceId = uttId,
                engine = sttEngine,
                rawTranscript = rawTranscript,
                normalizedIntent = order.op.name,
                targetApp = ClariceWatchService.activePackage().ifEmpty { order.app.ifEmpty { "current" } },
                actionExecuted = order.summary(),
                observedResult = message,
                sttMs = sttMs,
                parseMs = parseMs,
                execMs = execMs,
                totalMs = sttMs + parseMs + execMs,
            ))
            // A completed local command never goes back through /command.
            logLine("Controle local • " + message)
            val brief = when {
                order.op == VoiceOrder.Op.OPEN && order.next == null && message.endsWith(" aberto.") -> "O que deseja fazer?"
                message in setOf("Pesquisa aberta.", "Texto digitado na pesquisa.", "Vejo os resultados no YouTube.",
                    "Reprodução verificada.", "Reprodução iniciada e verificada.", "Reprodução pausada e verificada.",
                    "A lista mudou de posição.", "Acionei voltar.", "Texto digitado no campo selecionado.") -> ""
                else -> message
            }
            if (brief.isEmpty()) {
                signal("Concluído", true)
                runExclusiveMicHandoffTurn(getEndpointUrl(this), gen)
            } else {
                localSpeech = ttsReady && tts != null
                speakLocalTtsAsync(brief, gen, openWindowAfter = true)
            }
        }
        when {
            !active() -> answer("Ative o controle local no Clarice Wake Voice.")
            watch == null -> answer("A acessibilidade está desconectada. Abra o Clarice Wake Voice para reconectar.")
            else -> {
                logLine("Controle local • " + order.summary())
                updateNotificationText(order.summary())
                watch.submit(order, { active() }, { result -> if (active()) answer(result) })
            }
        }
    }

    private fun processUtterance(audioUrl: String, pcmBytes: ByteArray, duringPlayback: Boolean,
                                 gen: Long, localAtCapture: Boolean = false, submitted: Long) {
        if (audioUrl != getEndpointUrl(this)) return
        if (ClariceWatchService.optedIn(this) && audioUrl != ENDPOINT_URL) return
        val uttId = utteranceSeq.incrementAndGet()
        val tTurn0 = submitted
        val sttRes = transcribeHybridDetailedSync(audioUrl, pcmBytes)
        if (sttRes.text.isBlank() && gen == activeGeneration.get()) MatrixSnapshot.mark(MatrixSnapshot.Event.EMPTY_STT)
        processRecognizedText(
            audioUrl = audioUrl,
            text = sttRes.text.trim(),
            sttEngine = sttRes.engine,
            sttMs = SystemClock.elapsedRealtime() - submitted,
            tTurn0 = tTurn0,
            uttId = uttId,
            duringPlayback = duringPlayback,
            capturedGen = gen,
            localAtCapture = localAtCapture,
        )
    }

    private fun runExclusiveMicHandoffTurn(audioUrl: String, gen: Long) {
        val bridge = speechBridge ?: return
        if (PhoneDirectory.getSttMode(this) != PhoneDirectory.STT_MODE_HYBRID) return
        if (bridge.pipeSupport != AndroidSpeechBridge.PipeSupport.UNSUPPORTED) return
        if (!bridge.isAnyRecognitionAvailable() || !isRecording || isSpeaking || voiceTest != null ||
            micPausedForNative || !isWatchAuthorized() || audioUrl != ENDPOINT_URL) return
        uploadExecutor?.execute {
            if (gen != activeGeneration.get() || !isRecording || isSpeaking || voiceTest != null) return@execute
            val uttId = utteranceSeq.incrementAndGet()
            val tTurn0 = SystemClock.elapsedRealtime()
            nativeReady = false
            micPausedForNative = true
            signal("Preparando microfone", true)
            releaseAudioRecorderOnly()
            var outcome: AndroidSpeechBridge.RecognitionOutcome? = null
            try {
                outcome = bridge.recognizeExclusiveMicTurn(onPartial = { p ->
                    if (voiceTest == null && gen == activeGeneration.get()) signal("Ouvindo")
                }, onReady = {
                    if (gen == activeGeneration.get() && isRecording && voiceTest == null && micPausedForNative) {
                        nativeReady = true
                        signal("FALE", true)
                    }
                })
            } finally {
                nativeReady = false
                signal("Entendendo")
                if (isRecording) attemptAudioRecordRecovery(handoff = true)
                micPausedForNative = false
            }
            val res = outcome
            if (gen == activeGeneration.get() && res?.text.isNullOrBlank()) MatrixSnapshot.mark(MatrixSnapshot.Event.NATIVE_NO_RESULT)
            if (res != null && res.text.isNotBlank() && gen == activeGeneration.get() && voiceTest == null) {
                val chosen = pickBestAlternative(res.alternatives)
                processRecognizedText(
                    audioUrl = audioUrl,
                    text = chosen.trim(),
                    sttEngine = res.engine,
                    sttMs = res.latencyMs,
                    tTurn0 = tTurn0,
                    uttId = uttId,
                    duringPlayback = false,
                    capturedGen = gen,
                    localAtCapture = false,
                )
            }
        }
    }

    private fun processRecognizedText(
        audioUrl: String,
        text: String,
        sttEngine: String,
        sttMs: Long,
        tTurn0: Long,
        uttId: Long,
        duringPlayback: Boolean,
        capturedGen: Long,
        localAtCapture: Boolean,
    ) {
        var gen = capturedGen
        if (voiceTest != null || text.isBlank() || gen != activeGeneration.get() || audioUrl != getEndpointUrl(this)) return

        val tParse0 = SystemClock.elapsedRealtime()
        val (wakeKind, inlineCommand) = extractWakeAndCommand(text)
        val local = ClariceWatchService.optedIn(this) && audioUrl == ENDPOINT_URL
        val awake = wakeKind != WakeKind.NONE || isWatchAuthorized()
        val vocab = if (awake && audioUrl == ENDPOINT_URL) PhoneDirectory.personalVocab(this).all else emptyMap<String, Any>()
        val resolvedCmd = if (awake && inlineCommand.isNotBlank()) PersonalVocab.resolveCommandAlias(vocab, inlineCommand) else inlineCommand
        val parsed = if (awake && resolvedCmd.isNotBlank()) VoiceOrder.parse(resolvedCmd) else null
        val replyDue = local && awake && ClariceWatchService.needsReply()
        val initialOrder = when {
            parsed != null -> parsed
            !awake || !local || resolvedCmd.isBlank() -> null
            VoiceOrder.needsLocalHelp(resolvedCmd) -> VoiceOrder.clarification()
            replyDue || ClariceWatchService.queryDue() -> VoiceOrder.follow(resolvedCmd)
            else -> null
        }
        val names = if (awake && audioUrl == ENDPOINT_URL) PhoneDirectory.speechNames(this).all
                    else emptyMap<String, Any>()
        val order = PersonalVocab.applyVocab(names, vocab, initialOrder, ClariceWatchService.expectsName())
        // Correct isolated names only after parsing. Do not rewrite messages, actions or confirmations.
        val conversation = if (awake && initialOrder == null && !replyDue)
            SpeechNames.resolve(names, resolvedCmd) else resolvedCmd
        val parseMs = SystemClock.elapsedRealtime() - tParse0

        if (local && awake && (order?.op == VoiceOrder.Op.CANCEL ||
                ((replyDue || ClariceWatchService.reviewing()) && VoiceOrder.key(resolvedCmd).trimEnd('.', '!', '?') == "nao"))) {
            stopPlayback(silent = true, notifyServer = true)
            recordTrace(TurnTrace(uttId, sttEngine, text, "CANCEL", "", "cancel", "cancelado", sttMs, parseMs, 0L, SystemClock.elapsedRealtime() - tTurn0))
            logLine("Controle local • ação cancelada")
            updateNotificationText("Controle local • cancelado")
            return
        }
        if (STOP_SPEAKING_REGEX.containsMatchIn(text) && !(local && order != null && order.op in
                listOf(VoiceOrder.Op.WRITE, VoiceOrder.Op.SEND, VoiceOrder.Op.SEARCH, VoiceOrder.Op.FOLLOW, VoiceOrder.Op.CORRECT))) {
            stopPlayback(silent = false, notifyServer = !localAtCapture)
            speechBridge?.cancelActive()
            recordTrace(TurnTrace(uttId, sttEngine, text, "EMERGENCY_STOP", "", "stop_all", "fala e fila interrompidas", sttMs, parseMs, 0L, SystemClock.elapsedRealtime() - tTurn0))
            logLine("🛑 Parada de emergência acionada")
            return
        }
        // An echo or a fragment captured while speaking can stop, never authorize a touch.
        if (localAtCapture || (duringPlayback && (order != null || replyDue || ClariceWatchService.reviewing()))) {
            if (order != null || replyDue) logLine("Falas sobrepostas. Repita após a resposta.")
            return
        }
        // This utterance was recorded in silence, before the old chat started speaking.
        // Supersede stale chat, but do not treat audio over TTS as permission to touch.
        if (awake && !duringPlayback && (!streamFinishedForActiveGen || isSpeaking) &&
            !NOISE_ONLY_REGEX.matches(text)) {
            MatrixSnapshot.mark(MatrixSnapshot.Event.SUPERSEDED)
            stopPlayback(silent = true, notifyServer = false)
            gen = activeGeneration.get()
        }
        if (awake && order != null && (local || (audioUrl == ENDPOINT_URL &&
            order.op in listOf(VoiceOrder.Op.READ, VoiceOrder.Op.SEND, VoiceOrder.Op.CONFIRM,
                VoiceOrder.Op.CONTACT, VoiceOrder.Op.WRITE, VoiceOrder.Op.TAP, VoiceOrder.Op.LIST,
                VoiceOrder.Op.HELP, VoiceOrder.Op.DANGEROUS, VoiceOrder.Op.CLEAR_TEXT, VoiceOrder.Op.CORRECT)))) {
            if (!duringPlayback && !isSpeaking) {
                runLocalOrder(order, gen, uttId, sttEngine, text, sttMs, parseMs)
            } else if (local) {
                logLine("Controle local • aguarde o fim da fala e repita o comando")
            }
            return
        }
        if (local && !awake) {
            broadcastStatus("🎙️ Aguardando “Oi, Clarice”", running = true)
            return
        }
        if (local && awake && !duringPlayback) {
            val pending = ClariceWatchService.reviewing() || ClariceWatchService.needsReply()
            ClariceWatchService.cancel()
            if (pending) {
                logLine("Controle local • confirmação cancelada")
                return
            }
        }

        if (duringPlayback) {
            val bargeCmd = when {
                wakeKind == WakeKind.GREETING && inlineCommand.length >= 3 && !NOISE_ONLY_REGEX.matches(inlineCommand) -> conversation
                // Do not send an accidental echo or unidentified name into the conversation.
                isSessionActive && text.length >= 3 && !NOISE_ONLY_REGEX.matches(text) -> {
                    logLine("Falas sobrepostas. Para interromper, diga “Oi Clarice” antes de falar ou aguarde a resposta.")
                    ""
                }
                else -> ""
            }
            if (bargeCmd.isNotBlank()) {
                stopPlayback(silent = true, notifyServer = true)
                val newGen = activeGeneration.get()
                logLine("🔔 Interrupção (barge-in): $bargeCmd")
                isSessionActive = true
                commandWindowUntilMs = System.currentTimeMillis() + SESSION_TIMEOUT_MS
                activeWatchDeadlineMs = commandWindowUntilMs
                executeClariceCommand(audioUrl, bargeCmd, newGen, uttId, sttEngine, text, sttMs, parseMs)
            }
            return
        }

        val inActiveSession = isSessionActive && System.currentTimeMillis() < commandWindowUntilMs
        if (wakeKind == WakeKind.NONE && !inActiveSession) {
            if (!NOISE_ONLY_REGEX.matches(text)) {
                logLine("👂 $text")
            }
            broadcastStatus("🎤 Ouvi: \"${text.take(40)}\" (diga \"Oi, Clarice\")", running = true)
            return
        }

        if (wakeKind == WakeKind.NONE) {
            val cleaned = conversation.trim()
            if (cleaned.length < 3 || NOISE_ONLY_REGEX.matches(cleaned)) {
                return
            }
            // Renew sliding session window while processing command
            commandWindowUntilMs = System.currentTimeMillis() + SESSION_TIMEOUT_MS
            activeWatchDeadlineMs = commandWindowUntilMs
            logLine("🗣️ Você: $cleaned")
            executeClariceCommand(audioUrl, cleaned, gen, uttId, sttEngine, text, sttMs, parseMs)
            return
        }

        if (inlineCommand.isBlank()) {
            logLine("🔔 Você: $text")
            isSessionActive = true
            commandWindowUntilMs = System.currentTimeMillis() + SESSION_TIMEOUT_MS
            activeWatchDeadlineMs = commandWindowUntilMs
            updateNotificationText("Clarice ativada — ouvindo você…")
            signal("Ativada", true)
            val greeting = if (ttsReady && local) "Oi, chefe!" else WAKE_GREETING_TEXT
            logLine("✨ Clarice (local) • $greeting")
            recordTrace(TurnTrace(uttId, sttEngine, text, "WAKE_ONLY", "", "play_greeting", greeting, sttMs, parseMs, 0L, SystemClock.elapsedRealtime() - tTurn0))
            if (ttsReady && local) {
                localSpeech = true
                speakLocalTtsAsync(greeting, gen, true)
            } else playCachedWakeGreetingAsync(gen)
            return
        }

        if (STOP_SPEAKING_REGEX.containsMatchIn(inlineCommand)) {
            stopPlayback(silent = false, notifyServer = true)
            logLine("🔇 Você: $inlineCommand (fala interrompida)")
            return
        }

        isSessionActive = true
        commandWindowUntilMs = System.currentTimeMillis() + SESSION_TIMEOUT_MS
        activeWatchDeadlineMs = commandWindowUntilMs
        logLine("🔔 Você: $conversation")
        executeClariceCommand(audioUrl, conversation, gen, uttId, sttEngine, text, sttMs, parseMs)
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

    private fun playCachedWakeGreetingAsync(gen: Long) {
        if (gen != activeGeneration.get()) return
        try {
            val resId = resources.getIdentifier("oi_chefe", "raw", packageName)
            if (resId != 0) {
                val seq = speechSeq.incrementAndGet()
                val currentTag = "clarice_${seq}"
                openCommandWindowAfterSpeech = true
                isSpeaking = true
                commandWindowUntilMs = System.currentTimeMillis() + SESSION_TIMEOUT_MS
                broadcastStatus("🔊 Clarice (Wake Instantâneo) falando…", running = true)
                synchronized(playerLock) {
                    queuedSentences.clear()
                    try { activeLoudnessEnhancer?.release() } catch (_: Exception) {}
                    activeLoudnessEnhancer = null
                    try { activeMediaPlayer?.release() } catch (_: Exception) {}
                    try { activeTempAudioFile?.delete() } catch (_: Exception) {}
                    activeTempAudioFile = null
                    val mp = MediaPlayer.create(this, resId)
                    if (mp != null) {
                        mp.setVolume(1.0f, 1.0f)
                        mp.setOnCompletionListener { player ->
                            synchronized(playerLock) {
                                if (activeMediaPlayer === player) activeMediaPlayer = null
                                try { player.release() } catch (_: Exception) {}
                            }
                            onPlaybackFinished(currentTag)
                        }
                        mp.setOnErrorListener { player, _, _ ->
                            synchronized(playerLock) {
                                if (activeMediaPlayer === player) activeMediaPlayer = null
                                try { player.release() } catch (_: Exception) {}
                            }
                            isSpeaking = false
                            speakLocalTtsAsync(WAKE_GREETING_TEXT, gen = gen, openWindowAfter = true)
                            true
                        }
                        activeMediaPlayer = mp
                        mp.start()
                        return
                    }
                }
            }
        } catch (_: Exception) {}
        speakLocalTtsAsync(WAKE_GREETING_TEXT, gen = gen, openWindowAfter = true)
    }

    private fun enqueueOrPlaySentenceAsync(
        text: String,
        audioBase64: String,
        mimeType: String,
        gen: Long,
        serverTurnId: Long,
        openWindowAfter: Boolean,
    ) {
        if (gen != activeGeneration.get()) return
        val shouldPlayNow: Boolean = synchronized(playerLock) {
            if (isSpeaking || activeMediaPlayer?.isPlaying == true || tts?.isSpeaking == true) {
                queuedSentences.addLast(
                    QueuedSpeechChunk(
                        gen = gen,
                        serverTurnId = serverTurnId,
                        text = text,
                        audioBase64 = audioBase64,
                        mimeType = mimeType,
                        openWindowAfter = openWindowAfter,
                    )
                )
                false
            } else {
                true
            }
        }
        if (shouldPlayNow) {
            speakReplyAsync(
                text = text,
                audioBase64 = audioBase64,
                mimeType = mimeType,
                gen = gen,
                openWindowAfter = openWindowAfter,
            )
        }
    }

    private fun notifyServerInterruptAsync(audioUrl: String, reason: String) {
        val intUrl = deriveRouteUrl(audioUrl, "interrupt")
        bargeInExecutor?.execute {
            try {
                val req = Request.Builder()
                    .url(intUrl)
                    .post(JSONObject().put("reason", reason).toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                client.newCall(req).execute().use { }
            } catch (_: Exception) {}
        }
    }

    private fun executeClariceCommand(
        audioUrl: String,
        commandText: String,
        gen: Long,
        uttId: Long = 0L,
        sttEngine: String = "",
        rawTranscript: String = "",
        sttMs: Long = 0L,
        parseMs: Long = 0L,
    ) {
        if (gen != activeGeneration.get()) return
        streamFinishedForActiveGen = false
        brainLane.execute {
            if (gen != activeGeneration.get() || !isServiceRunning) return@execute
            try {
                streamAnswer(audioUrl, commandText, gen, uttId, sttEngine, rawTranscript, sttMs, parseMs)
            } finally {
                if (gen == activeGeneration.get()) {
                    activeCommandCall = null
                    streamFinishedForActiveGen = true
                }
            }
        }
    }

    private fun streamAnswer(
        audioUrl: String, commandText: String, gen: Long, uttId: Long, sttEngine: String,
        rawTranscript: String, sttMs: Long, parseMs: Long,
    ) {
        val tBrainStart = SystemClock.elapsedRealtime()
        val streamUrl = deriveRouteUrl(audioUrl, "command/stream")
        val cmdUrl = deriveRouteUrl(audioUrl, "command")
        broadcastStatus("⏳ Clarice respondendo em tempo real…", running = true)
        updateNotificationText("Processando: $commandText")

        val histArray = JSONArray()
        for ((role, msg) in conversationHistory.takeLast(8)) {
            histArray.put(JSONObject().put("role", role).put("text", msg))
        }
        val selectedProvider = getSelectedProvider(this)
        val screenCtx = if (ClariceWatchService.optedIn(this)) ClariceWatchService.describeCurrentScreenBrief(this) else ""
        val bodyJson = JSONObject()
            .put("text", commandText)
            .put("provider", selectedProvider)
            .put("history", histArray)
            .put("screen_context", screenCtx)
            .put("speak", true)
            .toString()

        val streamReq = Request.Builder()
            .url(streamUrl)
            .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        if (gen != activeGeneration.get()) return
        val call = client.newCall(streamReq)
        activeCommandCall = call
        if (gen != activeGeneration.get()) { call.cancel(); return }

        try {
            call.execute().use { resp ->
                if (gen != activeGeneration.get()) return
                if (resp.code == 404) {
                    // Legacy gateway fallback (/command)
                    val legacyReq = Request.Builder()
                        .url(cmdUrl)
                        .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                        .build()
                    val legacyCall = client.newCall(legacyReq)
                    activeCommandCall = legacyCall
                    if (gen != activeGeneration.get()) { legacyCall.cancel(); return }
                    legacyCall.execute().use { lresp ->
                        if (gen != activeGeneration.get() || !lresp.isSuccessful) return
                        val json = JSONObject(lresp.body?.string().orEmpty())
                        val reply = json.optString("reply", "").trim().ifEmpty { "Pronto." }
                        logLine("✨ Clarice: $reply")
                        speakReplyAsync(
                            text = reply,
                            audioBase64 = json.optString("audio_base64", ""),
                            mimeType = json.optString("mime_type", ""),
                            gen = gen,
                            openWindowAfter = json.optBoolean("session_active", true),
                        )
                    }
                    return
                }
                if (!resp.isSuccessful) {
                    val isWakeOnly = extractWakeAndCommand(commandText).let { (k, c) -> k == WakeKind.GREETING && c.isBlank() }
                    if (isWakeOnly) {
                        playCachedWakeGreetingAsync(gen)
                    } else {
                        logLine("⚠️ Erro ao consultar Clarice (HTTP ${resp.code})")
                        speakLocalTtsAsync("Erro ao consultar Clarice.", gen = gen, openWindowAfter = isSessionActive)
                    }
                    return
                }

                val reader = resp.body?.charStream()?.buffered() ?: return
                var streamedAnyAudio = false
                var capturedServerTurnId = 0L
                while (true) {
                    if (gen != activeGeneration.get()) break
                    val line = reader.readLine() ?: break
                    if (gen != activeGeneration.get()) break
                    val cleanLine = line.trim()
                    if (cleanLine.isEmpty()) continue
                    val ev = try { JSONObject(cleanLine) } catch (_: Exception) { continue }
                    val evTurnId = ev.optLong("turn_id", 0L)
                    if (capturedServerTurnId == 0L && evTurnId > 0L) {
                        capturedServerTurnId = evTurnId
                        activeServerTurnId.set(evTurnId)
                    } else if (evTurnId > 0L && activeServerTurnId.get() > evTurnId) {
                        // Discard chunk belonging to an obsolete server turn_id
                        continue
                    }

                    when (ev.optString("type", "")) {
                        "tts_sentence" -> {
                            val sentText = ev.optString("text", "").trim()
                            val b64 = ev.optString("audio_base64", "")
                            val mime = ev.optString("mime_type", "audio/mpeg")
                            if (sentText.isNotBlank() || b64.isNotBlank()) {
                                streamedAnyAudio = true
                                enqueueOrPlaySentenceAsync(
                                    text = sentText,
                                    audioBase64 = b64,
                                    mimeType = mime,
                                    gen = gen,
                                    serverTurnId = evTurnId,
                                    openWindowAfter = true,
                                )
                            }
                        }
                        "interrupted" -> {
                            break
                        }
                        "done" -> {
                            val action = ev.optString("action", "")
                            if (action == "stop_speaking") {
                                stopPlayback(silent = false, notifyServer = false)
                                return
                            }
                            if (action == "switch_provider") {
                                val newTarget = ev.optString("target", ev.optString("provider", "")).trim()
                                if (newTarget.isNotBlank()) setSelectedProvider(this, newTarget)
                            }
                            val sessionActiveFromServer = ev.optBoolean("session_active", action != "end_session")
                            isSessionActive = sessionActiveFromServer
                            if (!sessionActiveFromServer) commandWindowUntilMs = 0L

                            val reply = ev.optString("reply", "").trim().ifEmpty { "Pronto." }
                            val target = ev.optString("target", "")
                            val url = ev.optString("url", "")
                            val launchedByServer = ev.optBoolean("launched_by_server", false)
                            val providerLabel = ev.optString("provider_label", "")

                            conversationHistory.add("user" to commandText)
                            conversationHistory.add("assistant" to reply)
                            while (conversationHistory.size > 16) conversationHistory.removeAt(0)

                            val modePrefix = if (providerLabel.isNotBlank() && action == "chat") "[$providerLabel] " else ""
                            logLine("✨ Clarice: $modePrefix$reply")
                            updateNotificationText("Clarice: $reply")
                            if (uttId > 0L) {
                                val execMs = SystemClock.elapsedRealtime() - tBrainStart
                                recordTrace(TurnTrace(
                                    utteranceId = uttId,
                                    engine = sttEngine,
                                    rawTranscript = rawTranscript.ifBlank { commandText },
                                    normalizedIntent = "BRAIN:$action",
                                    targetApp = target.ifBlank { selectedProvider },
                                    actionExecuted = action,
                                    observedResult = reply.take(80),
                                    sttMs = sttMs,
                                    parseMs = parseMs,
                                    execMs = execMs,
                                    totalMs = sttMs + parseMs + execMs,
                                ))
                            }

                            if (gen != activeGeneration.get()) break
                            if (action == "open_app" && !launchedByServer) {
                                openInstalledOrWebApp(target, url)
                            }
                            if (!streamedAnyAudio && reply.isNotBlank()) {
                                enqueueOrPlaySentenceAsync(
                                    text = reply,
                                    audioBase64 = ev.optString("audio_base64", ""),
                                    mimeType = ev.optString("mime_type", ""),
                                    gen = gen,
                                    serverTurnId = evTurnId,
                                    openWindowAfter = sessionActiveFromServer,
                                )
                            }
                            break
                        }
                    }
                }
            }
        } catch (_: Exception) {
            if (!call.isCanceled() && gen == activeGeneration.get()) {
                val (wakeKind, inlineCmd) = extractWakeAndCommand(commandText)
                if (wakeKind == WakeKind.GREETING && inlineCmd.isBlank()) {
                    isSessionActive = true
                    logLine("✨ Clarice (cache local): $WAKE_GREETING_TEXT")
                    playCachedWakeGreetingAsync(gen)
                } else {
                    MatrixSnapshot.mark(MatrixSnapshot.Event.CHAT_UNAVAILABLE)
                    val errMsg = "Sem conexão com o servidor da Clarice."
                    logLine("⚠️ $errMsg")
                    speakReplyAsync(errMsg, audioBase64 = "", gen = gen, openWindowAfter = isSessionActive)
                }
            }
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

    private fun speakReplyAsync(
        text: String,
        audioBase64: String,
        gen: Long,
        openWindowAfter: Boolean,
        mimeType: String = "",
    ) {
        if (gen != activeGeneration.get()) return
        if (audioBase64.isNotBlank()) {
            val started = playBase64AudioAsync(audioBase64, mimeType, text, gen, openWindowAfter)
            if (started) return
        }
        speakLocalTtsAsync(text, gen = gen, openWindowAfter = openWindowAfter)
    }

    private fun playBase64AudioAsync(
        audioBase64: String,
        mimeType: String,
        fallbackText: String,
        gen: Long,
        openWindowAfter: Boolean,
    ): Boolean {
        if (gen != activeGeneration.get()) return false
        return try {
            val bytes = Base64.decode(audioBase64, Base64.DEFAULT)
            if (bytes.size < 128) return false
            val isWav = mimeType.contains("wav", ignoreCase = true) ||
                (bytes.size >= 4 && bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() &&
                    bytes[2] == 0x46.toByte() && bytes[3] == 0x46.toByte())
            val suffix = if (isWav) ".wav" else ".mp3"
            val tmpFile = File.createTempFile("clarice_v2_", suffix, cacheDir)
            tmpFile.writeBytes(bytes)

            val seq = speechSeq.incrementAndGet()
            val currentTag = "clarice_${seq}"
            openCommandWindowAfterSpeech = openWindowAfter
            isSpeaking = true
            broadcastStatus("🔊 Clarice (Voz V2) falando…", running = true)

            synchronized(playerLock) {
                try { activeLoudnessEnhancer?.release() } catch (_: Exception) {}
                activeLoudnessEnhancer = null
                try { activeMediaPlayer?.release() } catch (_: Exception) {}
                try { activeTempAudioFile?.delete() } catch (_: Exception) {}
                activeTempAudioFile = tmpFile
                val mp = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    setVolume(1.0f, 1.0f)
                    setDataSource(tmpFile.absolutePath)
                    setOnCompletionListener { player ->
                        synchronized(playerLock) {
                            try { activeLoudnessEnhancer?.release() } catch (_: Exception) {}
                            activeLoudnessEnhancer = null
                            if (activeMediaPlayer === player) activeMediaPlayer = null
                            try { player.release() } catch (_: Exception) {}
                            try { tmpFile.delete() } catch (_: Exception) {}
                            if (activeTempAudioFile === tmpFile) activeTempAudioFile = null
                        }
                        onPlaybackFinished(currentTag)
                    }
                    setOnErrorListener { player, _, _ ->
                        synchronized(playerLock) {
                            try { activeLoudnessEnhancer?.release() } catch (_: Exception) {}
                            activeLoudnessEnhancer = null
                            if (activeMediaPlayer === player) activeMediaPlayer = null
                            try { player.release() } catch (_: Exception) {}
                            try { tmpFile.delete() } catch (_: Exception) {}
                            if (activeTempAudioFile === tmpFile) activeTempAudioFile = null
                        }
                        isSpeaking = false
                        speakLocalTtsAsync(fallbackText, gen = gen, openWindowAfter = openWindowAfter)
                        true
                    }
                    prepare()
                    if (isAudioBoostEnabled(this@WakeWordService)) {
                        try {
                            val enhancer = LoudnessEnhancer(audioSessionId).apply {
                                setTargetGain(850)
                                enabled = true
                            }
                            activeLoudnessEnhancer = enhancer
                        } catch (_: Exception) {}
                    }
                    start()
                }
                activeMediaPlayer = mp
            }
            true
        } catch (_: Exception) {
            isSpeaking = false
            false
        }
    }

    private fun speakLocalTtsAsync(text: String, gen: Long, openWindowAfter: Boolean) {
        if (gen != activeGeneration.get()) return
        val clean = text.replace(Regex("""[*`#>]"""), " ").trim().take(TextToSpeech.getMaxSpeechInputLength())
        if (clean.isEmpty()) return
        val engine = tts
        if (engine == null || !ttsReady) {
            if (openWindowAfter && isSessionActive) {
                commandWindowUntilMs = System.currentTimeMillis() + SESSION_TIMEOUT_MS
            }
            return
        }

        val seq = speechSeq.incrementAndGet()
        val uttId = "clarice_$seq"
        openCommandWindowAfterSpeech = openWindowAfter
        isSpeaking = true
        broadcastStatus("🔊 Clarice falando… (diga \"cala a boca\" para parar)", running = true)
        val ttsParams = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }
        if (engine.speak(clean, TextToSpeech.QUEUE_FLUSH, ttsParams, uttId) == TextToSpeech.ERROR) {
            onPlaybackFinished(uttId)
        }
    }

    private fun endConversationSession(announce: Boolean) {
        isSessionActive = false
        ClariceWatchService.forgetContext()
        commandWindowUntilMs = 0L
        activeWatchDeadlineMs = 0L
        openCommandWindowAfterSpeech = false
        stopPlayback(silent = true)
        if (announce) {
            speakLocalTtsAsync("Sessão encerrada, chefe.", gen = activeGeneration.get(), openWindowAfter = false)
        } else {
            updateNotificationText("Aguardando \"Oi, Clarice\"…")
            broadcastStatus("🎙️ Aguardando \"Oi, Clarice\"", running = isServiceRunning)
        }
    }

    fun stopPlayback(silent: Boolean = true, notifyServer: Boolean = false) {
        ClariceWatchService.cancel()
        localSpeech = false
        activeGeneration.incrementAndGet()
        activeSttCall?.cancel()
        speechBridge?.cancelActive()
        brainLane.queue.clear()
        activeServerTurnId.incrementAndGet()
        speechSeq.incrementAndGet()
        openCommandWindowAfterSpeech = false
        streamFinishedForActiveGen = true

        try {
            activeCommandCall?.cancel()
        } catch (_: Exception) {}
        activeCommandCall = null

        if (notifyServer) {
            notifyServerInterruptAsync(getEndpointUrl(this), if (silent) "barge_in" else "user_stop")
        }

        synchronized(playerLock) {
            queuedSentences.clear()
            try { activeLoudnessEnhancer?.release() } catch (_: Exception) {}
            activeLoudnessEnhancer = null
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
        speakCooldownUntilMs = System.currentTimeMillis() + if (silent) 120L else POST_SPEECH_COOLDOWN_MS
        if (!silent) {
            updateNotificationText(if (isSessionActive) "Sessão ativa — pode falar" else "Aguardando \"Oi, Clarice\"…")
            broadcastStatus("🔇 Silenciada — ${if (isSessionActive) "sessão ativa" else "aguardando \"Oi, Clarice\""}", running = isServiceRunning)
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
            ).apply { description = "Escuta 'Oi, Clarice' em 16kHz mono e executa comandos por voz" }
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

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (isRecording && isServiceRunning) {
            try {
                val restartIntent = Intent(applicationContext, WakeWordService::class.java)
                val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    PendingIntent.getForegroundService(
                        applicationContext,
                        77,
                        restartIntent,
                        PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
                    )
                } else {
                    PendingIntent.getService(
                        applicationContext,
                        77,
                        restartIntent,
                        PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
                    )
                }
                val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 600L, pi)
            } catch (_: Exception) {}
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        isRecording = false
        isServiceRunning = false
        isSessionActive = false
        activeWatchDeadlineMs = 0L
        stopPlayback(silent = true)
        recordingThread?.interrupt()
        releaseAudioRecorderOnly()
        try { unregisterReceiver(screenOffReceiver) } catch (_: Exception) {}
        try { speechBridge?.shutdown() } catch (_: Exception) {}
        speechBridge = null
        try { tts?.shutdown() } catch (_: Exception) {}
        ClariceWatchService.forgetContext()
        signal("", true)
        brainLane.shutdownNow()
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
