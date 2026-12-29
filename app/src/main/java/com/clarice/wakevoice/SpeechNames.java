package com.clarice.wakevoice;

import java.util.Map;
import static com.clarice.wakevoice.VoiceOrder.*;

/** Only complete, owner-entered pronunciations. Never reparse a correction as an order. */
public final class SpeechNames {
    private SpeechNames(){}
    public static String normalized(String v){
        return key(v).replaceFirst("[.!?]+$","").trim();
    }
    public static boolean valid(String value){
        String v=normalized(value);
        return v.length()>=2 && v.length()<=90 && v.matches("[\\p{L}][\\p{L} .’'-]*")
            && !v.matches(".*\\b(?:sim|nao|confirmo|cancelar|pare|clarice|oi|enviar|confirmar|envio)\\b.*")
            && parse(v)==null;
    }
    public static String resolve(Map<String,?> names,String heard){
        Object v=names.get(normalized(heard));
        return v instanceof String && valid((String)v) ? (String)v : heard;
    }
    public static VoiceOrder apply(Map<String,?> names,VoiceOrder order,boolean expectingName){
        if(order==null)return null;
        if(order.op==Op.FOLLOW && expectingName){
            String spoken=order.text.replaceFirst("(?iu)^(?:pra|para|pro)\\s+(?:(?:o|a)\\s+)?","");
            String name=resolve(names,spoken);
            if(!name.equals(spoken))return follow(name);
        }
        if((order.op==Op.CONTACT||order.op==Op.SEND)&&!order.who.isEmpty()){
            String corrected=resolve(names,order.who);
            if(!corrected.equals(order.who))return order.recipient(corrected);
        }
        return order;
    }
}
