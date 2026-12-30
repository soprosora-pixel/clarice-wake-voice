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

    VoiceOrder recipient(String name){return new VoiceOrder(op,app,name,text,index,directSend,destructive,next);}
    VoiceOrder withText(String newText){return new VoiceOrder(op,app,who,newText,index,directSend,destructive,next);}
    VoiceOrder withNext(VoiceOrder nextStep){return new VoiceOrder(op,app,who,text,index,directSend,destructive,nextStep);}
    static VoiceOrder forApp(VoiceOrder o,String app){return new VoiceOrder(o.op,app,o.who,o.text,o.index,o.directSend,o.destructive,o.next);}
    static VoiceOrder draft(String app,String who,String text){return new VoiceOrder(Op.SEND,app,who,text,0,true,false,null);}
    static VoiceOrder followSend(String app,String who,String text,boolean direct){return new VoiceOrder(Op.SEND,app,who,text,0,direct,false,null);}
    static VoiceOrder writeOnly(String app,String who,String text){return new VoiceOrder(Op.WRITE,app,who,text,0,false,false,null);}
    static VoiceOrder follow(String raw){return new VoiceOrder(Op.FOLLOW,"","",raw.trim(),0,false,false,null);}

    public enum Op {
        OPEN, SEARCH, SUBMIT, CONTACT, WRITE, SEND, CONFIRM, CANCEL, READ, RESULT,
        DOWN, UP, BACK, PAUSE, PLAY, NEXT, PREV, HELP, LAUNCH, TAP, HOME, LIST, INTERNET, FOLLOW,
        PREV_APP, CORRECT, CLEAR_TEXT, DANGEROUS, PLAY_QUERY, ASK_TEXT, ASK_ACTION, FOCUS_MESSAGE, CHECK_APP, POINTER, CHOOSE, CLOSE_APP
    }
    public final Op op;
    public final String app, who, text;
    public final int index;
    public final boolean directSend;
    public final boolean destructive;
    public final VoiceOrder next;

    private VoiceOrder(Op op, String app, String who, String text, int index, boolean directSend, boolean destructive, VoiceOrder next) {
        this.op = op;
        this.app = app;
        this.who = who;
        this.text = text;
        this.index = index;
        this.directSend = directSend;
        this.destructive = destructive;
        this.next = next;
    }
    private static VoiceOrder simple(Op op) { return new VoiceOrder(op,"","","",0,false,false,null); }

    static final String YOU = "you\\s*tube";
    static final String ZAP = "(?:uati?\\s*zap[ei]?|uats(?:ap|ape)?|whats?\\s*app?|wats?\\s*app?|whats|zap(?:\\s*zap)?)";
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
    private static final Pattern RESULT = Pattern.compile("^(?:abr[ae]|abrir|toca|toque|selecion[ae]|selecionar|clica|clique|reproduz[ae]?|coloc[ae]|coloque|d[aáêe] (?:o )?play|escolh[ae]|p[oõ]e|ponha|bota|bote)"
            +"\\s+(?:(?:em|o|no|na|a)\\s+)?(?:(?:v[ií]deo|resultado|item|m[uú]sica|op[cç][aã]o)\\s+)?"
            +"(?:n[uú]mero\\s+)?(primeir[oa]|segund[oa]|terceir[oa]|quart[oa]|quint[oa]|sext[oa]|um|dois|tr[eê]s|quatro|cinco|seis|[1-6])"
            +"(?:[oºª°])?(?:\\s+(?:resultado|item|v[ií]deo|m[uú]sica|op[cç][aã]o))?(?:\\s+(?:do|no)\\s+"+YOU+")?$", FLAGS);
    private static final String OPEN = "(?:abr[ae]|abrir|inici[ae]|iniciar|vai\\s+(?:l[aá]\\s+)?(?:pro|para o|no|na)|entr[ae]\\s+n[oa]|acess[ae]|acessar)\\s+(?:(?:o|a|meu|minha)\\s+)?(?:(?:aplicativo|app)(?:\\s+(?:de|da|do))?\\s+)?";
    private static final String FILLER_TAIL = "(?:\\s+(?:para\\s+mim|pra\\s+mim|por\\s+favor|agora|a[ií]|logo|r[aá]pido|aqui|por\\s+gentileza))+";
    private static final String NO_SEND_TAIL = "(?:,?\\s*(?:mas\\s+)?(?:n[aã]o\\s+(?:envi[ea]|mand[ea])|sem\\s+(?:enviar|mandar)|deix[ea]\\s+(?:como\\s+)?rascunho|s[oó]\\s+digite(?:\\s+isso)?))";
    private static final Pattern NO_SEND_PATTERN = Pattern.compile(NO_SEND_TAIL + "[.!?\\s]*$", FLAGS);

    private static final Pattern CHAIN = Pattern.compile("^"+OPEN+"("+YOU+"|"+CHAT+")"
            +"[.,:;! ]+(?:(?:e|agora|depois|em seguida|por favor)\\s*,?\\s+){0,3}"
            +"((?:"+SEND+"|"+SEARCH+"|digite|digita|escreva|escreve|clique|clica|clicar|toque|toca|bota|coloca|coloque|reproduza|ponha|põe|apert(?:e|a)|selecion(?:e|a)|abr(?:e|a)|rol(?:e|a)|desc(?:e|a)|sob(?:e|a)|paus(?:e|a)|continu(?:e|a)|d[aá]\\s+play|play|mostr(?:e|a)|list(?:e|a)|apagu(?:e|a)|exclu(?:a|i)|delet(?:e|a)|limp(?:e|a))\\b.*)$",FLAGS);

    private static final Pattern GENERIC_CHAIN = Pattern.compile("^"+OPEN+"([^.,:;!]{2,40}?)"
            +"\\s*(?:,|\\be\\b|\\bdepois\\b|\\bem\\s+seguida\\b|\\bagora\\b)\\s*"
            +"((?:"+SEARCH+"|digite|digita|escreva|escreve|clique|clica|clicar|toque|toca|bota|coloca|coloque|reproduza|ponha|põe|apert(?:e|a)|selecion(?:e|a)|rol(?:e|a)|desc(?:e|a)|sob(?:e|a)|mostr(?:e|a)|apagu(?:e|a)|exclu(?:a|i)|delet(?:e|a)|limp(?:e|a))\\b.*)$",FLAGS);

    private static final Pattern BODY_FIRST = Pattern.compile("^(?:"+SEND+"|d[aeáê])\\s+(?:(?:no|pelo)\\s+"+CHAT+"\\s+)?"
            +"(.+?)\\s+(?:para|pra|pro|ao|à)\\s+(?:(?:o|a)\\s+)?(.+)$",FLAGS);
    private static final Pattern LAUNCH = Pattern.compile("^"+OPEN+"(.{1,90})$",FLAGS);
    private static final Pattern TAP = Pattern.compile("^(?:toque|toca|tocar|clique|clica|clicar|aperte|aperta|selecione|seleciona)"
            +"\\s+(?:(?:em|no|na|o|a)\\s+)?(?:bot[aã]o\\s+)?[\"“]?(.{1,90}?)[\"”]?$",FLAGS);
    private static final Pattern DESTRUCTIVE = Pattern.compile(
            "\\b(?:apag(?:ar|ue|a)\\s+(?:tudo\\b|(?:(?:todas?\\s+as?|todos?\\s+os?|o|a|os|as|meu|minha|meus|minhas|esse|essa)\\s+)*(?:conta|mensagens?|conversas?|fotos?|arquivos?|hist[oó]rico|v[ií]deos?|contatos?|dados|cache))|exclu(?:ir|a|i)|delet(?:ar|e|a)|desinstal(?:ar|e|a)|limp(?:ar|e|a)\\s+(?:(?:o|a|os|as|todo\\s+o|toda\\s+a)\\s+)*(?:hist[oó]rico|tudo|dados|cache)|format(?:ar|e|a)|zer(?:ar|e|a))\\b",
            FLAGS);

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
        if (destructive || op == Op.DANGEROUS) return "Proteção: ação destrutiva exige confirmação manual";
        switch(op){
            case SEND:return who.isEmpty()?"Revisar mensagem":appName(app)+" • destinatário reconhecido";
            case CONTACT:return appName(app)+" • procurar conversa";
            case SEARCH:return "Pesquisa reconhecida";
            case PLAY_QUERY:return "Pesquisar e reproduzir";
            case POINTER:return "Ponteiro por voz";
            case CHOOSE:return "Conferindo opção";
            case CLOSE_APP:return "Voltar ao início";
            case FOCUS_MESSAGE:return "Localizar campo de mensagem";
            case CHECK_APP:return "Conferir aplicativo";
            case ASK_ACTION:case ASK_TEXT:return "Completar pedido";
            case LAUNCH:case OPEN:return next != null ? "Sequência em " + (app.isEmpty() ? text : appName(app)) : "Abertura de aplicativo";
            case WRITE:return "Digitação reconhecida";
            case CONFIRM:return "Conferir autorização de envio";
            case HELP:return "Frase incompleta";
            case TAP:return "Toque por nome";
            case PREV_APP:return "Voltar ao app anterior";
            case CORRECT:return "Corrigir texto";
            case CLEAR_TEXT:return "Limpar campo de texto";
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
    private static String stripFillerTail(String s) {
        return s.replaceFirst("(?iu)" + FILLER_TAIL + "$", "").trim();
    }
    static String chatTarget(String s) {
        String v=key(s);
        if(v.matches(".*\\b"+TG_WORD+"\\b.*"))return TG;
        if(v.matches(".*\\b"+ZAP+"\\b.*"))return WA;
        return "";
    }
    private static boolean hasNoSendTail(String raw) {
        return NO_SEND_PATTERN.matcher(raw.trim()).find();
    }
    private static String stripNoSendTail(String raw) {
        return NO_SEND_PATTERN.matcher(raw.trim()).replaceFirst("").trim();
    }
    // Only repair a clipped first consonant for an unambiguous search affordance.
    // Never "repair" names, messages, destructive actions or spoken confirmations.
    private static final Pattern FIND_BOX = Pattern.compile(
        "^(?:(?:eu )?(?:(?:estou|to) (?:te )?pedindo|pedi|quero)(?: (?:pra|para|que))?(?: voce| voce ir| tu)? )?"
        +"(?:(?:clique|clica|clicar|lica|lique|toque|toca|tocar|aperta|aperte|pressione|abra|abre|abrir|ir|vai) )?"
        +"(?:(?:ai |la )?(?:em|na|no|nesse|nessa|esta|essa|esse|o|a|em cima da) )?"
        +"(?:icone (?:da |de )?|botao (?:da |de )?)?"
        +"(?:lupa(?: (?:e )?(?:da |de |para )?(?:pesquisa|pesquisar|busca|buscar))?|barra (?:da |de )?(?:pesquisa|busca)|campo (?:da |de )?(?:pesquisa|busca))"
        +"(?: (?:no|do) you ?tube)?(?: por favor)?$");
    private static final Pattern YT_WRITE = Pattern.compile(
        "^(?:(?:no|pelo) ("+YOU+")[, ]+)?(?:digit[ae]|digitar|escrev[ae]|escrever)"
        +"(?: (?:no|pelo) ("+YOU+"))?(?: (?:na|no|nessa|nesse) (?:barra|campo|caixa|lupa)(?: (?:de |da )?(?:pesquisa|busca))?)?"
        +"(?: (?:no|do) ("+YOU+"))?(?:[: ,]+(.+))?$", FLAGS);
    private static final Pattern MUSIC = Pattern.compile(
        "^(?:(?:no|pelo) ("+YOU+")[, ]+)?(?:coloca|coloque|bota|bote|p[oõ]e|ponha|toca|toque|reproduz|reproduza|d[aáêe] (?:o )?play (?:em|na|no))"
        +" (?:(?:a|o|uma|um) )?(?:m[uú]sica|v[ií]deo)(?: (?:chamad[ao]|com o nome|de nome))?[, :]+(.+)$", FLAGS);
    static boolean isSearchTarget(String text){
        return labelKey(text).matches("lupa|pesquisa|pesquisar|busca|buscar|search|lupa de pesquisa|lupa de busca|barra de pesquisa");
    }
    static boolean needsLocalHelp(String raw){
        String t=labelKey(raw);
        return t.matches(".*\\b(?:mand[ae]|envi[ae]|mandar|enviar) (?:ai )?"+MSG+"(?: .*)?")
            ||t.matches("(?:(?:agora|por favor|pode) )?(?:clique|clica|clicar|lica|digite|digita|digitar|role|rola|toque|aperte|aperta|pesquise|pesquisa|selecione|manda abrir|da play|de play)(?: .*)?");
    }
    static boolean looksLikeControl(String spoken){
        return labelKey(spoken).matches("(?:(?:agora|entao|por favor|pode|quero que voce) )?(?:abra|abre|abrir|entre|entra|envie|envia|enviar|manda|mande|mandar|procura|procure|busca|busque|pesquise|pesquisa|clica|clique|digita|digite|digitar|toque|toca|responda|responde|escreva|escreve|rola|role|sobe|desce|esquerda|direita|mouse|maus|cursor|ponteiro)(?: .*)?");
    }
    static int ordinal(String spoken) {
        String t=labelKey(spoken).replaceFirst("^(?:(?:pode ser|escolho|quero|escolha|selecione|clica|clique|abra|abre|toca|toque|vai|e) )?(?:(?:na|no|a|o|em) )?(?:(?:opcao|contato|numero|conversa) )?","")
                .replaceFirst(" (?:da lista|opcao|contato|resultado|de cima|pessoa|conversa|da pesquisa)$","");
        String[] words={"","primeir[oa]|um|uma","segund[oa]|dois|duas","terceir[oa]|tres","quart[oa]|quatro","quint[oa]|cinco","sext[oa]|seis","setim[oa]|sete","oitav[oa]|oito","non[oa]|nove"};
        for(int n=1;n<words.length;n++)if(t.matches(words[n]+"|"+n))return n;
        return 0;
    }
    static boolean contactMatch(String candidate,String query){
        String c=contactKey(candidate),q=contactKey(query);
        return !q.isEmpty()&&(c.equals(q)||c.startsWith(q+" "));
    }
    static VoiceOrder pointer(String cmd){return new VoiceOrder(Op.POINTER,"","",cmd,0,false,false,null);}
    static VoiceOrder choice(int n){return new VoiceOrder(Op.CHOOSE,"","","",n,false,false,null);}
    static VoiceOrder clarification(){return simple(Op.ASK_ACTION);}
    // A status question must never launch the app it mentions.
    static boolean navigationQuestion(String raw) {
        String t=labelKey(raw);
        return t.matches("(?:por que|porque|pra que|como assim|voce|ce|tu) .*(?:abriu|abriste|mudou|trocou|foi|saiu|entrou|voltou|abrindo|mudando|trocando) .+")
            && t.matches(".*\\b(?:"+CHAT+"|"+YOU+"|termux|aplicativo|app|tela|janela)\\b.*");
    }
    static boolean launchReceipt(String raw) {
        return labelKey(raw).matches("(?:(?:clarice agente|clarice) )?(?:aberto app|abrindo|abri|aplicativo aberto|app aberto)(?: .*)?");
    }
    private static final Pattern REQUEST = Pattern.compile("^(?:(?:eu )?(?:preciso|quero|gostaria) que (?:voc[eê]|tu) |(?:voc[eê] )?(?:pode|poderia) )(?=(?:envi[aeo]|mand[ae]|abr[ae]|clic[a]|clique|digite|pesquise|toque|leia|enviar|mandar|abrir)\\b)",FLAGS);
    private static final Pattern REPEAT = Pattern.compile("^("+SEND+" "+MSG+" "+TO+"[^.,!?]{1,90}?) (?:no|pelo) ("+CHAT+")[.!?, ]+"+OPEN+"("+CHAT+") e ("+SEND+" "+MSG+" "+TO+"[^.,!?]{1,90})$",FLAGS);
    static VoiceOrder parse(String input) {
        String raw = Normalizer.normalize(input,Normalizer.Form.NFC).trim().replaceAll("\\s+"," ");
        if (raw.length()>1600) return null;
        Matcher request=REQUEST.matcher(raw);
        if(request.find())raw=request.replaceFirst("").replaceFirst("(?iu)^envio (?=(?:uma |a )?mensagem )","envie ");
        raw=raw.replaceFirst("(?iu)^(?:(?:oi[, ]+)?clarice|agora|então|por favor|pode|quero que você|aí)[,!.?: ]+","")
               .replaceFirst("(?iu)^(?:agora|por favor|pode)[,!: ]+","");
        String s=raw.replaceFirst("[.!?]+$","").replaceFirst("(?iu),?\\s+por favor$","");
        String k=key(s);
        if(k.matches("pare|para|parar|cancela|cancelar|cancele|deixa pra la|deixa para la|nao envie|nao envia|nao mande|nao manda|cancela o envio|esquece|esquece isso")) return simple(Op.CANCEL);
        if(k.equals("confirmo o envio") && key(input).replaceFirst("[.!?]+$","").matches("(?:(?:oi )?clarice[, ]+)?confirmo o envio")) return simple(Op.CONFIRM);
        String label=labelKey(s);
        String cmd=VoicePointer.command(s,false);
        if(!cmd.isEmpty())return pointer(cmd);
        if(label.matches("(?:fechar|fecha|feche|sair|saia|sai) (?:(?:d[oae]|o|esse|este) )?(?:app|aplicativo|programa|"+CHAT+"|"+YOU+")"))
            return new VoiceOrder(Op.CLOSE_APP,label.matches(".*\\b"+YOU+"$")?YT:chatTarget(label),"","",0,false,false,null);
        int rank=ordinal(label);
        if(rank>0&&label.matches("(?:(?:a|o|na|no|e|quero|escolho|pode ser|opcao|numero) .+|(?:primeir|segund|terceir|quart|quint|sext|setim|oitav|non)[oa])"))
            return choice(rank);
        if(navigationQuestion(s))return simple(Op.CHECK_APP);
        if(label.matches("(?:(?:voce|ce|tu) )?(?:(?:esta|ta) (?:vendo|enxergando)|(?:consegue )?(?:ver|enxergar|ler)|ve|enxerga|leia|le) (?:a |essa |minha |a minha )?tela(?: (?:do|no) (?:meu )?(?:celular|telefone|aparelho))?(?: clarice)?"))
            return simple(Op.READ);
        if(label.matches("(?:clique|clica|toque|toca|aperte|aperta|selecione|foca|foque) (?:ai )?(?:na|no|nessa|nesse|em|a|o) (?:aba|barra|caixa|campo) (?:de |da |das )?(?:mensage(?:m|ns)|texto)(?: abaixo| embaixo| ai embaixo| aqui embaixo| aqui| ai)?"))
            return simple(Op.FOCUS_MESSAGE);
        if(label.matches("(?:volta|volte|retorne|retorna) (?:pro|para o|pra o|ao) (?:"+CHAT+"|"+YOU+")(?: clarice)?(?: por favor| agora| ai| pelo amor de deus)?"))
            return new VoiceOrder(Op.OPEN,label.matches(".*\\b"+YOU+"\\b.*")?YT:chatTarget(label),"","",0,false,false,null);
        Matcher repeated=REPEAT.matcher(s.replaceFirst("(?iu) e envio (?=(?:uma |a )?mensagem )"," e envie "));
        if(repeated.matches()){
            VoiceOrder one=parse(repeated.group(1)), two=parse(repeated.group(4));
            String pkg=chatTarget(repeated.group(2));
            if(one==null||two==null||one.op!=Op.CONTACT||two.op!=Op.CONTACT
                    ||!pkg.equals(chatTarget(repeated.group(3)))||!sameContact(one.who,two.who))return simple(Op.HELP);
            return new VoiceOrder(Op.CONTACT,pkg,one.who,"",0,false,false,null);
        }
        // Deictic targets are valid only inside an already verified conversation.
        Matcher here=Pattern.compile("^"+SEND+" (?:a[ií] )?"+MSG+"[.,: ]+(?:diga|dizendo|falando) (.{1,240}?) (?:pra|para) (?:essa|esta) pessoa(?: aqui)?$",FLAGS).matcher(s);
        if(here.matches())return new VoiceOrder(Op.SEND,"","",here.group(1).trim(),0,false,false,null);
        if(label.matches("(?:"+SEND+") (?:ai )?(?:"+MSG+" )?(?:(?:no|pelo) "+CHAT+" )?(?:para|pra|pro|a|ao) (?:qualquer pessoa|qualquer um|alguem|qualquer contato)(?: .*)?"))return simple(Op.HELP);
        if(label.matches("(?:da|de|aperta|aperte|clica|clique|toca|toque) (?:um |no |o )?play(?: ai| agora)?"))
            return simple(Op.PLAY);
        if(label.matches("(?:clica|clique|lica|toque|toca|abre|abra|aperte|aperta) (?:na |no |nessa |nesse |em )?(?:icone|botao) (?:de |da )?(?:pesquisa|pesquisar|busca|buscar)"))
            return new VoiceOrder(Op.TAP,"","","lupa",0,false,false,null);
        Matcher tapThenType=Pattern.compile("^(.{1,86}?)\\s+e\\s+((?:digit[ae]|escrev[ae]|pesquis[ae]|busc[ae]|busque) .+)$",FLAGS).matcher(s);
        if(tapThenType.matches() && FIND_BOX.matcher(labelKey(tapThenType.group(1))).matches()){
            VoiceOrder tail=parse(tapThenType.group(2));
            if(tail!=null&&tail.next==null&&(tail.op==Op.WRITE||tail.op==Op.SEARCH)&&tail.app.isEmpty())
                return new VoiceOrder(Op.TAP,"","","lupa",0,false,false,tail);
        }
        if(FIND_BOX.matcher(label).matches())
            return new VoiceOrder(Op.TAP,label.matches(".* (?:do|no) you ?tube$")?YT:"","","lupa",0,false,false,null);
        if(label.matches("(?:clicar|clique|clica|toca|toque|aperta|aperte|abre|abra) (?:na |no |em |o |a |botao )?(?:busca|pesquisa|pesquisar|buscar)"))
            return new VoiceOrder(Op.TAP,"","","lupa",0,false,false,null);
        if(label.matches("(?:(?:da|de|aperta|aperte|clica|clique|toque|toca|pressione|coloca|coloque) )?(?:(?:o|no|em) )?(?:botao de )?play(?: (?:no |o )?(?:video|musica))?|reproduzir|reproduza o video|toca o video"))
            return simple(Op.PLAY);
        if(k.matches(SEARCH+"|confirmar pesquisa|confirma a pesquisa|confirme a pesquisa|pesquisar agora")) return simple(Op.SUBMIT);

        if(DESTRUCTIVE.matcher(s).find()) {
            return new VoiceOrder(Op.DANGEROUS, "", "", raw, 0, false, true, null);
        }

        raw=raw.replaceFirst("(?iu)^(?:"+OPEN+")("+CHAT+"|"+YOU+") do meu celular\\b","abra $1");
        raw=raw.replaceFirst("(?iu)^("+SEND+") a[ií] (?="+MSG+"\\b)","$1 ");
        // Normalize only the instruction. Preserve the dictated text after the recipient.
        raw=raw.replaceFirst("(?iu)^(?:faz o seguinte[, ]+|(?:eu )?(?:quero|preciso|gostaria de|vou) )(?=(?:mandar|enviar) )","")
               .replaceFirst("(?iu)^(?:manda|mande|envia|envie) (?:pra mim |para mim |a[ií] )(?=(?:uma |a )?mensagem )","mande ")
               .replaceFirst("(?iu)^(?:fala|fale|conversa|converse|quero falar|quero conversar) com (?:a |o )?","abra a conversa com ")
               .replaceFirst("(?iu)^(?:abr[ae]|entr[ae]|procura|procure|busca|busque|pesquis[ae]) (?:na |a |o |no )?(?:conversa|chat|contato) (?:d[oae]|com|para) (?:o |a )?","abra a conversa com ")
               .replaceFirst("(?iu)^(?:procure|procura|pesquise|pesquisa|busque|busca) (?:pelo |o |a )?(?:contato |nome )(?:(?:d[oa]|de) )?","abra a conversa com ")
               .replaceFirst("(?iu)^("+SEND+" (?:uma |a )?mensagem) (?:p(?:ra|ara) mim )?(?:l[aá] |a[ií] )?(?:pro|pra|para o|para a|para) (?:meu amigo |minha amiga |o contato |a pessoa )?", "$1 para ");
        if(raw.matches("(?iu)^(?:"+SEND+" (?:uma |a )?mensagem|abra a conversa) .+") &&
                !raw.matches("(?iu).*\\b(?:dizendo|falando|escrevendo|com o texto|que)\\b.*"))
            raw=raw.replaceFirst("(?iu)(?:,? (?:por favor|pra mim|para mim|agora|a[ií]))[.!?]*$","");
        s=raw.replaceFirst("[.!?]+$","").trim();
        k=key(s);
        Matcher before=Pattern.compile("^(?:no|pelo) ("+CHAT+")[, ]+("+SEND+" .+)$",FLAGS).matcher(raw);
        if(before.matches())raw="abra "+before.group(1)+" e "+before.group(2);
        Matcher browser=Pattern.compile("^"+OPEN+"(?:navegador|chrome|google)[, ]+(?:e )?"+SEARCH+" (?:no google |na internet )?(?:por )?(.+)$",FLAGS).matcher(raw);
        if(browser.matches())return new VoiceOrder(Op.INTERNET,"","",browser.group(1),0,false,false,null);

        Matcher combined = CHAIN.matcher(raw);
        if(combined.matches()){
            String part=combined.group(2);
            VoiceOrder next=parse(part);
            String target=key(combined.group(1)).matches(YOU)?YT:chatTarget(combined.group(1));
            if(next==null||(!next.app.isEmpty()&&!next.app.equals(target)))return simple(Op.HELP);
            if(next.destructive) return new VoiceOrder(Op.DANGEROUS, target, "", raw, 0, false, true, null);
            if(next.next == null && (next.op==Op.SEARCH || (next.op==Op.WRITE && next.who.isEmpty()) || (chat(target)&&next.op==Op.SEND&&!next.who.isEmpty())))
                return new VoiceOrder(next.op,target,next.who,next.text,0,next.directSend,false,null);
            return new VoiceOrder(Op.OPEN, target, "", "", 0, false, false, forApp(next, target));
        }

        Matcher gChain = GENERIC_CHAIN.matcher(raw);
        if (gChain.matches()) {
            String appLabel = stripFillerTail(gChain.group(1).trim());
            String tail = gChain.group(2).trim();
            VoiceOrder tailOrder = parse(tail);
            if (tailOrder != null) {
                if (tailOrder.destructive) return new VoiceOrder(Op.DANGEROUS, "", "", raw, 0, false, true, null);
                if (key(appLabel).matches("(?:o\\s+|a\\s+)?(?:navegador|chrome|google)") && tailOrder.op == Op.SEARCH) {
                    return new VoiceOrder(Op.INTERNET, "", "", tailOrder.text, 0, false, false, null);
                }
                return new VoiceOrder(Op.LAUNCH, "", "", appLabel, 0, false, false, tailOrder);
            }
        }

        String openStripped = stripFillerTail(s);
        String kOpen = key(openStripped);
        if(kOpen.matches(OPEN+TG_WORD))return new VoiceOrder(Op.OPEN,TG,"","",0,false,false,null);
        if(kOpen.matches(OPEN+ZAP+" (?:business|comercial)"))return new VoiceOrder(Op.OPEN,WB,"","",0,false,false,null);
        if(kOpen.matches(OPEN+"(?:meu )?"+ZAP))return new VoiceOrder(Op.OPEN,WA,"","",0,false,false,null);
        if(kOpen.matches(OPEN+YOU))return new VoiceOrder(Op.OPEN,YT,"","",0,false,false,null);

        Matcher web=Pattern.compile("^(?:(?:na internet|no google|na web)[, ]+"+SEARCH+"|"+SEARCH+" (?:na internet|no google|na web))[, :]+(?:por )?(.+)$",FLAGS).matcher(s);
        if(web.matches())return new VoiceOrder(Op.INTERNET,"","",web.group(1),0,false,false,null);
        web=Pattern.compile("^"+SEARCH+" (?:por )?(.+) (?:na internet|no google|na web)$",FLAGS).matcher(s);
        if(web.matches())return new VoiceOrder(Op.INTERNET,"","",web.group(1),0,false,false,null);

        if (k.matches("(?:so\\s+)?(?:digite|escreva)\\s+(?:esse\\s+)?texto\\s*[:,]?.*") && hasNoSendTail(s)) {
            String bodyOnly = stripNoSendTail(s).replaceFirst("(?iu)^(?:s[oó]\\s+)?(?:digite|escreva)\\s+(?:esse\\s+texto\\s*[:,]?\\s*)?", "").trim();
            return writeOnly("", "", bodyOnly);
        }

        Matcher writing=YT_WRITE.matcher(raw);
        if(writing.matches()){
            String body=writing.group(4);
            boolean yt=writing.group(1)!=null||writing.group(2)!=null||writing.group(3)!=null;
            boolean box=k.matches(".* (?:na|no|nessa|nesse) (?:barra|campo|caixa|lupa)\\b.*");
            if(yt||box||body==null){
                if(body==null||labelKey(body).isEmpty())
                    return new VoiceOrder(Op.ASK_TEXT,yt?YT:"","","",0,false,false,null);
                if(!yt && body.matches("(?iu).*\\s+no "+YOU+"[.!?]*$")){
                    yt=true;
                    body=body.replaceFirst("(?iu)\\s+no "+YOU+"[.!?]*$","").trim();
                }
                return writeOnly(yt?YT:"","",stripNoSendTail(body.trim()));
            }
        }
        Matcher chatText=Pattern.compile("^(?:(?:no|pelo) ("+CHAT+")[, :]+(?:digit[ae]|escrev[ae]|diga|digitar)|(?:digit[ae]|escrev[ae]|diga|digitar) (?:no|pelo) ("+CHAT+"))[, :]+(?:a mensagem[, :]+)?(.+)$",FLAGS).matcher(raw);
        if(chatText.matches()){
            String pkg=chatTarget(chatText.group(1)==null?chatText.group(2):chatText.group(1));
            String rawBody=chatText.group(3).replaceFirst("(?iu)^tipo[, ]+","");
            boolean explicitNoSend = hasNoSendTail(rawBody);
            String body = stripNoSendTail(rawBody).replaceFirst("[.!?]+$","").trim();
            if (rawBody.trim().endsWith("?") && !explicitNoSend) body = rawBody.trim();
            if(key(body).matches("(?:pra|pro|para|ao) .*")){
                VoiceOrder msg=parse("envie "+body);
                if(msg==null||msg.op!=Op.SEND)return simple(Op.HELP);
                return explicitNoSend ? writeOnly(pkg, msg.who, msg.text) : forApp(msg,pkg);
            }
            if (explicitNoSend) return writeOnly(pkg, "", body);
            return new VoiceOrder(Op.SEND, pkg, "", body, 0, false, false, null);
        }

        if(k.matches("(?:o )?que (?:voce |ce |tu )?(?:ve|esta vendo|ta vendo|enxerga|aparece)(?: (?:na|nessa|na minha) tela)?|o que aparece na minha tela|qual (?:aplicativo|app) (?:esta|ta) aberto|descrev[ae] (?:a tela|o que voce esta vendo|o que esta na tela)|o que tem na tela|ler a tela")) return simple(Op.READ);
        if(k.matches("(?:volt(?:e|a|ar)|ir)\\s+(?:para|pro)\\s+(?:o\\s+)?(?:aplicativo|app)\\s+anterior")) return simple(Op.PREV_APP);
        if(k.matches("(?:(?:va|vai|ir|volte|volta|voltar) (?:pra |para a |a )?)?(?:tela inicial|inicio do celular|home)"))return simple(Op.HOME);
        if(k.matches("(?:mostre|mostra|liste|listar|quais sao)(?: os)? (?:botoes|controles|nomes dos botoes)(?: da tela| visiveis)?"))return simple(Op.LIST);
        if(k.matches("(?:volta|volte|voltar)(?: (?:uma tela|pra tras|para tras))?")) return simple(Op.BACK);
        if(k.matches("(?:(?:role|rola|rolar|desce|desca|deslize)(?: a (?:tela|pagina|lista))?(?: (?:para |pra )?baixo)?|proxima pagina)")) return simple(Op.DOWN);
        if(k.matches("(?:sobe|suba|subir)(?: a (?:tela|pagina|lista))?|(?:role|rola|rolar|deslize)(?: a (?:tela|pagina|lista))? (?:para |pra )?cima")) return simple(Op.UP);
        if(k.matches("(?:pausa|pause|pausar)(?: (?:o video|a musica|a reproducao))?")) return simple(Op.PAUSE);
        if(k.matches("(?:continue|continua|retome|retoma|da play|de play|play|despaus[ae])(?: (?:o video|a musica|a reproducao))?")) return simple(Op.PLAY);
        if(k.matches("proximo video|proxima musica")) return simple(Op.NEXT);
        if(k.matches("video anterior|musica anterior")) return simple(Op.PREV);
        if(k.matches("(?:abr[ae]|abrir|inici[ae]|vai (?:pro|para o)|entr[ae] no) (?:o )?(?:"+YOU+"|"+ZAP+")"))
            return new VoiceOrder(Op.OPEN, k.matches(".*"+YOU)?YT:WA,"","",0,false,false,null);

        Matcher m=RESULT.matcher(s.replaceFirst("(?iu)^(?:bota|coloca|p[oõ]e) (?:pra|para) (?:tocar|reproduzir) ","abra "));
        if(m.matches()){
            String n=key(m.group(1));
            String[] nums={"","primeir|um","segund|dois","terceir|tres","quart|quatro","quint|cinco","sext|seis"};
            int i=1; while(i<nums.length&&!n.matches("(?:"+nums[i]+")[oa]?")) i++;
            if(i==nums.length)i=Integer.parseInt(n);
            String targetApp = key(s).matches(".*\\b"+YOU+"\\b.*") ? YT : "";
            return new VoiceOrder(Op.RESULT,targetApp,"","",i,false,false,null);
        }
        Matcher song=MUSIC.matcher(s);
        if(song.matches()){
            String term=song.group(2).trim();
            String cleaned=stripApp(term,YOU);
            String pkg=song.group(1)!=null||!term.equals(cleaned)?YT:"";
            if(!cleaned.isEmpty())
                return new VoiceOrder(Op.PLAY_QUERY,pkg,"",cleaned,0,false,false,null);
        }
        m=TAP.matcher(s);
        if(m.matches())return new VoiceOrder(Op.TAP,"","",m.group(1).trim(),0,false,false,null);

        Matcher quickReply=Pattern.compile("^(?:(?:responde|responda|responder)(?: (?:pra|para) (?:ele|ela))?|(?:fala|fale|diz|diga|manda|mande|envia|envie) (?:pra|para) (?:ele|ela))(?: que| dizendo)?[, :]+(.+)$",FLAGS).matcher(raw);
        if(quickReply.matches())return followSend("","",spokenBody(quickReply.group(1)),false);
        if(k.matches("(?:manda|mande|envia|envie|diga|diz) (?:uma? )?(?:oi|ola|oizinho|bom dia|boa tarde|boa noite|abraco|beijo)"))
            return followSend("","",spokenBody(s.substring(s.indexOf(' ')+1)),false);
        String destination=chatTarget(s);
        m=DIRECT.matcher(raw);
        if(m.matches())return new VoiceOrder(Op.SEND,chatTarget(raw.substring(0,m.start(2))),cleanName(m.group(1)),m.group(2).trim(),0,true,false,null);
        m=CONTACT.matcher(s);
        if(m.matches()){
            if(key(m.group(1)).matches(".*(?:[!?;]|\\. |\\b(?:mand[ae]|envi[ae]|abr[ae]) (?:uma |o )?).*"))return simple(Op.HELP);
            return new VoiceOrder(Op.CONTACT,destination,cleanName(m.group(1)),"",0,false,false,null);
        }
        m=BODY_FIRST.matcher(s);
        if(m.matches() && !key(m.group(1)).matches(MSG) && !key(m.group(1)).matches("(?:no |pelo )?"+CHAT)
                && !key(m.group(1)).matches("(?:para|pra|pro|ao|a) .*")){
            String name=cleanName(m.group(2)), body=spokenBody(m.group(1));
            if(name.isEmpty()||body.isEmpty()||name.length()>100 || name.matches(".*[,;:].*")
                    ||key(name).matches(".*\\b(?:pra|para|pro|dizendo|falando|e depois)\\b.*"))return simple(Op.HELP);
            return new VoiceOrder(Op.SEND,destination,name,body,0,true,false,null);
        }
        if(k.startsWith("diga "))return null;
        if(k.matches("(?:"+SEND+"|pode enviar|pode mandar)(?: "+MSG+")?"))return new VoiceOrder(Op.SEND,"","","",0,true,false,null);
        Matcher sendNoWho=Pattern.compile("^"+SEND+"\\s+(?:"+IN+CHAT+"\\s+)?(?:"+MSG+"\\s+)?(?:dizendo|falando|escrevendo|com o texto|com a mensagem|que|:)\\s*(.+)$",FLAGS).matcher(raw);
        if(sendNoWho.matches()){
            String pkg=chatTarget(raw.substring(0,sendNoWho.start(1)));
            String bodyTxt=sendNoWho.group(1).replaceFirst("(?iu)^que\\s+","").replaceFirst("[.!?]+$","").trim();
            if(!bodyTxt.isEmpty())return new VoiceOrder(Op.SEND,pkg,"",bodyTxt,0,true,false,null);
        }
        if(k.matches(SEND+"\\s+.*"))return simple(Op.HELP);

        if(k.matches("(?:apagu(?:e)|apag(?:ar|a)|limp(?:ar|e|a))\\s+(?:o\\s+)?(?:texto|campo|pesquisa|busca|rascunho)"))
            return simple(Op.CLEAR_TEXT);
        Matcher corr=Pattern.compile("^(?:corrij[ae]|corrigir|troc(?:a|ar|que)|alter(?:a|ar|e))\\s+(?:o\\s+texto\\s+)?(?:para|por)\\s+(.+)$",FLAGS).matcher(s);
        if(corr.matches()) return new VoiceOrder(Op.CORRECT,"","",corr.group(1).trim(),0,false,false,null);

        m=Pattern.compile("^(?:s[oó]\\s+)?(?:digit[ae]|digitar|escrev[ae]|escrever|coloca no campo|preencha o campo|deix[ae]\\s+como\\s+rascunho)(?:\\s+(?:a mensagem|o texto|esse texto))?[, :]+(.+)$",FLAGS).matcher(raw);
        if(m.matches()){
            String typed = stripNoSendTail(m.group(1).trim());
            if(typed.matches("(?iu).+\\s+no "+YOU+"[.!?]*$"))
                return writeOnly(YT,"",typed.replaceFirst("(?iu)\\s+no "+YOU+"[.!?]*$","").trim());
            return writeOnly("", "", typed);
        }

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
            String play=term.replaceFirst("(?iu)\\s+e\\s+(?:d[aáêe] (?:o )?play|reproduza|bota pra tocar)$","").trim();
            if(!term.equals(play)&&(app.isEmpty()||YT.equals(app)))
                return new VoiceOrder(Op.PLAY_QUERY,app,"",play,0,false,false,null);
            return new VoiceOrder(Op.SEARCH,app,"",term.trim(),0,false,false,null);
        }
        m=LAUNCH.matcher(openStripped);
        if(m.matches())return new VoiceOrder(Op.LAUNCH,"","",stripFillerTail(m.group(1).trim()),0,false,false,null);
        return null;
    }
}
