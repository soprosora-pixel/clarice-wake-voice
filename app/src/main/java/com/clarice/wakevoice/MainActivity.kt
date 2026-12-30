package com.clarice.wakevoice

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.clarice.wakevoice.databinding.ActivityMainBinding
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    companion object {
        private val AGENT_IDS = listOf("clarice_agente", "clarice_padrao", "agy", "agy2")
    }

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

        val agentLabels = listOf(
            "Clarice Agente (Grátis • Padrão)",
            "Clarice Padrão (Grátis)",
            "AGY (Usa créditos)",
            "AGY 2 (Usa créditos)"
        )
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, agentLabels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerAgent.adapter = adapter
        val savedProv = WakeWordService.getSelectedProvider(this)
        val initialIdx = AGENT_IDS.indexOf(savedProv).let { if (it >= 0) it else 0 }
        binding.spinnerAgent.setSelection(initialIdx, false)
        binding.spinnerAgent.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val chosen = AGENT_IDS.getOrElse(position) { "clarice_agente" }
                WakeWordService.setSelectedProvider(this@MainActivity, chosen)
                probeServerHealth(WakeWordService.getEndpointUrl(this@MainActivity))
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        binding.switchAudioBoost.isChecked = WakeWordService.isAudioBoostEnabled(this)
        binding.switchAudioBoost.setOnCheckedChangeListener { _, isChecked ->
            WakeWordService.setAudioBoostEnabled(this, isChecked)
        }

        val panel = ControlPanel(this)
        binding.btnTools.setOnClickListener { panel.show() }
        binding.btnSaveTest.setOnClickListener { saveAndTestEndpoint() }
        binding.btnWatchAccess.setOnClickListener {
            when {
                !ClariceWatchService.isAccessibilityEnabled(this) || ClariceWatchService.instance == null ->
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                ClariceWatchService.optedIn(this) -> {
                    ClariceWatchService.enableLocal(this, false)
                    updateUI()
                }
                else -> androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("Controle local por voz (Jarvis 2.0)")
                    .setMessage("Depois de “Oi, Clarice”, a escuta fica ativa por 60 segundos após cada resposta.\n\n" +
                        "A Clarice usa a acessibilidade para observar, clicar, rolar e digitar nos apps autorizados (WhatsApp, Telegram, YouTube e todos os apps habilitados em Testes e apps).\n\n" +
                        "• Escuta offline com Vosk em português. A voz é Kokoro pf_dora, pt-BR.\n" +
                        "• Confira o texto e diga “confirmo o envio”. Você pode escolher o envio direto de ordens completas em Testes e apps.\n" +
                        "• Exclusões, compras e pagamentos nunca são executados automaticamente.\n" +
                        "• Diga “Clarice, para”, “Cancela” ou toque em Parar para interromper imediatamente.")
                    .setPositiveButton("Ativar") { _, _ ->
                        val local = WakeWordService.setEndpointUrl(this, WakeWordService.ENDPOINT_URL)
                        binding.etEndpointUrl.setText(local)
                        ClariceWatchService.enableLocal(this, true)
                        updateUI()
                        probeServerHealth(local)
                    }
                    .setNegativeButton("Agora não", null)
                    .show()
            }
        }
        binding.btnWatchAccess.setOnLongClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            true
        }
        binding.btnStart.setOnClickListener {
            if (ClariceWatchService.isAccessibilityEnabled(this) && !ClariceWatchService.optedIn(this) &&
                ClariceWatchService.instance != null && !getPreferences(MODE_PRIVATE).getBoolean("explained15",false)) {
                getPreferences(MODE_PRIVATE).edit().putBoolean("explained15",true).apply()
                binding.btnWatchAccess.performClick()
            }
            saveEndpointQuietly()
            requestPermissionsAndStart()
        }
        binding.btnStop.setOnClickListener { stopWakeService() }
        binding.btnMuteSpeech.setOnClickListener {
            if (!WakeWordService.isServiceRunning) {
                updateUI(runningOverride = false)
                return@setOnClickListener
            }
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

        if (intent?.getBooleanExtra("auto_start_wake", false) == true && !WakeWordService.isServiceRunning) {
            requestPermissionsAndStart()
        }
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
        syncAgentSelection()
        binding.switchAudioBoost.isChecked = WakeWordService.isAudioBoostEnabled(this)
        updateUI()
        refreshTranscriptLog()
    }

    private fun syncAgentSelection() {
        val idx = AGENT_IDS.indexOf(WakeWordService.getSelectedProvider(this)).let { if (it >= 0) it else 0 }
        if (binding.spinnerAgent.selectedItemPosition != idx) {
            binding.spinnerAgent.setSelection(idx, false)
        }
    }

    override fun onStop() {
        super.onStop()
        try {
            unregisterReceiver(serviceReceiver)
        } catch (_: IllegalArgumentException) {}
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemptionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                    val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(i)
                }
            } catch (_: Exception) {}
        }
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
                    val json = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
                    val ok = resp.isSuccessful && json.optBoolean("ok", false)
                    MatrixSnapshot.mark(if (ok) MatrixSnapshot.Event.HEALTH_OK else MatrixSnapshot.Event.HEALTH_HTTP)
                    val appAgentLabel = WakeWordService.getProviderDisplayName(
                        WakeWordService.getSelectedProvider(this)
                    )
                    val sttModeTag = if (PhoneDirectory.getSttMode(this) == PhoneDirectory.STT_MODE_HYBRID) "Android + Vosk" else "Vosk"
                    runOnUiThread {
                        binding.tvConnectionStatus.text = if (ok) {
                            "🟢 Online • $appAgentLabel • Escuta • $sttModeTag  |  Voz • Kokoro"
                        } else {
                            "⚠️ Resposta HTTP ${resp.code} em $healthUrl"
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    MatrixSnapshot.mark(MatrixSnapshot.Event.HEALTH_OFFLINE)
                    binding.tvConnectionStatus.text = "Conversa offline. A escuta e o controle continuam locais • $healthUrl (${e.message ?: "offline"})"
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
        binding.root.postDelayed({ requestBatteryExemptionIfNeeded() }, 1200L)
    }

    private fun stopWakeService() {
        ClariceWatchService.cancel()
        stopService(Intent(this, WakeWordService::class.java))
        updateUI(runningOverride = false)
    }

    private fun refreshTranscriptLog() {
        val history = WakeWordService.getTranscriptHistory(this)
        binding.tvTranscript.text = history.ifBlank {
            "Nenhuma interação ainda. Toque em Iniciar e diga 'Oi, Clarice'."
        }
        binding.scrollTranscript.post {
            binding.scrollTranscript.fullScroll(android.view.View.FOCUS_DOWN)
        }
    }

    private fun updateUI(
        statusOverride: String? = null,
        runningOverride: Boolean? = null
    ) {
        syncAgentSelection()
        val running = runningOverride ?: WakeWordService.isServiceRunning
        binding.tvStatus.text = statusOverride ?: if (running) {
            WakeWordService.micLabel
        } else {
            "🔴 Parado"
        }
        val watchOn = ClariceWatchService.isAccessibilityEnabled(this)
        binding.btnWatchAccess.text = when {
            !watchOn -> "Permitir acessibilidade"
            ClariceWatchService.instance == null -> "Reconectar serviço"
            !ClariceWatchService.optedIn(this) -> "Ativar controle local"
            else -> "Desativar controle"
        }
        binding.btnStart.isEnabled = !running
        binding.btnStop.isEnabled = running
        binding.btnMuteSpeech.isEnabled = running
    }
}
