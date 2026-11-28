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
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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
        private const val PRE_ROLL_FRAMES = 4
        private const val SILENCE_END_FRAMES = 8
        private const val MIN_SPEECH_FRAMES = 4
        private const val MAX_UTTERANCE_FRAMES = 60
        private const val RMS_SPEECH_THRESHOLD = 250.0
        private const val MAX_LOG_LINES = 40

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

        fun getHealthUrl(endpointUrl: String): String {
            val base = endpointUrl.substringBefore("?").trimEnd('/')
            return if (base.endsWith("/audio")) {
                base.removeSuffix("/audio") + "/health"
            } else {
                "$base/health"
            }
        }

        fun getTranscriptHistory(context: Context): String {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_TRANSCRIPT_LOG, "") ?: ""
        }

        fun appendTranscriptHistory(context: Context, line: String): String {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val current = prefs.getString(KEY_TRANSCRIPT_LOG, "") ?: ""
            val lines = current.split('\n').filter { it.isNotBlank() }.toMutableList()
            lines.add(line)
            val trimmed = if (lines.size > MAX_LOG_LINES) {
                lines.takeLast(MAX_LOG_LINES)
            } else {
                lines
            }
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
    private var recordingThread: Thread? = null
    private var uploadExecutor: ExecutorService? = null

    @Volatile
    private var isRecording = false

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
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

        val notification = buildNotification("Ouvindo PCM 16kHz… (toque para abrir)")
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
        val recordBufBytes = (minBuf.coerceAtLeast(frameShorts * 2 * 4))

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            recordBufBytes
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            isServiceRunning = false
            broadcastStatus("Não foi possível inicializar o AudioRecord (16kHz mono).", running = false)
            stopSelf()
            return
        }

        audioRecord = recorder
        recorder.startRecording()
        isRecording = true
        isServiceRunning = true
        broadcastStatus("Ouvindo PCM 16kHz mono → ${getEndpointUrl(this)}", running = true)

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

        while (isRecording && !Thread.currentThread().isInterrupted) {
            val read = audioRecord?.read(buffer, 0, buffer.size) ?: -1
            if (read <= 0) continue

            val rms = computeRms(buffer, read)
            val pcmBytes = shortsToLittleEndianBytes(buffer, read)
            val isVoice = rms >= RMS_SPEECH_THRESHOLD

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
                        val payload = speechBuffer.toByteArray()
                        enqueueAudioUpload(payload)
                    }
                    speechBuffer.reset()
                    inSpeech = false
                    speechFrames = 0
                    silenceFrames = 0
                    totalUtteranceFrames = 0
                }
            }
        }

        if (inSpeech && speechFrames >= MIN_SPEECH_FRAMES) {
            enqueueAudioUpload(speechBuffer.toByteArray())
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
            sendPcmToWhisper(url, pcmBytes)
        }
    }

    private fun sendPcmToWhisper(url: String, pcmBytes: ByteArray) {
        val request = Request.Builder()
            .url(url)
            .post(pcmBytes.toRequestBody("audio/pcm;rate=16000".toMediaType()))
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    broadcastStatus("Erro HTTP ${response.code} em $url", running = isServiceRunning)
                    return
                }
                val text = try {
                    JSONObject(rawBody).optString("text", "").trim()
                } catch (_: Exception) {
                    ""
                }
                if (text.isNotEmpty()) {
                    val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
                    val wakeTag = if (text.lowercase(Locale.getDefault()).contains("clarice")) "🔔 " else ""
                    val entry = "[$timeStr] $wakeTag$text"
                    appendTranscriptHistory(this, entry)
                    updateNotificationText("Última: $text")

                    val intent = Intent(ACTION_TRANSCRIPT).apply {
                        setPackage(packageName)
                        putExtra(EXTRA_TEXT, entry)
                    }
                    sendBroadcast(intent)
                }
            }
        } catch (e: Exception) {
            broadcastStatus("Falha ao enviar áudio para $url: ${e.message ?: "conexão recusada"}", running = isServiceRunning)
        }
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
            ).apply { description = "Monitora áudio PCM 16kHz e envia para o servidor Whisper local" }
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
        recordingThread?.interrupt()
        try {
            audioRecord?.stop()
        } catch (_: Exception) {}
        try {
            audioRecord?.release()
        } catch (_: Exception) {}
        audioRecord = null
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
