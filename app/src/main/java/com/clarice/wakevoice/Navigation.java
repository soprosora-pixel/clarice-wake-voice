package com.clarice.wakevoice;

import java.util.Map;
import static com.clarice.wakevoice.VoiceOrder.*;

/** Pure rules for explicit launch requests, visible controls and safety guards. No stored UI data. */
final class Navigation {
    private Navigation(){}
    static String resolve(Map<String,String> labels,String requested) {
        String normReq = labelKey(requested);
        if (normReq.isEmpty()) return null;
        String exactMatch = null;
        for(Map.Entry<String,String> e:labels.entrySet()){
            if(!sameLabel(e.getValue(),requested))continue;
            if(exactMatch!=null&&!exactMatch.equals(e.getKey()))return "";
            exactMatch=e.getKey();
        }
        if (exactMatch != null) return exactMatch;
        // Fallback: safe full-word containment only when unambiguous (e.g., "Chrome" -> "Google Chrome")
        if (normReq.length() >= 4) {
            String wordMatch = null;
            for (Map.Entry<String,String> e : labels.entrySet()) {
                String valNorm = labelKey(e.getValue());
                if (valNorm.matches(".*\\b" + java.util.regex.Pattern.quote(normReq) + "\\b.*")) {
                    if (wordMatch != null && !wordMatch.equals(e.getKey())) return "";
                    wordMatch = e.getKey();
                }
            }
            if (wordMatch != null) return wordMatch;
        }
        return null;
    }
    static boolean inScope(VoiceOrder o,String pin,String visible){
        if(pin.isEmpty()||o.op==Op.HOME||o.op==Op.PREV_APP
                ||o.op==Op.CANCEL||o.op==Op.READ||o.op==Op.CHECK_APP)return true;
        if(o.op==Op.OPEN)return pin.equals(o.app);
        if(o.op==Op.CLOSE_APP)return pin.equals(visible)&&(o.app.isEmpty()||pin.equals(o.app));
        if(!pin.equals(visible))return false;
        if(o.op==Op.LAUNCH||o.op==Op.INTERNET)return false;
        return o.app.isEmpty()||pin.equals(o.app);
    }
    static boolean restrictedApp(String pkg,String label){
        String id=key(pkg+" "+label);
        return pkg.equals("android")||pkg.equals("com.clarice.wakevoice")
            ||id.matches(".*(?:settings|configurac|systemui|permissioncontroller|packageinstaller|play store|\\.vending|\\.shell|termux|terminal|keyboard|inputmethod|accessibility|launch(er)?\\b|autofill|keychain|permission|password|senha|authentic|autenticador|vault|security|seguranca|pagament|wallet|carteira|banco|bank|nubank|inter\\.app|itau|santander|bradesco|caixa|mercado ?pago|pix|picpay|paypal|credit|financ|gov\\.br|crypto|bitcoin|\\.pay\\b|dialer|incallui|telecom).*");
    }
    static boolean protectedLabel(String raw){
        String v=labelKey(raw);
        return v.matches(".*\\b(?:senha|pin|password|passcode|otp|token|cvv|cvc|pix|banco|cartao|pagamento|verificacao|verification|login|biometria|autenticar|conta bancaria|codigo de acesso|security code|one time code|numero do cartao|credit card|codigo de seguranca|chave privada|frase de recuperacao)\\b.*");
    }
    static boolean destructiveLabel(String raw){
        String v=labelKey(raw);
        return v.matches(".*\\b(?:apagar|excluir|deletar|delete|desinstalar|uninstall|limpar historico|clear history|remover conta|formatar|zerar|destruir)\\b.*");
    }
    static boolean hasPriceOrOrderCue(String raw){
        String v=key(raw);
        return v.matches(".*(?:r\\$\\s*\\d|\\$\\s*\\d|\\bconfirmar corrida\\b|\\bsolicitar corrida\\b|\\bpedir uber\\b|\\bfinalizar compra\\b|\\bconcluir pedido\\b|\\bpagar agora\\b|\\bforma de pagamento\\b|\\bvalor estimado\\b|\\bpreco\\b).*");
    }
    static boolean safeTap(String raw) {
        String v=labelKey(raw);
        return v.length()>1 && v.length()<=64 && !protectedLabel(v) && !destructiveLabel(v)
            && !v.matches(".*\\b(?:envi\\w*|mandar|send\\w*|post\\w*|public\\w*|confirm\\w*|finalizar|permit\\w*|autoriza\\w*|aceit\\w*|aprov\\w*|allow|ok|sim|yes|accept|grant|ativar|desativar|instalar|uninstall|compr\\w*|pag\\w*|apagar|remov\\w*|delete|exclu\\w*|limpar|cancelar|cancel|share|compartilh\\w*|encaminhar|ligar|call|chamar|discar|assinar|subscribe|transfer\\w*|doar|buy|pay|order|checkout|salvar|save|submit|concluir|sair|entrar|continuar|continue|executar|run|excluir|bloquear|denunciar|desbloquear|connect|conectar|gravar|record|filmar|capturar|permitir|aceitar|seguir|curtir|like)\\b.*")
            && !v.matches("[0-9 ]+");
    }
    static boolean pointerSafe(String label){
        return safeTap(label)&&!hasPriceOrOrderCue(label)
            && !labelKey(label).matches(".*\\b(?:mic|microfone|microphone|videochamada|chamada|ligacao|voice call|telefone|video call|camera|anexar|attach|download|baixar|recording|pagamento|aceitar|banco|permission|purchase|cart|subscribe|dismiss|remove)\\b.*");
    }
    static boolean safeEditor(String hint,String desc,String rid,int inputType) {
        int kind=inputType&0xff;
        if(kind==0x81||kind==0x91||kind==0xe1||kind==0x12)return false;
        return !protectedLabel(hint+" "+desc+" "+rid)
            && !key(rid).matches(".*(?:passw|passcode|password|otp|creditcard|cardnumber|securitycode|passwordfield).*");
    }
    static boolean looksLikeSearch(String rid,String desc,String hint) {
        String a=key(desc+" "+hint);
        return rid.contains("search") || rid.contains("pesquisa") || rid.contains("query") ||
            a.matches("^(?:pesquis|busc|procur|search).*")||
            (a.contains("meta ai")&&(a.contains("pesquis")||a.contains("busc")));
    }
    static boolean magnifier(String rid,String desc){
        String d=labelKey(desc);
        if(d.matches(".*\\b(?:voz|voice|microfone|microphone|limpar|clear|historico|history|cancelar)\\b.*"))return false;
        if(d.matches("(?:botao |icone (?:de |da )?)?(?:pesquisar|pesquisa|busca|buscar|search|lupa)(?: no youtube| youtube| on youtube)?(?: botao)?"))return true;
        return rid.matches("youtube_search_button|search_action|search_button_view|search_button_container|menuitem_search|search|search_button|search_icon|action_search|search_bar|search_box|search_text|search_container|search_bar_container|search_bar_inner_layout|search_bar_text|menu_search|toolbar_search|search_hint|search_view|search_src_text")
            ||key(desc).matches("(pesquisar|pesquisa|buscar|search|procurar)( no youtube| no whatsapp| no telegram| no instagram| aqui| on youtube| youtube| in whatsapp)?")
            ||d.matches("(?:pergunte|perguntar) (?:a |ao )?(?:ia |meta ai )?(?:ou |e )?(?:pesquise|pesquisar|busque|buscar)")
            ||key(desc).matches("(pergunte|perguntar).*meta ai.*(pesquis|busc).*");
    }
    static boolean isAdLabel(String raw){
        String v=key(raw);
        return v.matches("^(?:anuncio|anunciante|patrocinado|sponsored|ad|reproduzir anuncio|abrir anuncio|visitar site do anunciante)\\b.*")
            || v.contains("patrocinado") || v.contains("anuncio ·");
    }
    static boolean isPlayerPlayControl(String rid,String desc){
        String d=key(desc);
        return labelKey(d).matches("(?:reproduzir|reproduzir o? ?video|tocar|play|play video|continuar|retomar)(?: botao)?")
            || (rid.contains("play_pause") && d.contains("reproduzir"));
    }
    static boolean isPlayerPauseControl(String rid,String desc){
        String d=key(desc);
        return labelKey(d).matches("(?:pausar|pausar o? ?video|pause|pause video)(?: botao)?")
            || (rid.contains("play_pause") && d.contains("pausar"));
    }
    static boolean isPlayerNextControl(String rid,String desc){
        String d=key(desc);
        return d.matches("^(?:proximo|proximo video|next|next video)$") || rid.contains("next_button");
    }
    static boolean isPlayerPrevControl(String rid,String desc){
        String d=key(desc);
        return d.matches("^(?:anterior|video anterior|previous|previous video)$") || rid.contains("previous_button");
    }
    static boolean whatsappTitle(String rid){
        return rid.matches("conversation_contact_name|conversation_title|conversation_header_title|conversation_name|contact_name_title|chat_title|conversation_contact_name_view|conversation_contact_name_text|conversation_toolbar_title|conversation_header_contact_name");
    }
    // true = result section, false = snippets/media, null = ordinary label
    static Boolean contactSection(String raw) {
        String label=labelKey(raw);
        if(label.matches("conversas|contatos|pessoas|chats|contacts|people|contatos no whatsapp|contacts on whatsapp|contatos frequentes"))return true;
        if(label.matches("mensagens|messages|grupos|groups|midia|media|links|canais|channels|convidar para o whatsapp|fotos|videos|documentos|imagens|audio|audios|arquivos|comunidades|communities"))return false;
        return null;
    }
    static boolean rowName(String name,String query,String rid,Boolean section,int y,int center,int height,int toolbar){
        if(Boolean.FALSE.equals(section))return false;
        if(!whatsappPerson(rid) && (!Boolean.TRUE.equals(section)||height>toolbar*1.6||y>center+toolbar/12
                ||rid.matches(".*(?:snippet|message|preview|status|subtitle|caption|time).*")))return false;
        return name.length()<=110 && !name.contains("\n")&&!name.contains("\r")
                &&!protectedLabel(name)&&contactMatch(name,query);
    }
    static boolean whatsappPerson(String rid){
        return rid.matches("contactpicker_row_name|conversations_row_contact_name|contact_name|contact_row_name|search_result_contact_name|conversation_row_contact_name|contact_picker_row_name|contactpicker_row_contact_name|search_row_contact_name|conversation_row_name|row_contact_name|contact_name_text|contact_picker_contact_name|search_contact_name|contact_picker_row_contact_name|conversation_row_title|conversations_row_title");
    }
    static boolean whatsappComposer(String rid,String hint,String desc){
        return rid.matches("entry|message_input|conversation_entry|text_entry|compose_text|message_entry|input_message|chat_input|chat_edit_text")
            || key(hint).matches("mensagem|message|digite uma mensagem|type a message|escreva uma mensagem")
            || key(desc).matches("mensagem|message|digite uma mensagem|type a message|campo de mensagem");
    }
}
