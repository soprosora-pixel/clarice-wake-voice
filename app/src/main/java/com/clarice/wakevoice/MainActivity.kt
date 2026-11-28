package com.clarice.wakevoice

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.clarice.wakevoice.databinding.ActivityMainBinding
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val PERM_REQUEST_CODE = 101

    private val healthClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .build()

    private val serviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                WakeWordService.ACTION_TRANSCRIPT -> refreshTranscriptLog()
                WakeWordService.ACTION_STATUS -> {
                    val msg = intent.getStringExtra(WakeWordService.EXTRA_STATUS_MSG)
                    val running = intent.getBooleanExtra(WakeWordService.EXTRA_IS_RUNNING, WakeWordService.isServiceRunning)
                    updateUI(statusOverride = msg, runningOverride = running)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)

        val currentUrl = WakeWordService.getEndpointUrl(this)
        binding.etEndpointUrl.setText(currentUrl)

        binding.btnSaveTest.setOnClickListener { saveAndTestEndpoint() }
        binding.btnStart.setOnClickListener {
            saveEndpointQuietly()
            requestPermissionsAndStart()
        }
        binding.btnStop.setOnClickListener { stopWakeService() }
        binding.btnMuteSpeech.setOnClickListener {
            val intent = Intent(this, WakeWordService::class.java).apply {
                action = WakeWordService.ACTION_STOP_SPEAKING
            }
            startService(intent)
        }
        binding.btnClearLog.setOnClickListener {
            WakeWordService.clearTranscriptHistory(this)
            refreshTranscriptLog()
        }

        updateUI()
        refreshTranscriptLog()
        probeServerHealth(currentUrl)
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter().apply {
            addAction(WakeWordService.ACTION_TRANSCRIPT)
            addAction(WakeWordService.ACTION_STATUS)
        }
        ContextCompat.registerReceiver(this, serviceReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onResume() {
        super.onResume()
        updateUI()
        refreshTranscriptLog()
    }

    override fun onStop() {
        super.onStop()
        try {
            unregisterReceiver(serviceReceiver)
        } catch (_: IllegalArgumentException) {}
    }

    private fun saveEndpointQuietly(): String {
        val raw = binding.etEndpointUrl.text?.toString().orEmpty()
        val normalized = WakeWordService.setEndpointUrl(this, raw)
        if (raw.trim() != normalized) {
            binding.etEndpointUrl.setText(normalized)
        }
        return normalized
    }

    private fun saveAndTestEndpoint() {
        val url = saveEndpointQuietly()
        probeServerHealth(url)
    }

    private fun probeServerHealth(endpointUrl: String) {
        val healthUrl = WakeWordService.getHealthUrl(endpointUrl)
        binding.tvConnectionStatus.text = "Testando $healthUrl…"
        Thread {
            try {
                val req = Request.Builder().url(healthUrl).get().build()
                healthClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    val ok = resp.isSuccessful && try {
                        JSONObject(body).optBoolean("ok", false)
                    } catch (_: Exception) {
                        false
                    }
                    runOnUiThread {
                        binding.tvConnectionStatus.text = if (ok) {
                            "🟢 Whisper FastAPI online ($healthUrl)"
                        } else {
                            "⚠️ Resposta HTTP ${resp.code} em $healthUrl"
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    binding.tvConnectionStatus.text = "❌ Sem conexão em $healthUrl (${e.message ?: "offline"})"
                }
            }
        }.start()
    }

    private fun requestPermissionsAndStart() {
        val perms = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            perms.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (perms.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, perms.toTypedArray(), PERM_REQUEST_CODE)
        } else {
            startWakeService()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERM_REQUEST_CODE) {
            val micGranted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (micGranted) {
                startWakeService()
            } else {
                updateUI(statusOverride = "⚠️ Permissão de microfone negada — habilite nas configurações do app.", runningOverride = false)
            }
        }
    }

    private fun startWakeService() {
        val intent = Intent(this, WakeWordService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        updateUI(runningOverride = true)
    }

    private fun stopWakeService() {
        stopService(Intent(this, WakeWordService::class.java))
        updateUI(runningOverride = false)
    }

    private fun refreshTranscriptLog() {
        val history = WakeWordService.getTranscriptHistory(this)
        binding.tvTranscript.text = history.ifBlank {
            "Nenhuma interação ainda. Toque em 'Iniciar Escuta' e diga 'Oi Clarice'."
        }
        binding.scrollTranscript.post {
            binding.scrollTranscript.fullScroll(android.view.View.FOCUS_DOWN)
        }
    }

    private fun updateUI(
        statusOverride: String? = null,
        runningOverride: Boolean? = null
    ) {
        val running = runningOverride ?: WakeWordService.isServiceRunning
        binding.tvStatus.text = statusOverride ?: if (running) {
            "🎙️ Aguardando \"Oi Clarice\"…"
        } else {
            "🔴 Parado"
        }
        binding.btnStart.isEnabled = !running
        binding.btnStop.isEnabled = running
        binding.btnMuteSpeech.isEnabled = running
    }
}
