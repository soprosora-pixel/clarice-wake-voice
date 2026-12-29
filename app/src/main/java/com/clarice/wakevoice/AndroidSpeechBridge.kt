package com.clarice.wakevoice

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Native Android SpeechRecognizer bridge (pt-BR, on-device prioritized).
 * Supports both EXTRA_AUDIO_SOURCE PCM pipe reuse (API 33+) and exclusive single-shot mic handoff.
 * Never runs in a continuous loop and never competes with AudioRecord for the microphone.
 */
class AndroidSpeechBridge(private val context: Context) {

    enum class PipeSupport { UNKNOWN, SUPPORTED, UNSUPPORTED }

    data class RecognitionOutcome(
        val text: String,
        val alternatives: List<String>,
        val engine: String,
        val latencyMs: Long,
        val errorCode: Int = 0,
    )

    data class Diagnostics(
        val apiLevel: Int,
        val recognitionAvailable: Boolean,
        val onDeviceAvailable: Boolean,
        val ptBrOnDeviceInstalled: Boolean,
        val ptBrOnDeviceSupported: Boolean,
        val pipeSupport: PipeSupport,
        val detail: String,
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val probeExecutor = Executors.newSingleThreadExecutor()

    @Volatile var pipeSupport: PipeSupport = PipeSupport.UNKNOWN
        private set
    @Volatile private var pipeFailures = 0
    @Volatile private var languageChecked = false
    @Volatile private var pendingLatch: CountDownLatch? = null
    @Volatile private var ptBrInstalled = false
    @Volatile private var ptBrSupported = false
    @Volatile private var supportDetail = "não verificado"
    @Volatile private var activeRecognizer: SpeechRecognizer? = null

    init {
        probeSupportAsync()
    }

    fun isOnDeviceAvailable(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    }

    fun isAnyRecognitionAvailable(): Boolean {
        return isOnDeviceAvailable() && (!languageChecked || ptBrInstalled)
    }

    fun diagnostics(): Diagnostics {
        return Diagnostics(
            apiLevel = Build.VERSION.SDK_INT,
            recognitionAvailable = SpeechRecognizer.isRecognitionAvailable(context),
            onDeviceAvailable = isOnDeviceAvailable(),
            ptBrOnDeviceInstalled = ptBrInstalled,
            ptBrOnDeviceSupported = ptBrSupported,
            pipeSupport = pipeSupport,
            detail = supportDetail,
        )
    }

    fun resetPipeProbe() {
        pipeFailures = 0
        pipeSupport = PipeSupport.UNKNOWN
    }

    fun probeSupportAsync() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            supportDetail = "API ${Build.VERSION.SDK_INT} (<33): sem checkRecognitionSupport/EXTRA_AUDIO_SOURCE"
            pipeSupport = PipeSupport.UNSUPPORTED
            return
        }
        if (!isOnDeviceAvailable()) {
            pipeSupport = PipeSupport.UNSUPPORTED
            supportDetail = "on-device indisponível neste aparelho"
            return
        }
        mainHandler.post {
            try {
                val rec = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                val intent = buildBaseIntent()
                rec.checkRecognitionSupport(intent, probeExecutor, object : RecognitionSupportCallback {
                    override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                        val inst = recognitionSupport.installedOnDeviceLanguages
                        val supp = recognitionSupport.supportedOnDeviceLanguages
                        ptBrInstalled = inst.any { it.equals("pt-BR", ignoreCase = true) || it.equals("pt_BR", ignoreCase = true) }
                        languageChecked = true
                        if (!ptBrInstalled) pipeSupport = PipeSupport.UNSUPPORTED
                        ptBrSupported = ptBrInstalled || supp.any { it.equals("pt-BR", ignoreCase = true) || it.equals("pt_BR", ignoreCase = true) }
                        supportDetail = "instalado=$ptBrInstalled, suportado=$ptBrSupported (installed=${inst.take(4)})"
                        mainHandler.post { try { rec.destroy() } catch (_: Exception) {} }
                    }

                    override fun onError(error: Int) {
                        supportDetail = "checkRecognitionSupport erro=$error"
                        mainHandler.post { try { rec.destroy() } catch (_: Exception) {} }
                    }
                })
            } catch (e: Exception) {
                supportDetail = "erro probe: ${e.message}"
            }
        }
    }

    fun cancelActive() {
        pendingLatch?.countDown()
        val old = activeRecognizer
        mainHandler.post {
            if (activeRecognizer !== old) return@post
            try {
                activeRecognizer?.cancel()
                activeRecognizer?.destroy()
            } catch (_: Exception) {}
            activeRecognizer = null
        }
    }

    fun shutdown() {
        cancelActive()
        probeExecutor.shutdownNow()
    }

    private fun buildBaseIntent(): Intent {
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
    }

    private fun createRecognizerPair(): Pair<SpeechRecognizer, String>? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && isOnDeviceAvailable()) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context) to "android_ondevice"
        } else {
            null
        }
    }

    /**
     * Reuse already-captured 16kHz mono PCM16 bytes via EXTRA_AUDIO_SOURCE (API 33+ ParcelFileDescriptor pipe).
     * Automatically detects if the device provider ignores EXTRA_AUDIO_SOURCE.
     */
    fun recognizePcmViaPipe(
        pcmBytes: ByteArray,
        onPartial: ((String) -> Unit)? = null,
        timeoutMs: Long = 1600L,
    ): RecognitionOutcome {
        val t0 = SystemClock.elapsedRealtime()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || pipeSupport == PipeSupport.UNSUPPORTED) {
            return RecognitionOutcome("", emptyList(), "android_pipe_skipped", 0L, -1)
        }
        if (pcmBytes.size < 3200 || !isAnyRecognitionAvailable()) {
            return RecognitionOutcome("", emptyList(), "android_pipe_unavailable", 0L, -1)
        }

        val pipe = try {
            ParcelFileDescriptor.createPipe()
        } catch (_: Exception) {
            return RecognitionOutcome("", emptyList(), "android_pipe_error", 0L, -2)
        }
        val readFd = pipe[0]
        val writeFd = pipe[1]

        val latch = CountDownLatch(1)
        pendingLatch = latch
        val resultRef = AtomicReference<RecognitionOutcome?>(null)
        val sawSpeechStart = AtomicBoolean(false)
        val recRef = AtomicReference<SpeechRecognizer?>(null)

        mainHandler.post {
            if (latch.count == 0L) return@post
            val pair = try {
                createRecognizerPair()
            } catch (_: Exception) {
                null
            }
            if (pair == null) {
                try { readFd.close() } catch (_: Exception) {}
                try { writeFd.close() } catch (_: Exception) {}
                resultRef.set(RecognitionOutcome("", emptyList(), "android_unavailable", SystemClock.elapsedRealtime() - t0, -3))
                latch.countDown()
                return@post
            }
            val (rec, engLabel) = pair
            recRef.set(rec)
            activeRecognizer = rec

            rec.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() { sawSpeechStart.set(true) }
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    val elapsed = SystemClock.elapsedRealtime() - t0
                    resultRef.compareAndSet(null, RecognitionOutcome("", emptyList(), "${engLabel}_pipe", elapsed, error))
                    latch.countDown()
                }
                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.filter { it.isNotBlank() } ?: emptyList()
                    val best = matches.firstOrNull().orEmpty().trim()
                    val elapsed = SystemClock.elapsedRealtime() - t0
                    resultRef.compareAndSet(null, RecognitionOutcome(best, matches, "${engLabel}_pipe", elapsed, 0))
                    latch.countDown()
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val best = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                    if (best.isNotEmpty() && latch.count > 0L) onPartial?.invoke(best)
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = buildBaseIntent().apply {
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readFd)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, WakeWordService.SAMPLE_RATE)
            }
            try {
                rec.startListening(intent)
            } catch (_: Exception) {
                resultRef.compareAndSet(null, RecognitionOutcome("", emptyList(), "${engLabel}_pipe", SystemClock.elapsedRealtime() - t0, -4))
                latch.countDown()
            }
        }

        // A provider ignoring the pipe used to block write() before the timeout even began.
        // Keep the fd nonblocking and charge both the write and recognition to the same deadline.
        var written = 0
        val finished = try {
            val fd = writeFd.fileDescriptor
            val flags = android.system.Os.fcntlInt(fd, android.system.OsConstants.F_GETFL, 0)
            android.system.Os.fcntlInt(fd, android.system.OsConstants.F_SETFL,
                flags or android.system.OsConstants.O_NONBLOCK)
            while (written < pcmBytes.size && latch.count > 0L &&
                SystemClock.elapsedRealtime() - t0 < timeoutMs) {
                try {
                    val count = android.system.Os.write(fd, pcmBytes, written,
                        minOf(4096, pcmBytes.size - written))
                    if (count <= 0) break
                    written += count
                } catch (e: android.system.ErrnoException) {
                    if (e.errno != android.system.OsConstants.EAGAIN) throw e
                    Thread.sleep(6)
                }
            }
            writeFd.close()
            written == pcmBytes.size && latch.await(
                (timeoutMs - (SystemClock.elapsedRealtime() - t0)).coerceAtLeast(0L), TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            false
        } finally {
            latch.countDown()
            if (pendingLatch === latch) pendingLatch = null
            runCatching { writeFd.close() }
        }

        mainHandler.post {
            val r = recRef.get()
            if (r != null) {
                try { r.destroy() } catch (_: Exception) {}
                if (activeRecognizer === r) activeRecognizer = null
            }
        }
        try { readFd.close() } catch (_: Exception) {}

        val out = (if (finished) resultRef.get() else null)
            ?: RecognitionOutcome("", emptyList(), "android_pipe_timeout", SystemClock.elapsedRealtime() - t0, -5)
        if (!finished || out.errorCode != 0 || out.text.isBlank()) {
            pipeFailures += 1
            if (pipeFailures >= 2 || !sawSpeechStart.get()) {
                pipeSupport = PipeSupport.UNSUPPORTED
            }
        } else if (out.text.isNotBlank()) {
            pipeFailures = 0
            pipeSupport = PipeSupport.SUPPORTED
        }
        return out
    }

    /**
     * Single-shot exclusive mic turn (used only when AudioRecord has been stopped & released).
     * Never loops continuously.
     */
    fun recognizeExclusiveMicTurn(
        onPartial: ((String) -> Unit)? = null,
        onReady: (() -> Unit)? = null,
        timeoutMs: Long = 6500L,
    ): RecognitionOutcome {
        val t0 = SystemClock.elapsedRealtime()
        if (!isAnyRecognitionAvailable()) {
            return RecognitionOutcome("", emptyList(), "android_mic_unavailable", 0L, -1)
        }
        val latch = CountDownLatch(1)
        pendingLatch = latch
        val resultRef = AtomicReference<RecognitionOutcome?>(null)
        val recRef = AtomicReference<SpeechRecognizer?>(null)

        mainHandler.post {
            if (latch.count == 0L) return@post
            val pair = try {
                createRecognizerPair()
            } catch (_: Exception) {
                null
            }
            if (pair == null) {
                resultRef.set(RecognitionOutcome("", emptyList(), "android_mic_unavailable", SystemClock.elapsedRealtime() - t0, -3))
                latch.countDown()
                return@post
            }
            val (rec, engLabel) = pair
            recRef.set(rec)
            activeRecognizer = rec

            rec.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { if(latch.count > 0L) onReady?.invoke() }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    resultRef.compareAndSet(null, RecognitionOutcome("", emptyList(), "${engLabel}_mic", SystemClock.elapsedRealtime() - t0, error))
                    latch.countDown()
                }
                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.filter { it.isNotBlank() } ?: emptyList()
                    val best = matches.firstOrNull().orEmpty().trim()
                    resultRef.compareAndSet(null, RecognitionOutcome(best, matches, "${engLabel}_mic", SystemClock.elapsedRealtime() - t0, 0))
                    latch.countDown()
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val best = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                    if (best.isNotEmpty() && latch.count > 0L) onPartial?.invoke(best)
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = buildBaseIntent().apply {
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 760L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
            }
            try {
                rec.startListening(intent)
            } catch (_: Exception) {
                resultRef.compareAndSet(null, RecognitionOutcome("", emptyList(), "${engLabel}_mic", SystemClock.elapsedRealtime() - t0, -4))
                latch.countDown()
            }
        }

        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {}
        latch.countDown()
        if (pendingLatch === latch) pendingLatch = null

        mainHandler.post {
            val r = recRef.get()
            if (r != null) {
                try { r.destroy() } catch (_: Exception) {}
                if (activeRecognizer === r) activeRecognizer = null
            }
        }

        return resultRef.get() ?: RecognitionOutcome("", emptyList(), "android_mic_timeout", SystemClock.elapsedRealtime() - t0, -5)
    }
}
