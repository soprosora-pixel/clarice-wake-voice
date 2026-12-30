package com.clarice.wakevoice

import android.app.Dialog
import android.content.Intent
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.telephony.PhoneNumberUtils
import android.text.InputType
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import java.util.concurrent.atomic.AtomicBoolean

/** Visible, local controls. No external intent can start a task or submit a message. */
class ControlPanel(private val host: MainActivity) {
    private fun dp(v: Int) = (host.resources.displayMetrics.density * v).toInt()
    private fun body() = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(12), dp(20), dp(12))
    }
    private fun note(value: String) = TextView(host).apply {
        text = value
        textSize = 15f
        setPadding(0, dp(6), 0, dp(6))
    }
    private fun tell(s: String) = Toast.makeText(host, s, Toast.LENGTH_LONG).show()
    private val choose = host.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != android.app.Activity.RESULT_OK) return@registerForActivityResult
        val uri = result.data?.data ?: return@registerForActivityResult
        var name = ""
        var phone = ""
        try {
            host.contentResolver.query(uri, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), null, null, null)?.use {
                if (it.moveToFirst()) {
                    name = it.getString(0).orEmpty()
                    phone = it.getString(1).orEmpty()
                }
            }
        } catch (_: Exception) { /* User may type the selected number instead. */ }
        favorite(name, phone)
    }

    private val report = MatrixReport(host)

    fun show() {
        val sttLabel = if (PhoneDirectory.getSttMode(host) == PhoneDirectory.STT_MODE_HYBRID) "Android offline + Vosk" else "Vosk offline"
        val sendLabel = if (PhoneDirectory.isDirectSendEnabled(host)) "Direto (Jarvis 2.0)" else "Confirmar antes de enviar"
        val options = arrayOf(
            "Testar na tela",
            "Interpretar uma frase",
            "Outros apps",
            "Escuta • $sttLabel  |  Voz • Kokoro pf_dora",
            "Envio de mensagens: $sendLabel",
            "Vocabulário pessoal",
            "Vincular contato do WhatsApp",
            "Apagar contatos vinculados",
            "Testar voz e nomes",
            "Ensaio / Instrumentação",
            "Enviar relatório para a MATRIX",
            "Como comandar"
        )
        AlertDialog.Builder(host).setTitle("Testes e apps • 2.0")
            .setItems(options) { _, i -> when (i) {
                0 -> testScreen()
                1 -> parseExample()
                2 -> apps()
                3 -> toggleSttMode()
                4 -> toggleSendMode()
                5 -> personalVocabDialog()
                6 -> try {
                    choose.launch(Intent(Intent.ACTION_PICK).apply { type = Phone.CONTENT_TYPE })
                } catch (_: Exception) { favorite("", "") }
                7 -> AlertDialog.Builder(host).setTitle("Remover vínculos locais?")
                    .setMessage("Os contatos da agenda e as conversas ficam intactos.")
                    .setPositiveButton("Remover") { _, _ -> PhoneDirectory.forgetFavorites(host) }
                    .setNegativeButton("Cancelar", null).show()
                8 -> voiceLab()
                9 -> instrumentationDialog()
                10 -> report.preview()
                else -> AlertDialog.Builder(host).setTitle("Comandos de voz (Jarvis 2.0)")
                    .setMessage("Diga “Oi Clarice”. Quando aparecer o indicador verde FALE, diga a próxima ordem. Diga “Clarice, para” para cancelar.\n\n" +
                       "• Abrir apps: “Abre o zap pra mim”, “Abra o YouTube e clique na lupa”, “Volte para o aplicativo anterior”.\n\n" +
                       "• YouTube: “Clica na lupa de pesquisa”, “Digite Aurora Boreal”, “Pesquise”, “Coloca a música Sol”, “Abra o segundo vídeo”, “Dá play”, “Pausa”, “Próximo vídeo”, “Desce a tela”.\n\n" +
                       "• Diga “mostra o mouse”, “desce”, “vai pra esquerda”, “direita um pouco”, “clica aqui” e “esconde o mouse”. Use “rola a tela” para rolar com o ponteiro ativo.\n\n" +
                       "• Diga “manda mensagem pra Nina”. Se houver opções, diga “a segunda”. Confira o nome antes de ditar. Diga “fechar aplicativo” para voltar ao início.\n\n" +
                       "• WhatsApp e Telegram:\n" +
                       "  - Envio direto (2.0): “Envie um oi para Ana Silva”. O envio direto depende do modo escolhido. Na revisão, diga “confirmo o envio”.\n" +
                       "  - Só digitar / rascunho: “Digite boa tarde, mas não envie”, “Digite no WhatsApp boa tarde sem enviar”, “Deixe como rascunho”.\n\n" +
                       "• Outros apps e internet: “Abra o navegador e pesquise o clima de amanhã”, “O que aparece na minha tela?”, “Mostre os botões”, “Toque em ...”.\n\n" +
                       "• Proteção: Exclusões e compras nunca são executadas sozinhas. Diga “Clarice, para”, “Cancela” ou “Deixa pra lá” a qualquer momento.")
                    .setPositiveButton("Entendi", null).show()
            }}.setNegativeButton("Fechar", null).show()
    }

    private fun toggleSttMode() {
        val modes = arrayOf("Android pt-BR offline com Vosk de reserva", "Vosk em português offline")
        val cur = if (PhoneDirectory.getSttMode(host) == PhoneDirectory.STT_MODE_HYBRID) 0 else 1
        AlertDialog.Builder(host).setTitle("Seletor do motor de reconhecimento")
            .setSingleChoiceItems(modes, cur) { dlg, which ->
                val next = if (which == 0) PhoneDirectory.STT_MODE_HYBRID else PhoneDirectory.STT_MODE_VOSK
                PhoneDirectory.setSttMode(host, next)
                tell("Motor alterado para: ${modes[which]}")
                dlg.dismiss()
            }
            .setNegativeButton("Fechar", null).show()
    }

    private fun toggleSendMode() {
        val modes = arrayOf("Jarvis Direto (2.0 • envia ordem completa inequívoca)", "Revisar (sempre pede 'confirmo o envio')")
        val cur = if (PhoneDirectory.isDirectSendEnabled(host)) 0 else 1
        AlertDialog.Builder(host).setTitle("Modo de envio de mensagens")
            .setSingleChoiceItems(modes, cur) { dlg, which ->
                PhoneDirectory.setDirectSendEnabled(host, which == 0)
                tell("Modo de envio atualizado.")
                dlg.dismiss()
            }
            .setNegativeButton("Fechar", null).show()
    }

    private fun personalVocabDialog() {
        val prefs = PhoneDirectory.personalVocab(host)
        val box = body()
        val types = arrayOf("Apelido de app (app:)", "Atalho de comando (cmd:)")
        val spinner = Spinner(host).apply {
            adapter = ArrayAdapter(host, android.R.layout.simple_spinner_dropdown_item, types)
        }
        val spoken = EditText(host).apply { hint = "Como você fala (ex: meu editor)" }
        val target = EditText(host).apply { hint = "Alvo real (ex: CapCut)" }
        val list = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        fun refresh() {
            list.removeAllViews()
            for ((k, v) in prefs.all.toSortedMap()) {
                list.addView(Button(host).apply {
                    text = "Remover  $k → $v"
                    isAllCaps = false
                    setOnClickListener { prefs.edit().remove(k).apply(); refresh() }
                })
            }
        }
        box.addView(note("Vocabulário pessoal local (nunca enviado ao GitHub)."))
        box.addView(spinner)
        box.addView(spoken)
        box.addView(target)
        box.addView(Button(host).apply {
            text = "Salvar atalho local"
            setOnClickListener {
                val pfx = if (spinner.selectedItemPosition == 0) PersonalVocab.PREFIX_APP else PersonalVocab.PREFIX_CMD
                val k = pfx + PersonalVocab.normalizeKey(spoken.text.toString())
                val v = target.text.toString().trim()
                if (spoken.text.isNullOrBlank() || v.isBlank()) {
                    tell("Preencha os dois campos.")
                } else {
                    prefs.edit().putString(k, v).apply()
                    spoken.text.clear(); target.text.clear(); refresh()
                }
            }
        })
        box.addView(list)
        refresh()
        AlertDialog.Builder(host).setTitle("Vocabulário pessoal")
            .setView(ScrollView(host).apply { addView(box) })
            .setPositiveButton("Fechar", null).show()
    }

    private fun instrumentationDialog() {
        val diag = WakeWordService.lastSpeechDiagnostics
        val traces = WakeWordService.recentTraces()
        val msg = buildString {
            append("=== MOTOR DE FALA ===\n")
            if (diag != null) {
                append("API: ${diag.apiLevel} | Rec: ${diag.recognitionAvailable} | OnDevice: ${diag.onDeviceAvailable}\n")
                append("pt-BR instalado: ${diag.ptBrOnDeviceInstalled} | suportado: ${diag.ptBrOnDeviceSupported}\n")
                append("EXTRA_AUDIO_SOURCE pipe: ${diag.pipeSupport}\n")
                append("Detalhe: ${diag.detail}\n\n")
            } else {
                append("Inicie a escuta para coletar diagnóstico ao vivo.\n\n")
            }
            append("TURNOS • tempo após captura (sem a pausa final da fala)\n")
            if (traces.isEmpty()) {
                append("Nenhum turno registrado ainda.")
            } else {
                for (t in traces.reversed().take(10)) {
                    append("#${t.utteranceId} [${t.engine}] stt=${t.sttMs}ms parse=${t.parseMs}ms exec=${t.execMs}ms total=${t.totalMs}ms\n")
                    append("  Fala: ${t.rawTranscript}\n")
                    append("  Intent: ${t.normalizedIntent} | App: ${t.targetApp}\n")
                    append("  Ação: ${t.actionExecuted} → ${t.observedResult}\n\n")
                }
            }
        }
        AlertDialog.Builder(host).setTitle("Ensaio / Instrumentação (volátil)")
            .setMessage(msg)
            .setNeutralButton("Limpar") { _, _ -> WakeWordService.clearTraces(); MatrixSnapshot.clear() }
            .setNegativeButton("MATRIX") { _, _ -> report.preview() }
            .setPositiveButton("Fechar", null)
            .show()
    }

    private fun voiceLab() {
        val prefs = PhoneDirectory.speechNames(host)
        val box = body()
        val ready = WakeWordService.isServiceRunning &&
            WakeWordService.getEndpointUrl(host) == WakeWordService.ENDPOINT_URL
        val help = if (ready) "Espere a Clarice ficar em silêncio. Fale um nome sem chamar a Clarice. Neste teste, a fala não dispara ações."
            else "Para testar a voz, feche esta janela e inicie a escuta com o endereço local. Você também pode digitar os dois nomes abaixo."
        box.addView(note(help))
        val preview = note(if (ready) "Aguardando sua voz…" else "Correção manual")
        box.addView(preview)
        fun field(label: String) = EditText(host).apply {
            hint = label
            isSingleLine = true
            isSaveEnabled = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(android.text.InputFilter.LengthFilter(92))
            box.addView(this)
        }
        val heard = field("Como o nome foi ouvido")
        val correct = field("Nome correto, igual ao da conversa")
        box.addView(note("Só corrige este nome inteiro, isolado ou como destinatário. Não altera o texto da mensagem."))
        val activation = PhoneDirectory.prefs(host)
        box.addView(Button(host).apply {
            text = "Usar a saudação ouvida como ‘Oi, Clarice’"
            isAllCaps = false
            setOnClickListener {
                val key = VoiceOrder.labelKey(heard.text.toString())
                if (!key.matches(Regex("(oi|ola|ei|o|hoje) [a-z]{2,15}( [a-z]{2,10})?")) ||
                    VoiceOrder.parse(key) != null) {
                    tell("Teste dizendo Oi Clarice e confira a saudação ouvida.")
                } else {
                    activation.edit().putString("wake_alias_v2", key).apply()
                    tell("Saudação local salva. Ela só ativa a escuta.")
                }
            }
        })
        box.addView(Button(host).apply {
            text = "Remover saudação alternativa"
            isAllCaps = false
            setOnClickListener { activation.edit().remove("wake_alias_v2").apply(); tell("Saudação alternativa removida.") }
        })
        val list = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        fun refresh() {
            list.removeAllViews()
            for ((key, value) in prefs.all.toSortedMap()) {
                list.addView(Button(host).apply {
                    text = "Remover   $key → $value"
                    isAllCaps = false
                    setOnClickListener {
                        prefs.edit().remove(key).apply()
                        refresh()
                    }
                })
            }
        }
        box.addView(Button(host).apply {
            text = "Salvar correção"
            setOnClickListener {
                val key = SpeechNames.normalized(heard.text.toString())
                val value = correct.text.toString().trim()
                if (!SpeechNames.valid(key) || !SpeechNames.valid(value) ||
                    SpeechNames.normalized(value) == key) {
                    tell("Use dois nomes diferentes, sem comandos ou números.")
                } else if (prefs.all.size >= 100 && !prefs.contains(key)) {
                    tell("Remova uma correção para salvar outra.")
                } else if (prefs.contains(key) && prefs.getString(key, "") != value) {
                    tell("Remova a correção anterior antes de trocar o nome.")
                } else {
                    prefs.edit().putString(key, value).apply()
                    preview.text = "Salvo. Fale o nome de novo para conferir."
                    heard.text.clear()
                    correct.text.clear()
                    refresh()
                }
            }
        })
        box.addView(list)
        refresh()
        val dialog = AlertDialog.Builder(host).setTitle("Testar voz e nomes")
            .setView(ScrollView(host).apply { addView(box) })
            .setNegativeButton("Fechar", null).create()
        val receive: (String, Int) -> Unit = { raw, ms ->
            host.runOnUiThread {
                if (dialog.isShowing && !host.isFinishing) {
                    val fixed = SpeechNames.resolve(prefs.all, raw)
                    preview.text = when {
                        ms < 0 -> "Fala longa demais. Tente uma frase mais curta."
                        raw.isBlank() -> "Sem transcrição. Fale novamente perto do microfone."
                        else -> "Ouvi “$raw” • $ms ms" + if (fixed == raw) "" else "\nNome corrigido para “$fixed”"
                    }
                    if (raw.isNotBlank() && raw.length <= 90 && heard.text.isBlank() && correct.text.isBlank())
                        heard.setText(raw)
                }
            }
        }
        val observer = object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStop(owner: androidx.lifecycle.LifecycleOwner) {
                dialog.dismiss()
                owner.lifecycle.removeObserver(this)
            }
        }
        dialog.setOnDismissListener {
            if (WakeWordService.voiceTest === receive) WakeWordService.voiceTest = null
            host.lifecycle.removeObserver(observer)
        }
        host.lifecycle.addObserver(observer)
        ClariceWatchService.cancel()
        WakeWordService.voiceTest = receive
        dialog.show()
    }

    private fun parseExample() {
        val box = body()
        val input = EditText(host).apply {
            hint = "Abre o zap pra mim"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val result = note("Só interpreta. Nada será digitado em outro app ou enviado.")
        box.addView(input)
        box.addView(Button(host).apply {
            text = "Interpretar"
            setOnClickListener {
                val order = PersonalVocab.applyVocab(
                    PhoneDirectory.speechNames(host).all,
                    PhoneDirectory.personalVocab(host).all,
                    VoiceOrder.parse(input.text.toString()),
                    false
                )
                result.text = if (order == null) "Não identifiquei um comando local." else buildString {
                    append(order.summary())
                    append(" • Op=").append(order.op.name)
                    if (order.app.isNotBlank()) append("\nApp • ").append(VoiceOrder.appName(order.app))
                    if (order.who.isNotBlank()) append("\nPara • ").append(order.who)
                    if (order.text.isNotBlank()) append("\nConteúdo • ").append(order.text)
                    if (order.next != null) append("\nPróximo passo • ").append(order.next.op.name).append(" (").append(order.next.text).append(")")
                    if (order.destructive) append("\n⚠️ Proteção: ação destrutiva exige toque manual.")
                }
            }
        })
        box.addView(result)
        AlertDialog.Builder(host).setTitle("Conferir interpretação").setView(box)
            .setPositiveButton("Fechar", null).show()
    }

    private fun apps() {
        Thread {
            val rows = PhoneDirectory.installed(host).entries.filter { PhoneDirectory.selectable(it.key, it.value) }
                .sortedBy { it.value.lowercase() }
            host.runOnUiThread {
                if (host.isFinishing || host.isDestroyed) return@runOnUiThread
                val allowed = PhoneDirectory.selected(host)
                val checked = BooleanArray(rows.size) { allowed.contains(rows[it].key) }
                val names = rows.map { it.value }.toTypedArray()
                AlertDialog.Builder(host).setTitle("Permitir navegação e digitação")
                    .setMultiChoiceItems(names, checked) { _, idx, on -> checked[idx] = on }
                    .setNeutralButton("Habilitar todos compatíveis") { _, _ ->
                        val count = PhoneDirectory.enableAllCompatible(host)
                        tell("$count aplicativos compatíveis habilitados.")
                    }
                    .setPositiveButton("Salvar") { _, _ ->
                        PhoneDirectory.setSelected(host, rows.indices.filter { checked[it] }.map { rows[it].key }.toSet())
                        tell("Seleção salva neste celular.")
                    }.setNegativeButton("Cancelar", null).show()
            }
        }.start()
    }

    private fun favorite(name: String, phone: String) {
        val box = body()
        val title = EditText(host).apply { hint = "Nome igual ao título da conversa"; setText(name) }
        val number = EditText(host).apply {
            hint = "Número com código do país e DDD"
            inputType = InputType.TYPE_CLASS_PHONE
            setText(PhoneNumberUtils.formatNumberToE164(phone, "BR") ?: phone)
        }
        box.addView(note("Confira o nome e o número. O vínculo fica no celular e permite abrir a conversa sem depender da lupa."))
        box.addView(title)
        box.addView(number)
        AlertDialog.Builder(host).setTitle("Contato do WhatsApp").setView(box)
            .setPositiveButton("Salvar") { _, _ ->
                val ok = PhoneDirectory.saveFavorite(host, title.text.toString(), number.text.toString())
                tell(if (ok) "Vínculo salvo." else "Confira o nome e o número internacional.")
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun testScreen() {
        val service = ClariceWatchService.instance
        if (!ClariceWatchService.optedIn(host) || service == null) {
            tell("Ative o controle local e confira a acessibilidade primeiro.")
            return
        }
        val dialog = Dialog(host)
        val visible = AtomicBoolean(true)
        val content = body()
        val status = note("Aguarde a Clarice digitar, tocar e rolar. Nada será enviado.")
        val edit = EditText(host).apply {
            id = R.id.voice_probe_input
            hint = "Teste de digitação"
            showSoftInputOnFocus = false
            isSaveEnabled = false
        }
        var touched = false
        val click = Button(host).apply {
            id = R.id.voice_probe_click
            text = "Aguardando toque"
            isFocusableInTouchMode = false
            setOnClickListener { touched = true; text = "Toque recebido" }
        }
        val scroll = ScrollView(host).apply {
            id = R.id.voice_probe_scroll
            addView(note((1..12).joinToString("\n") { "Linha de teste " + it }))
        }
        content.addView(note("Teste do controle local").apply { textSize = 20f })
        content.addView(status)
        content.addView(edit)
        content.addView(click)
        content.addView(scroll, ViewGroup.LayoutParams.MATCH_PARENT, dp(104))
        content.addView(Button(host).apply { text = "Fechar"; setOnClickListener { dialog.dismiss() } })
        dialog.setContentView(content)
        dialog.setOnDismissListener { visible.set(false) }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        dialog.show()
        dialog.window?.setLayout((host.resources.displayMetrics.widthPixels * .9f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        service.testVisibleControls({ visible.get() }) { problem ->
            val typed = edit.text.toString() == "Boa tarde, tudo bem?"
            val rolled = scroll.scrollY > 0
            MatrixSnapshot.mark(if (typed) MatrixSnapshot.Event.TEST_TYPE_OK else MatrixSnapshot.Event.TEST_TYPE_FAILED)
            MatrixSnapshot.mark(if (touched) MatrixSnapshot.Event.TEST_TOUCH_OK else MatrixSnapshot.Event.TEST_TOUCH_FAILED)
            MatrixSnapshot.mark(if (rolled) MatrixSnapshot.Event.TEST_SCROLL_OK else MatrixSnapshot.Event.TEST_SCROLL_FAILED)
            fun ok(value: Boolean) = if (value) "OK" else "falhou"
            status.text = "Digitação • " + ok(typed) + "\nToque • " + ok(touched) + "\nRolagem • " + ok(rolled) +
                if (typed && touched && rolled) "\nTeste local concluído." else "\n" + problem
        }
    }
}
