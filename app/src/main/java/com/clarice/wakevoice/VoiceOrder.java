package com.clarice.wakevoice;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Interpreta só ordens de voz finalizadas. Não recebe texto de tela ou respostas do modelo. */
public final class VoiceOrder {
    public static final String YT = "com.google.android.youtube", WA = "com.whatsapp";
    static final String TG="org.telegram.messenger", WB="com.whatsapp.w4b", TW="org.telegram.messenger.web";
    static boolean whatsapp(String pkg){return WA.equals(pkg)||WB.equals(pkg);}
    static boolean telegram(String pkg){return TG.equals(pkg)||TW.equals(pkg);}
    static boolean chat(String pkg){return whatsapp(pkg)||telegram(pkg);}
    static String appName(String pkg){return telegram(pkg)?"Telegram":whatsapp(pkg)?"WhatsApp":YT.equals(pkg)?"YouTube":"aplicativo";}
    VoiceOrder recipient(String name){return new VoiceOrder(op,app,name,text,index);}
    static VoiceOrder forApp(VoiceOrder o,String app){return new VoiceOrder(o.op,app,o.who,o.text,o.index);}
    static VoiceOrder draft(String app,String who,String text){return new VoiceOrder(Op.SEND,app,who,text,0);}
    static VoiceOrder follow(String raw){return new VoiceOrder(Op.FOLLOW,"","",raw.trim(),0);}
    public enum Op {
        OPEN, SEARCH, SUBMIT, CONTACT, WRITE, SEND, CONFIRM, CANCEL, READ, RESULT,
        DOWN, UP, BACK, PAUSE, PLAY, NEXT, PREV, HELP, LAUNCH, TAP, HOME, LIST, INTERNET, FOLLOW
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
    static final String ZAP = "(?:uats(?:ap|ape)?|whats?\\s*app?|wats?\\s*app?|whats|zap(?:\\s*zap)?)";
    static final String TG_WORD="(?:tele\\s*gra[mn]|telegram|telegr[aã])";
    static final String CHAT="(?:"+ZAP+"|"+TG_WORD+")";
    private static final String IN = "(?:(?:no|pelo|do|para o|pro|na)\\s+)?";
    private static final String SEND = "(?:mand[ae]|envi[ae]|mandar|enviar|diga)";
    private static final String MSG = "(?:(?:um|uma|o|a)\\s+)?(?:mensagem|recado|texto|zap|msg)";
    private static final String TO = "(?:para|pra|pro|ao|à|a)(?:\\s+(?:o|a))?\\s+";
    private static final String SEP = "(?:,?\\s+(?:dizendo|falando|escrevendo|com o texto|com a mensagem|a mensagem|o seguinte|com os dizeres|dois pontos)\\s*[:,]?\\s+|\\s*[:,]\\s*|\\s+(?=que\\s))";
    private static final String SEARCH = "(?:pesquis[ae]|pesquisar|busc[ae]|busque|procure|procura|procurar)";
    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final Pattern DIRECT = Pattern.compile("^"+SEND+"\\s+(?:"+MSG+"\\s+)?(?:"
            +IN+CHAT+"\\s+)?"+TO+"(.+?)"+SEP+"(.+)$",FLAGS);
    private static final Pattern CONTACT = Pattern.compile("^(?:(?:"+SEND+"\\s+(?:"+MSG+"\\s+)?|"
            +"(?:abr[ae]|abrir)\\s+(?:(?:a|o)\\s+)?(?:conversa|chat)\\s+)(?:"
            +IN+CHAT+"\\s+)?(?:"+TO+"|(?:com o|com a|com|do|da|de)\\s+))(.+)$",FLAGS);
    private static final Pattern RESULT = Pattern.compile("^(?:abr[ae]|abrir|toca|toque|selecion[ae]|clica|clique|reproduz[ae]?|coloc[ae]|coloque|d[aá] play)"
            +"\\s+(?:(?:em|o|no|na|a)\\s+)?(?:(?:v[ií]deo|resultado|item|m[uú]sica)\\s+)?"
            +"(?:n[uú]mero\\s+)?(primeir[oa]|segund[oa]|terceir[oa]|quart[oa]|quint[oa]|um|dois|tr[eê]s|quatro|cinco|[1-9])"
            +"(?:[oºª°])?(?:\\s+(?:resultado|item|v[ií]deo|m[uú]sica))?(?:\\s+(?:do|no)\\s+"+YOU+")?$", FLAGS);
    private static final String OPEN = "(?:abr[ae]|abrir|inici[ae]|iniciar|vai (?:pro|para o)|entr[ae] n[oa])\\s+(?:(?:o|a|meu|minha)\\s+)?(?:(?:aplicativo|app)\\s+)?";
    private static final Pattern CHAIN = Pattern.compile("^"+OPEN+"("+YOU+"|"+CHAT+")"
            +"[.,:;! ]+(?:(?:e|agora|depois|em seguida|por favor)\\s*,?\\s+){0,3}"
            +"((?:"+SEND+"|"+SEARCH+"|digite|digita|escreva|escreve)\\s+.+)$",FLAGS);
    private static final Pattern BODY_FIRST = Pattern.compile("^(?:"+SEND+"|d[aeáê])\\s+(?:(?:no|pelo)\\s+"+CHAT+"\\s+)?"
            +"(.+?)\\s+(?:para|pra|pro|ao|à)\\s+(?:(?:o|a)\\s+)?(.+)$",FLAGS);
    private static final Pattern LAUNCH = Pattern.compile("^"+OPEN+"(.{1,90})$",FLAGS);
    private static final Pattern TAP = Pattern.compile("^(?:toque|toca|tocar|clique|clica|clicar|aperte|aperta|selecione|seleciona)"
            +"\\s+(?:(?:em|no|na|o|a)\\s+)?(?:bot[aã]o\\s+)?[\"“]?(.{1,90}?)[\"”]?$",FLAGS);
    static String contactKey(String v) {
        return key(v).replaceFirst("\\s+\\((?:voce|you|eu)\\)$","")
                .replaceAll("[-‐‑–.,]+"," ").replaceAll("\\s+"," ").trim();
    }
    static boolean sameContact(String a,String b) {
        String n=contactKey(a);
        return !n.isEmpty() && n.equals(contactKey(b));
    }
    static String labelKey(String v) {
        return key(v).replaceAll("[^\\p{L}\\p{N}]+"," ").trim();
    }
    static boolean sameLabel(String a,String b){
        String x=labelKey(a),y=labelKey(b);
        return !x.isEmpty() && (x.equals(y) || (x.length()>3 && x.replace(" ","").equals(y.replace(" ",""))));
    }
    private static String spokenBody(String phrase) {
        String body=phrase.trim().replaceFirst("(?iu)^(?:(?:uma?|a) )?(?:mensagem|recado|texto)(?: de | dizendo | falando | com o texto |: )","")
                .replaceFirst("^[\"“]","").replaceFirst("[\"”]$","").trim();
        if(key(body).matches("uma? (?:oi+|ola|oizinho|bom dia|boa tarde|boa noite|abraco|beijo|feliz aniversario)"))
            body=body.substring(body.indexOf(' ')+1);
        return body;
    }
    public String summary(){
        switch(op){
            case SEND:return who.isEmpty()?"Revisar mensagem":appName(app)+" • destinatário reconhecido";
            case CONTACT:return appName(app)+" • procurar conversa";
            case SEARCH:return "Pesquisa reconhecida";
            case LAUNCH:case OPEN:return "Abertura de aplicativo";
            case WRITE:return "Digitação reconhecida";
            case CONFIRM:return "Conferir autorização de envio";
            case HELP:return "Frase incompleta";
            case TAP:return "Toque por nome";
            default:return "Navegação por voz";
        }
    }
    static String key(String v) {
        return Normalizer.normalize(v,Normalizer.Form.NFD).replaceAll("\\p{M}+","")
                .toLowerCase(Locale.ROOT).trim().replaceAll("\\s+"," ");
    }
    private static String stripApp(String v, String app) {
        return v.replaceFirst("(?iu)\\s+(?:no|pelo|do|na)\\s+"+app+"$","").trim();
    }
    private static String cleanName(String s) {
        return stripApp(s.trim(),CHAT).replaceFirst("[.?!]+$","").trim();
    }
    static String chatTarget(String s) {
        String v=key(s);
        if(v.matches(".*\\b"+TG_WORD+"\\b.*"))return TG;
        if(v.matches(".*\\b"+ZAP+"\\b.*"))return WA;
        return "";
    }
    static VoiceOrder parse(String input) {
        String raw = Normalizer.normalize(input,Normalizer.Form.NFC).trim().replaceAll("\\s+"," ");
        if (raw.length()>1600) return null;
        raw=raw.replaceFirst("(?iu)^(?:(?:oi[, ]+)?clarice|agora|então|por favor|pode|quero que você|aí)[,!.?: ]+","")
               .replaceFirst("(?iu)^(?:agora|por favor|pode)[,!: ]+","");
        String s=raw.replaceFirst("[.!?]+$","").replaceFirst("(?iu),?\\s+por favor$","");
        String k=key(s);
        if(k.matches("pare|para|parar|cancela|cancelar|cancele|deixa pra la|deixa para la|nao envie|nao envia|nao mande|nao manda|cancela o envio")) return simple(Op.CANCEL);
        if(k.equals("confirmo o envio") && key(input).replaceFirst("[.!?]+$","").matches("(?:(?:oi )?clarice[, ]+)?confirmo o envio")) return simple(Op.CONFIRM);
        if(k.matches(SEARCH+"|confirmar pesquisa|confirma a pesquisa|confirme a pesquisa|pesquisar agora")) return simple(Op.SUBMIT);
        raw=raw.replaceFirst("(?iu)^(?:"+OPEN+")("+CHAT+"|"+YOU+") do meu celular\\b","abra $1");
        Matcher before=Pattern.compile("^(?:no|pelo) ("+CHAT+")[, ]+("+SEND+" .+)$",FLAGS).matcher(raw);
        if(before.matches())raw="abra "+before.group(1)+" e "+before.group(2);
        Matcher browser=Pattern.compile("^"+OPEN+"(?:navegador|chrome|google)[, ]+(?:e )?"+SEARCH+" (?:no google |na internet )?(?:por )?(.+)$",FLAGS).matcher(raw);
        if(browser.matches())return new VoiceOrder(Op.INTERNET,"","",browser.group(1),0);
        Matcher combined = CHAIN.matcher(raw);
        if(combined.matches()){
            String part=combined.group(2);
            VoiceOrder next=parse(part);
            String target=key(combined.group(1)).matches(YOU)?YT:chatTarget(combined.group(1));
            if(next==null||(!next.app.isEmpty()&&!next.app.equals(target)))return simple(Op.HELP);
            if(chat(target)&&next.op==Op.WRITE)return draft(target,"",next.text);
            if(next.op==Op.SEARCH||next.op==Op.WRITE||(chat(target)&&!next.who.isEmpty()))
                return new VoiceOrder(next.op,target,next.who,next.text,0);
            return null;
        }
        if(k.matches(OPEN+TG_WORD))return new VoiceOrder(Op.OPEN,TG,"","",0);
        if(k.matches(OPEN+ZAP+" (?:business|comercial)"))return new VoiceOrder(Op.OPEN,WB,"","",0);
        if(k.matches(OPEN+"(?:meu )?"+ZAP))return new VoiceOrder(Op.OPEN,WA,"","",0);
        if(k.matches(OPEN+YOU))return new VoiceOrder(Op.OPEN,YT,"","",0);
        Matcher web=Pattern.compile("^(?:(?:na internet|no google|na web)[, ]+"+SEARCH+"|"+SEARCH+" (?:na internet|no google|na web))[, :]+(?:por )?(.+)$",FLAGS).matcher(s);
        if(web.matches())return new VoiceOrder(Op.INTERNET,"","",web.group(1),0);
        web=Pattern.compile("^"+SEARCH+" (?:por )?(.+) (?:na internet|no google|na web)$",FLAGS).matcher(s);
        if(web.matches())return new VoiceOrder(Op.INTERNET,"","",web.group(1),0);
        Matcher chatText=Pattern.compile("^(?:(?:no|pelo) ("+CHAT+")[, :]+(?:digit[ae]|escrev[ae]|diga|digitar)|(?:digit[ae]|escrev[ae]|diga|digitar) (?:no|pelo) ("+CHAT+"))[, :]+(?:a mensagem[, :]+)?(.+)$",FLAGS).matcher(raw);
        if(chatText.matches()){
            String pkg=chatTarget(chatText.group(1)==null?chatText.group(2):chatText.group(1));
            String body=chatText.group(3).replaceFirst("(?iu)^tipo[, ]+","");
            if(key(body).matches("(?:pra|pro|para|ao) .*")){
                VoiceOrder msg=parse("envie "+body);
                if(msg==null||msg.op!=Op.SEND)return simple(Op.HELP);
                return forApp(msg,pkg);
            }
            return draft(pkg,"",body);
        }
        if(k.matches("(?:o )?que (?:voce |ce |tu )?(?:ve|esta vendo|ta vendo|enxerga)(?: (?:na|nessa|na minha) tela)?|qual (?:aplicativo|app) (?:esta|ta) aberto|descrev[ae] a tela|o que tem na tela|ler a tela")) return simple(Op.READ);
        if(k.matches("(?:(?:va|vai|ir|volte|volta|voltar) (?:pra |para a |a )?)?(?:tela inicial|inicio do celular|home)"))return simple(Op.HOME);
        if(k.matches("(?:mostre|mostra|liste|listar|quais sao)(?: os)? (?:botoes|controles|nomes dos botoes)(?: da tela| visiveis)?"))return simple(Op.LIST);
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
        m=TAP.matcher(s);
        if(m.matches())return new VoiceOrder(Op.TAP,"","",m.group(1).trim(),0);
        // Nada aqui submete um envio. Uma ordem SEND cria somente um rascunho.
        String destination=chatTarget(s);
        m=DIRECT.matcher(raw);
        if(m.matches())return new VoiceOrder(Op.SEND,chatTarget(raw.substring(0,m.start(2))),cleanName(m.group(1)),m.group(2).trim(),0);
        m=CONTACT.matcher(s);
        if(m.matches())return new VoiceOrder(Op.CONTACT,destination,cleanName(m.group(1)),"",0);
        m=BODY_FIRST.matcher(s);
        if(m.matches() && !key(m.group(1)).matches(MSG) && !key(m.group(1)).matches("(?:no |pelo )?"+CHAT)
                && !key(m.group(1)).matches("(?:para|pra|pro|ao|a) .*")){
            String name=cleanName(m.group(2)), body=spokenBody(m.group(1));
            if(name.isEmpty()||body.isEmpty()||name.length()>100 || name.matches(".*[,;:].*")
                    ||key(name).matches(".*\\b(?:pra|para|pro|dizendo|falando|e depois)\\b.*"))return simple(Op.HELP);
            return new VoiceOrder(Op.SEND,destination,name,body,0);
        }
        if(k.startsWith("diga "))return null;
        if(k.matches("(?:"+SEND+"|pode enviar|pode mandar)(?: "+MSG+")?"))return new VoiceOrder(Op.SEND,"","","",0);
        if(k.matches(SEND+"\\s+.*"))return simple(Op.HELP);
        m=Pattern.compile("^(?:digit[ae]|digitar|escrev[ae]|escrever|coloca no campo|preencha o campo)(?:\\s+(?:a mensagem|o texto))?[, :]+(.+)$",FLAGS).matcher(raw);
        if(m.matches())return new VoiceOrder(Op.WRITE,"","",m.group(1).trim(),0);
        m=Pattern.compile("^(?:no ("+YOU+"|"+CHAT+")[, ]+)?"+SEARCH+"(?:\\s+(?:por|pelo|pela))?[, :]+(.+)$",FLAGS).matcher(s);
        if(m.matches()){
            String term=m.group(2).trim();
            String app=m.group(1)==null?"":key(m.group(1)).matches(YOU)?YT:chatTarget(m.group(1));
            for(String a:new String[]{YOU,ZAP,TG_WORD}){
                String rest=stripApp(term,a);
                String trimmed=rest.replaceFirst("(?iu)^(?:no|pelo|na)\\s+"+a+"[, :]+","");
                if(!term.equals(trimmed)){app=a.equals(YOU)?YT:a.equals(TG_WORD)?TG:WA;term=trimmed;}
            }
            term=term.replaceFirst("(?iu)^(?:por\\s+)?(?:(?:a|o|uma?|um)\\s+)?(?:m[uú]sica|v[ií]deo)(?:\\s+(?:chamad[oa]|com o nome))?\\s+","");
            return new VoiceOrder(Op.SEARCH,app,"",term.trim(),0);
        }
        m=LAUNCH.matcher(s);
        if(m.matches())return new VoiceOrder(Op.LAUNCH,"","",m.group(1).trim(),0);
        return null;
    }
}
