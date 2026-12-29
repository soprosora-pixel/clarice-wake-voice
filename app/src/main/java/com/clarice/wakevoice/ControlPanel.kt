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
        textSize = 16f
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
    fun show() {
        val options = arrayOf("Testar na tela", "Interpretar uma frase", "Outros apps", "Vincular contato do WhatsApp",
            "Apagar contatos vinculados", "Como comandar")
        AlertDialog.Builder(host).setTitle("Testes e apps • 1.5")
            .setItems(options) { _, i -> when(i) {
                0 -> testScreen()
                1 -> parseExample()
                2 -> apps()
                3 -> try {
                    choose.launch(Intent(Intent.ACTION_PICK).apply { type = Phone.CONTENT_TYPE })
                } catch (_: Exception) { favorite("", "") }
                4 -> AlertDialog.Builder(host).setTitle("Remover vínculos locais?")
                    .setMessage("Os contatos da agenda e as conversas ficam intactos.")
                    .setPositiveButton("Remover"){_,_->PhoneDirectory.forgetFavorites(host)}
                    .setNegativeButton("Cancelar",null).show()
                else -> AlertDialog.Builder(host).setTitle("Comandos de voz")
                    .setMessage("Comece com “Oi Clarice”. Espere a resposta terminar antes do próximo comando.\n\n" +
                       "“Abra o WhatsApp e mande um oi pra Ana.” Confira o rascunho. Diga “confirmo o envio” em 30 segundos ou “cancelar”.\n\n" +
                       "“Digite no Telegram boa tarde, tudo bem?” Se ela pedir um nome, diga o nome da conversa.\n\n" +
                       "“Abra o YouTube.” “Pesquise Asa Branca.” “Abra o segundo resultado.”\n\n" +
                       "“Pesquise na internet a previsão do tempo.”\n\n" +
                       "Em Outros apps, marque os apps desejados. Depois diga “Abra o Relógio”, “Mostre os botões”, “Toque em cronômetro”, “Role para baixo” ou “Volte”. Para ditar, selecione um campo vazio e diga “Digite” e o texto. Diga “Pare” para interromper.")
                    .setPositiveButton("Entendi",null).show()
            }}.setNegativeButton("Fechar", null).show()
    }
    private fun parseExample() {
        val box = body()
        val input = EditText(host).apply {
            hint="Envie um oi pra Ana"
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val result = note("Só interpreta. Nada será digitado em outro app ou enviado.")
        box.addView(input)
        box.addView(Button(host).apply {
            text="Interpretar"
            setOnClickListener {
                val order=VoiceOrder.parse(input.text.toString())
                result.text = if(order==null) "Não identifiquei um comando local." else buildString {
                    append(order.summary())
                    if(order.app.isNotBlank()) append("\nApp • "+VoiceOrder.appName(order.app))
                    if(order.who.isNotBlank()) append("\nPara • "+order.who)
                    if(order.text.isNotBlank()) append("\nConteúdo • "+order.text)
                }
            }
        })
        box.addView(result)
        AlertDialog.Builder(host).setTitle("Conferir interpretação").setView(box)
            .setPositiveButton("Fechar",null).show()
    }
    private fun apps() {
        Thread {
            val rows=PhoneDirectory.installed(host).entries.filter { PhoneDirectory.selectable(it.key,it.value) }
                .sortedBy { it.value.lowercase() }
            host.runOnUiThread {
                if(host.isFinishing || host.isDestroyed) return@runOnUiThread
                val allowed=PhoneDirectory.selected(host)
                val checked=BooleanArray(rows.size) { allowed.contains(rows[it].key) }
                val names=rows.map { it.value }.toTypedArray()
                AlertDialog.Builder(host).setTitle("Permitir navegação e digitação")
                    .setMultiChoiceItems(names,checked){_,idx,on->checked[idx]=on}
                    .setPositiveButton("Salvar"){_,_->
                        PhoneDirectory.setSelected(host,rows.indices.filter { checked[it] }.map { rows[it].key }.toSet())
                        tell("Seleção salva neste celular.")
                    }.setNegativeButton("Cancelar",null).show()
            }
        }.start()
    }
    private fun favorite(name: String, phone: String) {
        val box=body()
        val title=EditText(host).apply { hint="Nome igual ao título da conversa";setText(name) }
        val number=EditText(host).apply {
            hint="Número com código do país e DDD"
            inputType=InputType.TYPE_CLASS_PHONE
            setText(PhoneNumberUtils.formatNumberToE164(phone, "BR") ?: phone)
        }
        box.addView(note("Confira o nome e o número. O vínculo fica no celular e permite abrir a conversa sem depender da lupa. Salvar de novo substitui o vínculo deste nome."))
        box.addView(title)
        box.addView(number)
        AlertDialog.Builder(host).setTitle("Contato do WhatsApp").setView(box)
            .setPositiveButton("Salvar"){_,_->
                val ok=PhoneDirectory.saveFavorite(host,title.text.toString(),number.text.toString())
                tell(if(ok) "Vínculo salvo." else "Confira o nome e o número internacional.")
            }.setNegativeButton("Cancelar",null).show()
    }
    private fun testScreen() {
        val service=ClariceWatchService.instance
        if(!ClariceWatchService.optedIn(host)||service==null){
            tell("Ative o controle local e confira a acessibilidade primeiro.")
            return
        }
        val dialog=Dialog(host)
        val visible=AtomicBoolean(true)
        val content=body()
        val status=note("Aguarde a Clarice digitar, tocar e rolar. Nada será enviado.")
        val edit=EditText(host).apply {
            id=R.id.voice_probe_input
            hint="Teste de digitação"
            showSoftInputOnFocus=false
            isSaveEnabled=false
        }
        var touched=false
        val click=Button(host).apply {
            id=R.id.voice_probe_click
            text="Aguardando toque"
            isFocusableInTouchMode=false
            setOnClickListener { touched=true;text="Toque recebido" }
        }
        val scroll=ScrollView(host).apply {
            id=R.id.voice_probe_scroll
            addView(note((1..12).joinToString("\n") { "Linha de teste "+it }))
        }
        content.addView(note("Teste do controle local").apply { textSize=20f })
        content.addView(status)
        content.addView(edit)
        content.addView(click)
        content.addView(scroll,ViewGroup.LayoutParams.MATCH_PARENT,dp(104))
        content.addView(Button(host).apply { text="Fechar";setOnClickListener { dialog.dismiss() } })
        dialog.setContentView(content)
        dialog.setOnDismissListener { visible.set(false) }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        dialog.show()
        dialog.window?.setLayout((host.resources.displayMetrics.widthPixels*.9f).toInt(),ViewGroup.LayoutParams.WRAP_CONTENT)
        service.testVisibleControls({visible.get()}) { problem ->
            val typed=edit.text.toString()=="Boa tarde, tudo bem?"
            val rolled=scroll.scrollY>0
            fun ok(value:Boolean)=if(value) "OK" else "falhou"
            status.text="Digitação • "+ok(typed)+"\nToque • "+ok(touched)+"\nRolagem • "+ok(rolled)+
                if(typed && touched && rolled) "\nTeste local concluído." else "\n"+problem
        }
    }
}
