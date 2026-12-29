package com.clarice.wakevoice;

import java.util.Map;
import static com.clarice.wakevoice.VoiceOrder.*;

/** Pure rules for explicit launch requests and visible controls. No stored UI data. */
final class Navigation {
    private Navigation(){}
    static String resolve(Map<String,String> labels,String requested) {
        String match=null;
        for(Map.Entry<String,String> e:labels.entrySet()){
            if(!sameLabel(e.getValue(),requested))continue;
            if(match!=null&&!match.equals(e.getKey()))return "";
            match=e.getKey();
        }
        return match;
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
    static boolean safeTap(String raw) {
        String v=labelKey(raw);
        return v.length()>1 && v.length()<=64 && !protectedLabel(v)
            && !v.matches(".*\\b(?:envi\\w*|mandar|send\\w*|post\\w*|public\\w*|confirm\\w*|finalizar|permit\\w*|autoriza\\w*|aceit\\w*|aprov\\w*|allow|ok|sim|yes|accept|grant|ativar|desativar|instalar|uninstall|compr\\w*|pag\\w*|apagar|remov\\w*|delete|exclu\\w*|limpar|cancelar|cancel|share|compartilh\\w*|encaminhar|ligar|call|chamar|discar|assinar|subscribe|transfer\\w*|doar|buy|pay|order|checkout|salvar|save|submit|concluir|sair|entrar|continuar|continue|executar|run|excluir|bloquear|denunciar|desbloquear|connect|conectar|gravar|record|filmar|capturar|permitir|aceitar|seguir|curtir|like)\\b.*")
            && !v.matches("[0-9 ]+");
    }
    static boolean safeEditor(String hint,String desc,String rid,int inputType) {
        int kind=inputType&0xff;
        if(kind==0x81||kind==0x91||kind==0xe1||kind==0x12)return false;
        return !protectedLabel(hint+" "+desc+" "+rid)
            && !key(rid).matches(".*(?:passw|passcode|password|otp|creditcard|cardnumber|securitycode|passwordfield).*");
    }
    static boolean looksLikeSearch(String rid,String desc,String hint) {
        String a=key(desc+" "+hint);
        return rid.contains("search") || rid.contains("pesquisa") ||
            a.matches("^(?:pesquis|busc|procur|search).*")||
            (a.contains("meta ai")&&(a.contains("pesquis")||a.contains("busc")));
    }
    static boolean magnifier(String rid,String desc){
        return rid.matches("menuitem_search|search|search_button|search_icon|action_search|search_bar|search_box|search_text|search_container|search_bar_container|search_bar_inner_layout|search_bar_text|menu_search|toolbar_search|search_hint|search_view")
            ||key(desc).matches("(pesquisar|pesquisa|buscar|search|procurar)( no youtube| no whatsapp| aqui| on youtube| youtube| in whatsapp)?")
            ||key(desc).matches("(pergunte|perguntar).*meta ai.*(pesquis|busc).*");
    }
    static boolean whatsappTitle(String rid){
        return rid.matches("conversation_contact_name|conversation_title|conversation_header_title|conversation_name|contact_name_title|chat_title|conversation_contact_name_view|conversation_contact_name_text|conversation_toolbar_title|conversation_header_contact_name");
    }
    static boolean whatsappPerson(String rid){
        return rid.matches("contactpicker_row_name|conversations_row_contact_name|contact_name|contact_row_name|search_result_contact_name|conversation_row_contact_name|contact_picker_row_name|contactpicker_row_contact_name|search_row_contact_name|conversation_row_name|row_contact_name|contact_name_text");
    }
    static boolean whatsappComposer(String rid,String hint,String desc){
        return rid.matches("entry|message_input|conversation_entry|text_entry|compose_text|message_entry|input_message|chat_input")
            || key(hint).matches("mensagem|message|digite uma mensagem|type a message") ||
            key(desc).matches("mensagem|message|digite uma mensagem|type a message|campo de mensagem");
    }
}
