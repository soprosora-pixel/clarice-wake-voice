package com.clarice.wakevoice

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Never export transcripts, arbitrary strings, server responses, device IDs or UI text. */
object MatrixSnapshot {
    enum class Event { START, HEALTH_OK, HEALTH_OFFLINE, HEALTH_HTTP, VOSK_READY, VOSK_FAILED, DORA_READY, DORA_FAILED,
        EMPTY_STT, NATIVE_NO_RESULT, OVERLAP, STALE, WINDOW_CHANGED, UNVERIFIED_LAUNCH, CHAT_UNAVAILABLE, SUPERSEDED, MIC_RECOVERY, MIC_BLOCKED,
        TEST_TOUCH_OK, TEST_TOUCH_FAILED, TEST_TYPE_OK, TEST_TYPE_FAILED, TEST_SCROLL_OK, TEST_SCROLL_FAILED }
    private val events = java.util.ArrayDeque<String>()
    @Synchronized fun mark(e: Event) {
        if (events.size >= 24) events.removeFirst()
        events.addLast(SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date()) + " " + e.name)
    }
    @Synchronized fun clear() = events.clear()
    @Synchronized private fun history() = events.joinToString("\n")
    @JvmStatic fun codes(engine: String, op: String, pkg: String, result: String): String {
        val source = when (engine) {
            "android_ondevice", "android_ondevice_mic", "android_ondevice_pipe" -> "Android"
            "vosk_pt" -> "Vosk"
            else -> "outro"
        }
        val intent = when {
            op.startsWith("BRAIN:") -> "CHAT"
            op == "WAKE_ONLY" -> "WAKE"
            op == "EMERGENCY_STOP" -> "STOP"
            else -> VoiceOrder.Op.values().firstOrNull { it.name == op }?.name ?: "outra"
        }
        val app = when {
            pkg == VoiceOrder.YT -> "YouTube"
            VoiceOrder.whatsapp(pkg) -> "WhatsApp"
            VoiceOrder.telegram(pkg) -> "Telegram"
            else -> "outro"
        }
        val outcome = when {
            intent == "CHAT" -> "RESPOSTA_CHAT"
            intent == "WAKE" -> "ATIVACAO"
            intent == "OPEN" && result.endsWith(" aberto.") -> "JANELA_CONFIRMADA"
            intent == "READ" && result.startsWith("No ") -> "TELA_LIDA"
            result.startsWith("Os resultados mudaram") -> "LISTA_MUDOU"
            result.startsWith("A seleção expirou") -> "OPCAO_VENCIDA"
            result.startsWith("Encontrei ") && result.contains(" opções") -> "ESCOLHA_CONTATO"
            result.startsWith("Não identifiquei um contato") -> "CONTATO_AUSENTE"
            result.startsWith("Mantive o aplicativo") -> "APP_FIXADO"
            result.startsWith("Não confirmei o nome") -> "TITULO_DIVERGENTE"
            result.startsWith("Ponteiro posicionado") -> "PONTEIRO_OK"
            result.startsWith("Ponteiro oculto") -> "PONTEIRO_OCULTO"
            result.startsWith("Toque aceito") -> "TOQUE_OK"
            result.startsWith("Campo selecionado") -> "CAMPO_SELECIONADO"
            result.startsWith("Conversa aberta") -> "CONVERSA_ABERTA"
            result.startsWith("Já existe um rascunho") -> "RASCUNHO_PRESERVADO"
            result == "Pesquisa aberta." -> "CAMPO_ABERTO"
            result == "Texto digitado na pesquisa." || result == "Texto digitado no campo selecionado." -> "TEXTO_OK"
            result == "Vejo os resultados no YouTube." -> "RESULTADOS_OK"
            result == "Reprodução iniciada e verificada." || result == "Reprodução verificada." ||
                result == "Reprodução pausada e verificada." -> "PLAYER_OK"
            result == "O campo de pesquisa não aceitou o texto." -> "TEXTO_RECUSADO"
            result == "O texto da pesquisa não ficou como solicitado." -> "TEXTO_DIVERGENTE"
            result.startsWith("Não encontrei um campo") || result.startsWith("Não consegui abrir o campo") -> "CAMPO_AUSENTE"
            result.startsWith("Preenchi a pesquisa.") -> "SEM_ACAO_BUSCAR"
            result.startsWith("Pedi a busca.") -> "RESULTADOS_NAO_VERIFICADOS"
            result.contains("não confirmei o player", true) || result.contains("Não confirmei mudança na reprodução") -> "PLAYER_NAO_VERIFICADO"
            result.startsWith("A tela mudou") -> "JANELA_MUDOU"
            result.startsWith("Ative o controle") -> "CONTROLE_DESLIGADO"
            result.startsWith("A acessibilidade está") -> "SEM_ACESSIBILIDADE"
            result.startsWith("Não ") -> "NAO_CONCLUIDO"
            result.endsWith("?") -> "PERGUNTA"
            else -> "SEM_CLASSIFICACAO"
        }
        return "$source $intent $app $outcome"
    }

    @JvmStatic fun render(c: Context): String = buildString {
        appendLine("CLARICE WAKE VOICE 2.0 • DIAGNÓSTICO")
        appendLine(SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(Date()))
        appendLine("Android API ${Build.VERSION.SDK_INT}")
        appendLine("controle=${ClariceWatchService.optedIn(c)} acessibilidade=${ClariceWatchService.isAccessibilityEnabled(c)} conectado=${ClariceWatchService.instance != null}")
        appendLine("serviço=${WakeWordService.isServiceRunning} sessão=${WakeWordService.isSessionActive} ação=${ClariceWatchService.runningAction()}")
        appendLine("híbrido=${PhoneDirectory.getSttMode(c) == PhoneDirectory.STT_MODE_HYBRID} endereço_local=${WakeWordService.getEndpointUrl(c) == WakeWordService.ENDPOINT_URL}")
        val d = WakeWordService.lastSpeechDiagnostics
        if (d != null) appendLine("nativo=${d.onDeviceAvailable} ptBR=${d.ptBrOnDeviceInstalled} áudio_externo=${d.pipeSupport.name}")
        else appendLine("Diagnóstico do reconhecedor ainda indisponível")
        appendLine("\nEventos recentes (hora local)")
        appendLine(history().ifBlank { "Sem eventos" })
        appendLine("\nTurnos • ms após captura, sem a pausa final e sem áudio de saída")
        val traces = WakeWordService.recentTraces().takeLast(24)
        if (traces.isEmpty()) appendLine("Sem turnos nesta sessão do aplicativo")
        for (t in traces) {
            append(SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(t.finishedAt)))
            append(" #${t.utteranceId} ")
            appendLine(codes(t.engine,t.normalizedIntent,t.targetApp,t.observedResult))
            appendLine("  voz=${t.sttMs} análise=${t.parseMs} ação=${t.execMs} total=${t.totalMs}")
        }
    }
}

/** Explicit, user-selected Google Drive destination. No embedded folder, account or API key. */
class MatrixReport(private val host: MainActivity) {
    private val directory get() = File(host.cacheDir, "matrix-reports")
    private val prefs = host.getSharedPreferences("matrix-saf", Context.MODE_PRIVATE)
    private fun message(s: String) = Toast.makeText(host,s,Toast.LENGTH_LONG).show()
    private val create = host.registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val name = prefs.getString("pending", null)
        prefs.edit().remove("pending").apply()
        if (uri == null) { message("Cancelado. Nenhum relatório enviado."); return@registerForActivityResult }
        if (uri.scheme != "content" || name.isNullOrBlank() || File(name).name != name) {
            message("Escolha o destino novamente."); return@registerForActivityResult
        }
        val file = File(directory, name)
        Thread {
            val ok = runCatching {
                val data = file.readBytes()
                check(data.isNotEmpty() && data.size < 32768)
                requireNotNull(host.contentResolver.openOutputStream(uri, "w")).use { it.write(data) }
            }.isSuccess
            host.runOnUiThread {
                if (!host.isFinishing && !host.isDestroyed) {
                    if (ok) message("TXT salvo no destino escolhido. Confira a sincronização no Drive.")
                    else message("Não foi possível salvar. Tente pelo botão Google Drive.")
                }
            }
        }.start()
    }
    fun preview() {
        val time = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())
        val name = "CLARICE-WAKE-2.0-ERRO-$time-${UUID.randomUUID().toString().take(6)}.txt"
        val data = MatrixSnapshot.render(host)
        AlertDialog.Builder(host).setTitle("Enviar relatório para a MATRIX")
            .setMessage("No Google Drive, escolha MATRIX → Pasta 04 e toque em Salvar. Acompanhe a sincronização pelo Drive.\n\n" +
                "Somente os dados abaixo serão incluídos. Sem áudio, conversas, nomes, imagens, endereços ou tokens.\n\n$name\n\n$data")
            .setNegativeButton("Cancelar",null)
            .setNeutralButton("Salvar TXT") { _, _ -> export(name,data,false) }
            .setPositiveButton("Google Drive") { _, _ -> export(name,data,true) }
            .show()
    }
    private fun export(name: String, data: String, drive: Boolean) {
        val pending = prefs.getString("pending", null)
        Thread {
            val file = runCatching {
                directory.mkdirs()
                directory.listFiles()?.filter { it.isFile && it.name != pending &&
                    System.currentTimeMillis()-it.lastModified()>86400000L }?.forEach { it.delete() }
                File(directory, name).also { it.writeText(data) }
            }.getOrNull()
            host.runOnUiThread {
                if (host.isFinishing || host.isDestroyed) return@runOnUiThread
                if (file == null) { message("Falha ao preparar o TXT."); return@runOnUiThread }
                if (drive) {
                    val opened = runCatching {
                        val uri = FileProvider.getUriForFile(host, host.packageName + ".matrix.files", file)
                        host.startActivity(Intent(Intent.ACTION_SEND).apply {
                            setPackage("com.google.android.apps.docs")
                            type = "text/plain"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            putExtra(Intent.EXTRA_TITLE, name)
                            clipData = ClipData.newUri(host.contentResolver, name, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        })
                    }.isSuccess
                    if (opened) return@runOnUiThread
                    message("Escolha Google Drive → MATRIX → Pasta 04 ou salve o TXT no celular.")
                }
                try {
                    prefs.edit().putString("pending",name).apply()
                    create.launch(name)
                } catch (_: Exception) {
                    prefs.edit().remove("pending").apply()
                    AlertDialog.Builder(host).setTitle("Seletor de arquivos indisponível")
                        .setMessage("Você pode copiar o diagnóstico e colar na conversa.")
                        .setPositiveButton("Copiar") { _, _ ->
                            (host.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                .setPrimaryClip(ClipData.newPlainText(name,data))
                        }.setNegativeButton("Cancelar",null).show()
                }
            }
        }.start()
    }
}
