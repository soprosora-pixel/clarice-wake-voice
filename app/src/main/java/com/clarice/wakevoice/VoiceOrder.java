package com.clarice.wakevoice;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Interpreta só ordens de voz finalizadas. Não recebe texto de tela ou respostas do modelo. */
public final class VoiceOrder {
    public static final String YT = "com.google.android.youtube", WA = "com.whatsapp";
    public enum Op {
        OPEN, SEARCH, SUBMIT, CONTACT, WRITE, SEND, CONFIRM, CANCEL, READ, RESULT,
        DOWN, UP, BACK, PAUSE, PLAY, NEXT, PREV, HELP
    }
    public final Op op;
    public final String app, who, text;
    public final int index;
    private VoiceOrder(Op op, String app, String who, String text, int index) {
        this.op = op;
        this.app = app;
        this.who = who;
        this.text = text;
        this.index = index;
    }
    private static VoiceOrder simple(Op op) { return new VoiceOrder(op,"","","",0); }
    static final String YOU = "you\\s*tube";
    static final String ZAP = "(?:uats(?:ap|ape)?|whats?\\s*app|whats|zap(?:\\s*zap)?)";
    private static final String IN = "(?:(?:no|pelo|do|para o|pro|na)\\s+)?";
    private static final String SEND = "(?:mand[ae]|envi[ae]|envie|mandar|enviar)";
    private static final String MSG = "(?:(?:um|uma|o|a)\\s+)?(?:mensagem|recado|texto|zap|msg)";
    private static final String TO = "(?:para|pra|pro|ao|à|a)(?:\\s+(?:o|a))?\\s+";
    private static final String SEP = "(?:,?\\s+(?:dizendo|falando|escrevendo|com o texto|com a mensagem|com os dizeres|dois pontos)\\s*[:,]?\\s+|\\s*[:,]\\s*|\\s+(?=que\\s))";
    private static final String SEARCH = "(?:pesquis[ae]|pesquisar|busc[ae]|busque|procure|procura|procurar)";
    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final Pattern DIRECT = Pattern.compile("^"+SEND+"\\s+(?:"+MSG+"\\s+)?(?:"
            +IN+ZAP+"\\s+)?"+TO+"(.+?)"+SEP+"(.+)$",FLAGS);
    private static final Pattern CONTACT = Pattern.compile("^(?:(?:"+SEND+"\\s+(?:"+MSG+"\\s+)?|"
            +"(?:abr[ae]|abrir)\\s+(?:(?:a|o)\\s+)?(?:conversa|chat)\\s+)(?:"
            +IN+ZAP+"\\s+)?(?:"+TO+"|(?:com o|com a|com|do|da|de)\\s+))(.+)$",FLAGS);
    private static final Pattern RESULT = Pattern.compile("^(?:abr[ae]|abrir|toca|toque|selecion[ae]|clica|clique|reproduz[ae]?|coloc[ae]|coloque|d[aá] play)"
            +"\\s+(?:(?:em|o|no|na|a)\\s+)?(?:(?:v[ií]deo|resultado|item|m[uú]sica)\\s+)?"
            +"(?:n[uú]mero\\s+)?(primeir[oa]|segund[oa]|terceir[oa]|quart[oa]|quint[oa]|um|dois|tr[eê]s|quatro|cinco|[1-9])"
            +"(?:[oºª°])?(?:\\s+(?:resultado|item|v[ií]deo|m[uú]sica))?(?:\\s+(?:do|no)\\s+"+YOU+")?$", FLAGS);
    static String key(String v) {
        return Normalizer.normalize(v,Normalizer.Form.NFD).replaceAll("\\p{M}+","")
                .toLowerCase(Locale.ROOT).trim().replaceAll("\\s+"," ");
    }
    private static String stripApp(String v, String app) {
        return v.replaceFirst("(?iu)\\s+(?:no|pelo|do|na)\\s+"+app+"$","").trim();
    }
    private static String cleanName(String s) {
        return stripApp(s.trim(),ZAP).replaceFirst("[.?!]+$","").trim();
    }
    static VoiceOrder parse(String input) {
        String raw = Normalizer.normalize(input,Normalizer.Form.NFC).trim().replaceAll("\\s+"," ");
        if (raw.length()>1600) return null;
        raw=raw.replaceFirst("(?iu)^(?:(?:oi\\s+)?clarice|agora|então|por favor|pode|quero que você|aí)[,!: ]+","")
               .replaceFirst("(?iu)^(?:agora|por favor|pode)[,!: ]+","");
        String s=raw.replaceFirst("[.!?]+$","").replaceFirst("(?iu),?\\s+por favor$","");
        String k=key(s);
        if(k.matches("pare|para|parar|cancela|cancelar|cancele|deixa pra la|deixa para la|nao envie|nao envia|nao mande|nao manda|cancela o envio")) return simple(Op.CANCEL);
        if(k.equals("confirmo o envio") && key(input).replaceFirst("[.!?]+$","").matches("(?:(?:oi )?clarice[, ]+)?confirmo o envio")) return simple(Op.CONFIRM);
        if(k.matches(SEARCH+"|confirmar pesquisa|confirma a pesquisa|confirme a pesquisa|pesquisar agora")) return simple(Op.SUBMIT);
        Matcher combined = Pattern.compile("^(?:abr[ae]|abrir)\\s+(?:o\\s+)?("+YOU+"|"+ZAP+")[, ]+e\\s+(.+)$",FLAGS).matcher(raw);
        if(combined.matches()){
            String part=combined.group(2);
            if(!part.matches("(?iu)^(?:"+SEND+"|"+SEARCH+")\\s+.+"))return null;
            VoiceOrder next=parse(part);
            String target=key(combined.group(1)).matches(YOU)?YT:WA;
            if(next==null||(!next.app.isEmpty()&&!next.app.equals(target)))return null;
            if(next.op==Op.SEARCH||(WA.equals(target)&&!next.who.isEmpty()))
                return new VoiceOrder(next.op,target,next.who,next.text,0);
            return null;
        }
        if(k.matches("(?:o )?que (?:voce |ce |tu )?(?:ve|esta vendo|ta vendo|enxerga)(?: (?:na|nessa|na minha) tela)?|qual (?:aplicativo|app) (?:esta|ta) aberto|descrev[ae] a tela|o que tem na tela|ler a tela")) return simple(Op.READ);
        if(k.matches("(?:volta|volte|voltar)(?: (?:uma tela|pra tras|para tras))?")) return simple(Op.BACK);
        if(k.matches("(?:(?:role|rola|rolar|desce|desca|deslize)(?: a (?:tela|pagina|lista))?(?: (?:para |pra )?baixo)?|proxima pagina)")) return simple(Op.DOWN);
        if(k.matches("(?:sobe|suba|subir)(?: a (?:tela|pagina|lista))?|(?:role|rola|rolar|deslize)(?: a (?:tela|pagina|lista))? (?:para |pra )?cima")) return simple(Op.UP);
        if(k.matches("(?:pausa|pause|pausar)(?: (?:o video|a musica|a reproducao))?")) return simple(Op.PAUSE);
        if(k.matches("(?:continue|continua|retome|retoma|da play|play)(?: (?:o video|a musica|a reproducao))?")) return simple(Op.PLAY);
        if(k.matches("proximo video|proxima musica")) return simple(Op.NEXT);
        if(k.matches("video anterior|musica anterior")) return simple(Op.PREV);
        if(k.matches("(?:abr[ae]|abrir|inici[ae]|vai (?:pro|para o)|entr[ae] no) (?:o )?(?:"+YOU+"|"+ZAP+")"))
            return new VoiceOrder(Op.OPEN, k.matches(".*"+YOU)?YT:WA,"","",0);

        Matcher m=RESULT.matcher(s);
        if(m.matches()){
            String n=key(m.group(1));
            String[] nums={"","primeir|um","segund|dois","terceir|tres","quart|quatro","quint|cinco"};
            int i=1; while(i<nums.length&&!n.matches("(?:"+nums[i]+")[oa]?")) i++;
            if(i==nums.length)i=Integer.parseInt(n);
            return new VoiceOrder(Op.RESULT,YT,"","",i);
        }
        // Nada aqui submete um envio. Uma ordem SEND cria somente um rascunho.
        m=DIRECT.matcher(raw);
        if(m.matches())return new VoiceOrder(Op.SEND,WA,cleanName(m.group(1)),m.group(2).trim(),0);
        m=CONTACT.matcher(s);
        if(m.matches())return new VoiceOrder(Op.CONTACT, WA, cleanName(m.group(1)),"",0);
        if(k.matches("(?:"+SEND+"|pode enviar|pode mandar)(?: "+MSG+")?"))return new VoiceOrder(Op.SEND,WA,"","",0);
        if(k.matches("(?:"+SEND+") "+MSG+".*"))return simple(Op.HELP);
        m=Pattern.compile("^(?:digit[ae]|digitar|escrev[ae]|escrever|coloca no campo|preencha o campo)(?:\\s+(?:a mensagem|o texto))?[, :]+(.+)$",FLAGS).matcher(raw);
        if(m.matches())return new VoiceOrder(Op.WRITE,"","",m.group(1).trim(),0);
        m=Pattern.compile("^(?:no ("+YOU+"|"+ZAP+")[, ]+)?"+SEARCH+"(?:\\s+(?:por|pelo|pela))?[, :]+(.+)$",FLAGS).matcher(s);
        if(m.matches()){
            String term=m.group(2).trim();
            String app=m.group(1)==null?"":key(m.group(1)).matches(YOU)?YT:WA;
            for(String a:new String[]{YOU,ZAP}){
                String rest=stripApp(term,a);
                String trimmed=rest.replaceFirst("(?iu)^(?:no|pelo|na)\\s+"+a+"[, :]+","");
                if(!term.equals(trimmed)){app=a.equals(YOU)?YT:WA;term=trimmed;}
            }
            term=term.replaceFirst("(?iu)^(?:por\\s+)?(?:(?:a|o|uma?|um)\\s+)?(?:m[uú]sica|v[ií]deo)(?:\\s+(?:chamad[oa]|com o nome))?\\s+","");
            return new VoiceOrder(Op.SEARCH,app,"",term.trim(),0);
        }
        return null;
    }
}
