package com.clarice.wakevoice;

import static com.clarice.wakevoice.VoiceOrder.*;
import com.clarice.wakevoice.WatchFlow.Screen;

/** Tests of the actual interpreter and controller. The window adapter is a fake, not an Android test. */
public final class WatchTest {
    private static int checks;
    private static void check(boolean ok,String name){
        if(!ok) throw new AssertionError(name);
        checks++;
    }

    private static final class Device implements WatchFlow.Ui {
        WatchFlow flow = new WatchFlow();
        Screen s = new Screen();
        int submissions, sends, writes, selection, launches, scrolls, choices=1, delay;
        boolean wrongHeader, brokenSearch, uncertain, rejectSend, directSendMode, mediaPlaying, cleared, switchedPrev;
        String lastTap = "", sentText = "";
        long clock=100;
        boolean directory,keyboard;
        int rowClicks,backs;
        String[] names={};
        public boolean searchDirectory(){return directory;}
        public boolean selectContact(Screen old,int i,String name){
            if(!s.search||!s.contacts.equals(old.contacts)||!name.equals(s.contacts.get(i)))return false;
            rowClicks++;chat(wrongHeader?"Outra pessoa":name);return true;
        }
        void results(String... items){
            directory=true;names=items;s.app=WA;s.magnifier=true;
        }
        String run(String text) {
            VoiceOrder o=parse(text);
            if(o==null&&flow.needsReply())o=follow(text);
            if(o==null)throw new AssertionError("Unparsed: "+text);
            return flow.run(o,this);
        }
        public boolean isDirectSend(){return directSendMode;}
        public boolean clearField(Screen old){cleared=true;s.draft="";s.query="";return true;}
        public boolean switchPreviousApp(){switchedPrev=true;return true;}
        public String playVerified(Screen old,Op which){
            if(which==Op.PLAY){
                if(mediaPlaying)return "already_playing";
                mediaPlaying=true;return "started";
            }
            if(which==Op.PAUSE){
                if(!mediaPlaying)return "already_paused";
                mediaPlaying=false;return "paused";
            }
            return "ok";
        }
        public String local(VoiceOrder o,Screen old){
            if(o.op==Op.TAP){lastTap=o.text;return "Toque aceito.";}
            return "Controle indisponível.";
        }
        public Screen read(){
            if(delay>0 && --delay==0)s.search=true;
            return s;
        }
        public long now(){return clock;}
        public void waitMs(long ms){clock+=ms;}
        public boolean launch(String app){
            launches++;
            s=new Screen();s.app=app;s.window=1;s.magnifier=true;s.scroll=true;
            return true;
        }
        public boolean openSearch(Screen old){
            if(YT.equals(old.app))lastTap="lupa"; if(!brokenSearch)delay=3;
            return true;
        }
        public boolean type(Screen old,boolean search,String value){
            if(search && !old.search)throw new AssertionError("Missing search field");
            if(!search && !old.composer)throw new AssertionError("Missing message field");
            writes++;
            if(search){
                s.query=value;
                if(directory){
                    s.contacts.clear();
                    for(String item:names)if(contactMatch(item,value))s.contacts.add(item);
                }
            }
            else{s.draft=value;s.send=true;}
            return true;
        }
        public boolean submitSearch(Screen old){
            if(!YT.equals(old.app))throw new AssertionError("Search leaked into another app");
            submissions++;s.search=false;s.results=3;s.searchResults=true;
            return true;
        }
        boolean focusOk=true, changedFocus, visibleRow;
        public boolean focusComposer(Screen old){
            if(changedFocus)chat("Outra conversa");
            return focusOk;
        }
        public int visibleContact(Screen old,String name){
            return visibleRow ? openContact(old,name) : 0;
        }
        public int openContact(Screen old,String name){
            if(directory)return 0;
            if(choices!=1)return choices==0?0:-1;
            chat(wrongHeader?"Different":name);
            return 1;
        }
        void chat(String title){
            String pkg=telegram(s.app)?TG:WA;s=new Screen();s.app=pkg;s.window=12;s.composer=true;s.title=title;
        }
        public boolean sendChecked(Screen old){
            if(rejectSend)return false;
            sends++;sentText=s.draft;
            if(!uncertain){s.draft="";s.send=false;}
            return true;
        }
        public boolean openResult(Screen old,int index){selection=index;s.player=true;return true;}
        public boolean scroll(Screen old,boolean up){scrolls+=up?-1:1;return true;}
        public boolean back(Screen old){
            backs++;
            if(keyboard){keyboard=false;return true;}
            return launch(old.app);
        }
        public boolean play(Screen old,Op op){return true;}
    }

    private static Device prepare(){
        Device d = new Device();
        d.run("Mande uma mensagem para Ana dizendo Chego às oito.");
        check(d.flow.awaiting() && d.sends==0 && d.s.title.equals("Ana") &&
          d.s.draft.equals("Chego às oito."),"Message must be a draft");
        return d;
    }
    private static void noSend(Device d,String name){
        d.run("Confirmo o envio.");
        check(d.sends==0 && !d.flow.awaiting(),name);
    }
    private static void noSendAfterAppChange(Device d){
        d.s.app=TG;
        noSend(d,"recipient in another messenger");
    }
    public static void main(String[] args) {
        check(parse("Oi, tudo bem?")==null,"normal conversation");
        check(parse("sim")==null && parse("pode confirmar")==null && parse("confirmo o envio para outra pessoa")==null,"strict confirmation");
        check(parse("Eu não confirmo o envio")==null,"negation");
        check(parse("Oi Clarice, abra o YouTube.").app.equals(YT),"wake and open");
        check(parse("Clarice, agora pesquisa a música Asa Branca.").text.equals("Asa Branca"),"context search");
        check(parse("Pesquise no YouTube por uma música chamada Sol").text.equals("Sol"),"query cleanup");
        check(parse("Abra o YouTube e pesquise por Recife.").app.equals(YT),"compound");
        check(parse("Abre o WhatsApp e manda uma mensagem pra Ana dizendo Olá").who.equals("Ana"),"compound WhatsApp");
        check(parse("abra a conversa com a Ana").who.equals("Ana"),"contact intent");
        check(parse("Manda mensagem no WhatsApp pra João, dizendo bom dia!").text.equals("bom dia!"),"punctuation");
        check(parse("Envie uma mensagem para Maria Silva no WhatsApp dizendo: Já cheguei").who.equals("Maria Silva"),"multiword name");
        check(parse("toque no segundo vídeo").index==2,"ordinal");
        check(parse("abra o resultado número 3").index==3,"number");
        check(parse("cancele").op==Op.CANCEL && parse("deixa pra lá").op==Op.CANCEL,"cancel");
        check(parse("pausa o vídeo").op==Op.PAUSE && parse("continue").op==Op.PLAY,"media");
        Device d=new Device();
        d.run("Abra o YouTube");
        check(d.run("O que você vê na tela?").contains("YouTube"),"read");
        d.run("agora pesquise a música Sol");
        check(d.s.query.equals("Sol") && d.submissions==1 && d.writes==1 && d.launches==1,"wait then submit once");
        d.run("Abra o segundo resultado");
        check(d.selection==2,"result");
        d.run("Abra o quinto resultado");
        check(d.selection==2,"no invisible result");
        d.run("Role a tela para baixo");check(d.scrolls==1,"scroll down");
        d.run("Rola pra cima");check(d.scrolls==0,"scroll up");
        d.run("Digite Luz");check(d.submissions==1 && d.s.query.equals("Luz"),"type only");
        d.run("pesquise");check(d.submissions==2,"explicit query submission");
        d=new Device();d.brokenSearch=true;
        d.run("Abra o YouTube e busque casas");check(d.writes==0 && d.submissions==0,"missing field");
        d=new Device();d.run("Digite teste");check(d.writes==0,"other app");
        d=new Device();d.run("Abra o WhatsApp");d.run("procure Ana");
        check(d.submissions==0 && d.sends==0 && d.s.query.equals("Ana"),"no send from search");
        d.run("Abra a conversa com Ana");d.run("Digite Olá!");
        check(d.s.draft.equals("Olá!")&&!d.flow.awaiting()&&d.sends==0,"type only in chat");
        noSend(d,"no review yet");
        d.run("pode enviar");check(d.flow.awaiting() && d.sends==0,"explicit review");
        d.run("confirmo o envio");d.run("confirmo o envio");check(d.sends==1,"send once");
        d=prepare();d.run("confirmo o envio");check(d.sends==1 && d.s.draft.isEmpty(),"confirmed");
        d=prepare();d.s.draft+=" x";noSend(d,"draft changed");
        d=prepare();d.s.title="Bia";noSend(d,"different chat");
        d=prepare();d.s.window++;noSend(d,"different window");
        d=prepare();d.s.app=YT;noSend(d,"different app");
        d=prepare();d.clock+=30000;noSend(d,"timeout");
        d=prepare();d.run("cancela");noSend(d,"cancel");
        d=prepare();d.flow.clear();noSend(d,"interruption");
        d=prepare();d.run("o que você vê na tela");noSend(d,"intervening request");
        d=prepare();d.s.send=false;noSend(d,"missing send");
        d=prepare();d.rejectSend=true;noSend(d,"cannot verify button");
        d=prepare();d.uncertain=true;d.run("confirmo o envio");d.run("confirmo o envio");check(d.sends==1,"uncertain result never retried");
        d=new Device();d.chat("Ana");d.s.draft="Existing";
        d.run("mande mensagem pra Ana dizendo outro");check(d.writes==0 && d.s.draft.equals("Existing"),"existing draft");
        noSend(d,"conflicting draft");
        d=new Device();d.choices=2;
        d.run("manda mensagem para Ana dizendo Olá");noSend(d,"ambiguous contact");
        check(d.writes==1,"no message typed for duplicate names");
        d=new Device();d.wrongHeader=true;
        d.run("manda mensagem para Ana dizendo Olá");noSend(d,"wrong header");
        check(d.writes==1,"no message typed for wrong header");
        for(String phrase:new String[]{
             "abrir whatsapp envie um oi pra Ana Silva", "envie um oi pra Ana Silva",
             "Oi, Clarice, abra o WhatsApp. Envie um oi pra Ana Silva", "diga oi pra Ana Silva",
             "abra o WhatsApp e depois mande oi para Ana Silva","No WhatsApp manda um oi pra Ana Silva"}) {
            d=new Device();d.run(phrase);
            check(d.s.title.equals("Ana Silva")&&d.s.draft.equals("oi")&&d.sends==0&&d.flow.awaiting(),phrase);
        }
        d=new Device();d.chat("Ana Silva (você)");
        d.run("envie um oi pra Ana Silva");
        check(d.s.draft.equals("oi")&&d.writes==1,"own contact label");
        noSendAfterAppChange(d);
        d=new Device();d.chat("Ana");
        d.run("Digite no WhatsApp boa tarde tudo bem?");
        check(d.flow.awaiting()&&d.s.draft.equals("boa tarde tudo bem?"),"greeting is a message");
        d.run("Confirmo o envio");check(d.sends==1,"one reviewed send");
        d=new Device();d.run("Envie uma mensagem no WhatsApp para a Ana");
        check(d.flow.needsReply()&&d.sends==0,"ask for message");
        d.run("Boa tarde, tudo bem?");
        check(d.s.draft.equals("Boa tarde, tudo bem?")&&d.flow.awaiting(),"next utterance is dictation");
        d=new Device();d.run("Digite no WhatsApp boa tarde, tudo bem?");
        check(d.flow.needsReply()&&d.writes==0,"ask for contact first");
        d.run("Ana Silva");
        check(d.s.title.equals("Ana Silva")&&d.s.draft.equals("boa tarde, tudo bem?"),"recipient followup");
        d=new Device();d.run("Abra a conversa com Ana");d.s.title="Bia";d.run("Boa tarde!");
        check(d.s.draft.isEmpty()&&!d.flow.awaiting(),"changed target before dictation");
        d=new Device();d.run("Abra a conversa com Ana");d.clock+=31000;d.run("Boa tarde!");
        check(d.s.draft.isEmpty(),"expired dictation");
        d=new Device();d.run("Abra o Telegram e manda um oi pra Ana");
        check(TG.equals(d.s.app)&&d.s.draft.equals("oi")&&d.flow.awaiting(),"telegram");
        d.run("Confirmo o envio");check(d.sends==1,"telegram confirmation");
        d=new Device();d.run("Abrir Telegram");d.run("Mande um oi para Ana");
        check(TG.equals(d.s.app)&&d.s.draft.equals("oi"),"keep current messenger");
        check(parse("Pesquise na internet por paisagens").op==Op.INTERNET,"internet");
        check(parse("Abra o navegador e pesquise no Google por casas").text.equals("casas"),"browser");
        check(parse("Abrir o relógio").op==Op.LAUNCH,"launcher");
        check(parse("toque em adicionar").op==Op.TAP,"tap");
        check(parse("mostre os botões").op==Op.LIST,"list");
        check(parse("volte para a tela inicial").op==Op.HOME,"go home");
        check(parse("boa tarde tudo bem?")==null,"do not hijack a normal greeting");
        check(parse("Envie para Ana a mensagem Boa tarde, tudo bem?").text.equals("Boa tarde, tudo bem?"),"natural body");
        check(parse("Mande uma mensagem para Ana dizendo use o Telegram").app.isEmpty(),"body cannot change app");
        check(!sameContact("Ana","Ana Santos")&&sameContact("Júlio Lima","julio lima"),"exact recipient");
        check(Navigation.safeTap("Cronômetro")&&!Navigation.safeTap("Enviar")&&!Navigation.safeTap("Comprar"),"button filters");
        check(Navigation.whatsappComposer("entry","","")&&Navigation.whatsappTitle("conversation_contact_name"),"real selector rules");
        check(Navigation.whatsappPerson("conversations_row_contact_name"),"chat list");
        check(Navigation.looksLikeSearch("","", "Pergunte à Meta AI ou pesquise"),"search label");
        check(!Navigation.safeEditor("Senha","","",0)&&!Navigation.safeEditor("","","",0x81),"password filter");
        check(Navigation.restrictedApp("com.android.settings","Configurações")&&!Navigation.restrictedApp("com.clock","Relógio"),"sensitive apps");
        java.util.Map<String,String> labels=new java.util.HashMap<>();
        labels.put("app.clock","Relógio");
        check("app.clock".equals(Navigation.resolve(labels,"relogio")),"resolve installed app");
        check(Navigation.resolve(labels,"rel")==null,"no guessed match");
        labels.put("another.clock","Relógio");
        check("".equals(Navigation.resolve(labels,"relógio")),"ambiguous app");
        java.util.Map<String,String> aliases=new java.util.HashMap<>();
        aliases.put("mari lobo","Maria Luísa Lobo");
        check(SpeechNames.valid("Mari Lobo.")&&SpeechNames.valid("Maria Luísa Lobo"),"user-defined spellings");
        check(!SpeechNames.valid("Confirmo o envio")&&!SpeechNames.valid("Cancelar")&&!SpeechNames.valid("Abra o YouTube"),"no command names");
        check(SpeechNames.resolve(aliases,"Mari Lôbo.").equals("Maria Luísa Lobo"),"isolated full name");
        check(SpeechNames.resolve(aliases,"Mari").equals("Mari"),"no fuzzy recipients");
        check(SpeechNames.resolve(aliases,"Mari Lobo Pereira").endsWith("Pereira"),"no partial correction");
        VoiceOrder corrected=SpeechNames.apply(aliases,parse("Mande um oi pra Mari Lobo."),false);
        check(corrected.who.equals("Maria Luísa Lobo") && corrected.text.equals("oi"),"only name");
        d=new Device();
        d.flow.run(corrected,d);
        check(d.sends==0&&d.flow.awaiting()&&d.s.title.equals("Maria Luísa Lobo"),"review after correction");
        d.run("Cancelar");
        check(!d.flow.awaiting()&&d.sends==0,"cancel after correction");
        check(SpeechNames.apply(aliases,parse("Envie para Ana dizendo Mari Lobo"),false).text.equals("Mari Lobo"),"quoted name");
        check(SpeechNames.apply(aliases,follow("Mari Lobo"),false).text.equals("Mari Lobo"),"dictation unchanged");
        check(SpeechNames.apply(aliases,follow("Pra Mari Lobo"),true).text.equals("Maria Luísa Lobo"),"followup recipient");
        check(SpeechNames.apply(aliases,parse("Confirmo o envio"),true).op==Op.CONFIRM,"no change to intent");
        check(SpeechNames.apply(aliases,null,true)==null,"no implicit action");
        VoiceCapture cap=new VoiceCapture();
        VoiceCapture.Clip c=null;
        for(int t=0;t<49;t++){
            byte[] data=new byte[2560];data[0]=(byte)t;
            boolean sound=t<14||t>=22&&t<37;
            c=cap.push(data,sound?800:2,t<24,t<24,t>=24&&t<27,1L);
            if(t<48&&c!=null)throw new AssertionError("truncated at "+t);
        }
        check(c!=null&&c.overlap&&c.local&&!c.tooLong&&c.pcm.length==49*2560,"speech spans playback and 640 ms pause");
        check(c.pcm[0]==0&&c.pcm[36*2560]==36,"first and final syllables");
        for(int t=0;t<27;t++)c=cap.push(new byte[2560],t<12?600:0,false,false,t<3,1);
        check(c!=null&&!c.overlap&&c.pcm.length==27*2560,"onset in cooldown");
        for(int t=0;t<180;t++)c=cap.push(new byte[2560],800,false,false,false,1);
        check(c!=null&&c.tooLong&&c.pcm.length==0,"no partial commands at cutoff");
        for(int t=0;t<35;t++)if(cap.push(new byte[2560],t<20?700:0,false,false,false,1)!=null)throw new AssertionError("trailing action");
        for(int t=0;t<34;t++)c=cap.push(new byte[1280],t<4?300:0,false,false,false,1);
        check(c!=null&&c.pcm.length==34*1280,"short word and partial reads");
        for(int t=0;t<24;t++)c=cap.push(new byte[2560],t<9?500:0,false,false,false,t<9?1:2);
        check(c==null,"old generation");

        // === CWV-R2 REGRESSION SUITE ===
        // Bug 1: "Abre o zap pra mim" + equivalents -> Op.OPEN(WA)
        for(String openWa : new String[]{"Abre o zap pra mim.", "Abre o zap.", "Abre o whats.", "Entra no WhatsApp.", "Vai lá no WhatsApp."}) {
            VoiceOrder wo = parse(openWa);
            check(wo != null && wo.op == Op.OPEN && WA.equals(wo.app), "open WA variant: " + openWa);
        }
        // Bug 2: "Abra o YouTube e clique na lupa" -> Op.OPEN(YT) chained with Op.TAP("lupa")
        VoiceOrder ytLupa = parse("Abra o YouTube e clique na lupa.");
        check(ytLupa != null && ytLupa.op == Op.OPEN && YT.equals(ytLupa.app)
                && ytLupa.next != null && ytLupa.next.op == Op.TAP && "lupa".equalsIgnoreCase(ytLupa.next.text),
                "compound open youtube and tap lupa");
        d = new Device();
        d.flow.run(ytLupa, d);
        check(YT.equals(d.s.app) && "lupa".equalsIgnoreCase(d.lastTap), "executed open youtube + tap lupa");

        // Bug 3: "Digite no WhatsApp boa tarde sem enviar" & no-send variants -> Op.WRITE only, never SEND/awaiting
        VoiceOrder noSend1 = parse("Digite no WhatsApp boa tarde sem enviar.");
        check(noSend1 != null && noSend1.op == Op.WRITE && WA.equals(noSend1.app)
                && "boa tarde".equals(noSend1.text) && !noSend1.directSend, "no-send whatsapp draft");
        d = new Device(); d.directSendMode = true; d.chat("Ana Silva");
        d.flow.run(noSend1, d);
        check("boa tarde".equals(d.s.draft) && !d.flow.awaiting() && d.sends == 0, "typed without sending or review");

        d = new Device(); d.directSendMode = true; d.chat("Ana Silva");
        d.run("Digite boa tarde, tudo bem, mas não envie.");
        check("boa tarde, tudo bem".equals(d.s.draft) && !d.flow.awaiting() && d.sends == 0, "typed 'mas não envie' stripped cleanly");

        // Jarvis Direct mode (1.7): explicit complete send order sends once automatically
        d = new Device(); d.directSendMode = true;
        String sentMsg = d.run("Clarice, abra o WhatsApp e envie um oi para Ana Silva.");
        check(d.sends == 1 && d.s.draft.isEmpty() && !d.flow.awaiting() && sentMsg.contains("Ana Silva"), "jarvis direct send once");

        // Jarvis Direct mode: missing recipient preserves text and asks only "Para quem?"
        d = new Device(); d.directSendMode = true; d.s.app = WA;
        String askWho = d.run("Envie uma mensagem dizendo que chegarei às oito.");
        check("Para quem?".equals(askWho) && d.flow.needsReply() && d.sends == 0, "ask recipient preserving content");
        d.run("Ana Silva");
        check(d.sends == 1 && "chegarei às oito".equals(d.sentText), "direct send after recipient reply");

        // Jarvis Direct mode: uncertain result never retries
        d = new Device(); d.directSendMode = true; d.uncertain = true;
        d.run("Envie um oi para Ana Silva.");
        check(d.sends == 1, "direct send never retries on uncertain");

        // Destructive guard (simple + compound)
        for(String dang : new String[]{"Apagar todas as mensagens agora.", "Abra o WhatsApp e apague tudo.", "Desinstalar o YouTube.", "Limpar histórico."}) {
            VoiceOrder dv = parse(dang);
            check(dv != null && dv.destructive && dv.op == Op.DANGEROUS, "destructive guard: " + dang);
        }

        // YouTube play/pause verification (does not toggle if already playing)
        d = new Device(); d.s.app = YT; d.mediaPlaying = true;
        check(d.run("Dá play.").contains("já está reproduzindo"), "no accidental pause when already playing");
        d.mediaPlaying = false;
        check(d.run("Dá play.").contains("verificada") && d.mediaPlaying, "verified play from paused");
        check(d.run("Pausa.").contains("verificada") && !d.mediaPlaying, "verified pause from playing");

        // Generic app compound + previous app + clear/correct + PersonalVocab + Navigation ads/price guards
        VoiceOrder ig = parse("Abra o Instagram e pesquise natureza.");
        check(ig != null && ig.op == Op.LAUNCH && "Instagram".equals(ig.text) && ig.next != null && ig.next.op == Op.SEARCH, "generic compound app search");
        check(parse("Volte para o aplicativo anterior.").op == Op.PREV_APP, "prev app");
        check(parse("Apague o texto.").op == Op.CLEAR_TEXT, "clear text");
        check(parse("Corrija para boa noite.").op == Op.CORRECT && "boa noite".equals(parse("Corrija para boa noite.").text), "correct text");
        java.util.Map<String,Object> vocab = new java.util.HashMap<>();
        vocab.put(PersonalVocab.PREFIX_APP + "meu editor", "CapCut");
        VoiceOrder vOrder = PersonalVocab.applyVocab(aliases, vocab, parse("Abra meu editor."), false);
        check("CapCut".equals(vOrder.text), "personal vocab app alias");
        check(Navigation.isAdLabel("Patrocinado · Loja X") && !Navigation.isAdLabel("Documentário Natureza 10:20"), "ad filter");
        check(Navigation.hasPriceOrOrderCue("Confirmar corrida R$ 24,90"), "price cue");

        for(String spoken:new String[]{
                "Lica na lupa de pesquisa.", "Clica na lupa de pesquisa.",
                "Eu estou pedindo pra você clicar nessa lupa e de pesquisa.",
                "Clique no ícone de pesquisa", "Clica nesse botão de pesquisa", "clique em buscar"}){
            VoiceOrder action=parse(spoken);
            check(action!=null&&action.op==Op.TAP&&action.text.equals("lupa"),"search button: "+spoken);
        }
        check(parse("Não clica na lupa")==null,"negation must not click");
        check(parse("Lica em enviar")==null,"no general correction for clipped click");
        check(parse("Digite clica na lupa").text.equals("clica na lupa"),"literal command text");
        check(parse("Digite no YouTube Coração Azul").text.equals("Coração Azul"),"write target excluded");
        check(parse("Digite na barra de pesquisa praia").text.equals("praia"),"remove field prefix");
        check(parse("No YouTube, digite Vento").app.equals(YT),"app specified before dictation");
        check(parse("Dá um play aí").op==Op.PLAY,"play cue");
        check(parse("Bota pra tocar o primeiro vídeo").index==1,"first clip");
        check(parse("Pesquise vento e dê play").op==Op.PLAY_QUERY,"combined playback");
        check(Navigation.magnifier("","Pesquisar no YouTube, botão"),"search semantics");
        check(!Navigation.magnifier("search_button","Pesquisa por voz"),"not voice search");
        check(Navigation.looksLikeSearch("query","",""),"query id");
        d=new Device();
        d.run("Abre o YouTube e clica na lupa");
        check(d.launches==1&&d.s.search&&d.flow.needsQuery(d.clock),"lupa must actually open editor");
        d.flow.run(follow("Mar e Terra"),d);
        check(d.s.query.equals("Mar e Terra")&&d.writes==1&&d.submissions==0,"next phrase is dictation");
        d.run("pesquise");
        check(d.submissions==1,"one explicit search");
        d.run("dá play");
        check(d.mediaPlaying && d.selection==1,"play first search result");
        d=new Device();
        d.run("Abra o YouTube e clica na lupa e digita nuvens");
        check(d.s.query.equals("nuvens")&&d.writes==1&&d.launches==1,"three steps, one write");
        d=new Device();d.run("Abra o YouTube");
        d.run("Coloca a música Vento Norte");
        check(d.s.query.equals("Vento Norte")&&d.submissions==1&&d.selection==1&&d.mediaPlaying,"search then play");
        d=new Device();d.run("Abra o YouTube");d.brokenSearch=true;
        check(d.run("lica na lupa de pesquisa").startsWith("Não")&&!d.flow.needsQuery(d.clock),"failed click not claimed");
        d=new Device();d.run("Abra o YouTube e clique na lupa");d.s.window++;
        d.flow.run(follow("Texto"),d);check(d.writes==0,"no dictation after window change");
        d=new Device();d.run("Abra o YouTube e clique na lupa");d.clock+=16000;
        check(!d.flow.needsQuery(d.clock),"query prompt expires");
        d.flow.run(follow("Texto"),d);check(d.writes==0,"no stale dictation");
        // Natural requests, delayed callbacks and verified visible fields.
        String ask="Eu preciso que você envio uma mensagem para Lia Nunes no WhatsApp. ";
        VoiceOrder repeated=parse(ask+"Abre o WhatsApp e envio uma mensagem para Lia Nunes.");
        check(repeated!=null && repeated.op==Op.CONTACT && repeated.who.equals("Lia Nunes")
                && WA.equals(repeated.app)&&!repeated.directSend,"same repeated recipient");
        check(parse(ask+"Abre o WhatsApp e envia uma mensagem para outra pessoa.").op==Op.HELP,"conflicting recipients");
        check(parse("Eu preciso que você envie uma mensagem para Lia no WhatsApp.").who.equals("Lia"),"polite request");
        check(parse("Manda aí uma mensagem pra Lia Alves").who.equals("Lia Alves"),"informal recipient");
        check(parse("Manda uma mensagem para qualquer pessoa aqui").op==Op.HELP,"no arbitrary recipient");
        check(parse("Manda uma mensagem para Ana dizendo qualquer pessoa pode entrar").op==Op.SEND,"message content is data");
        check(parse("Você está vendo a tela do meu celular?").op==Op.READ,"read device");
        check(parse("Você tá vendo a tela?").op==Op.READ,"informal status");
        check(parse("Volta pro WhatsApp, por favor!").app.equals(WA),"return to named app");
        check(parse("Por que trocou para o YouTube agora?").op==Op.CHECK_APP,"question not launch");
        check(parse("Por que abriu o Termux agora?").op==Op.CHECK_APP,"question about terminal");
        check(parse("Você sabe quem foi Machado de Assis?")==null,"conversation preserved");
        check(launchReceipt("[Clarice Agente] ABERTO APP: com.whatsapp")&&launchReceipt("Abrindo com WhatsApp."),"unverified server receipt");
        check(!launchReceipt("Eu posso te ensinar a usar o WhatsApp."),"normal answer");
        check(Navigation.magnifier("", "Pergunte à IA ou pesquise"),"chat search label");
        d=new Device();d.chat("Lia");
        check(d.run("Por que você abriu o Termux?").contains("WhatsApp")&&d.launches==0&&d.writes==0,"status stays local");
        check(d.run("Toque nessa barra de mensagens embaixo.").startsWith("Campo selecionado")&&d.flow.needsReply(),"composer focused");
        d.directSendMode=true;d.run("boa noite");
        check(d.writes==1&&d.sends==0&&d.flow.awaiting(),"focus prompts review");
        d=new Device();d.chat("Lia");d.changedFocus=true;
        check(d.run("Toque no campo de mensagem").startsWith("A tela mudou")&&!d.flow.needsReply(),"focus target changed");
        d=new Device();d.chat("Lia");d.focusOk=false;
        check(d.run("Toque no campo de mensagem").startsWith("Não")&&!d.flow.needsReply(),"focus rejected");
        d=new Device();d.chat("Lia");d.directSendMode=true;
        d.run("Mande uma mensagem, diga oi para esta pessoa.");
        check(d.s.draft.equals("oi")&&d.sends==0&&d.flow.awaiting(),"current conversation, no implicit send");
        d=new Device();d.s.app=YT;d.run("Mande uma mensagem, diga oi para esta pessoa.");
        check(d.launches==0&&d.writes==0&&d.sends==0,"no inferred app");
        d=new Device();d.s.app=WA;d.visibleRow=true;d.s.scroll=true;d.brokenSearch=true;
        d.run("Manda uma mensagem pra Lia Alves");
        check(d.s.title.equals("Lia Alves")&&d.flow.needsReply()&&d.writes==0,"visible name without search");
        d=new Device();d.s.app=WA;d.visibleRow=true;d.choices=2;
        check(d.run("Manda uma mensagem pra Lia Alves").startsWith("Qual dos dois")&&d.writes==0,"ambiguous visible row");
        d=new Device();d.s.app=WA;d.visibleRow=true;d.wrongHeader=true;
        d.run("Manda uma mensagem pra Lia Alves dizendo bom dia");
        check(d.writes==0&&d.sends==0,"wrong visible chat header");
        check(parse("Envio uma mensagem para Lia dizendo obrigado")==null,"statement is not authority");
        check(parse("Você abriu o WhatsApp?").op==Op.CHECK_APP,"question about foreground");
        VoiceCapture fast=new VoiceCapture(true);
        for(int i=0;i<21;i++){
            c=fast.push(new byte[2560],i<12?600:1,false,false,false,1);
            if(i<20&&c!=null)throw new AssertionError("early endpoint");
        }
        check(c!=null&&c.pcm.length==21*2560,"short endpoint after 720ms");
        for(int i=0;i<60;i++){
            c=fast.push(new byte[2560],i<45?600:1,false,false,false,1);
            if(i<59&&c!=null)throw new AssertionError("lost long pause");
        }
        check(c!=null,"long dictation retains 1200ms");
        java.util.concurrent.ThreadPoolExecutor lane=VoiceCapture.turnLane();
        java.util.concurrent.CountDownLatch go=new java.util.concurrent.CountDownLatch(1);
        java.util.List<Integer> seen=new java.util.ArrayList<>();
        try{
            lane.execute(()->{try{go.await();}catch(InterruptedException ignored){} seen.add(0);});
            for(int i=1;i<=50;i++){final int id=i;lane.execute(()->seen.add(id));}
            check(lane.getQueue().size()==1,"single pending turn");
            go.countDown();lane.shutdown();
            check(lane.awaitTermination(3,java.util.concurrent.TimeUnit.SECONDS)&&seen.equals(java.util.Arrays.asList(0,50)),"no backlog");
        }catch(InterruptedException e){throw new AssertionError(e);}
        finally{go.countDown();lane.shutdownNow();}

        for(String phrase:new String[]{"Manda mensagem pro Nilo", "Quero mandar uma mensagem para o Nilo",
                "Manda pra mim uma mensagem pro Nilo", "Procura o contato do Nilo", "Abra a conversa com Nilo",
                "Quero falar com o Nilo","Manda uma mensagem pra Nilo por favor"}){
            VoiceOrder expected=parse(phrase);
            check(expected!=null && expected.op==Op.CONTACT && expected.who.equals("Nilo")&&!expected.directSend,phrase);
        }
        check(WA.equals(parse("Abre o uati zapi").app),"alternative local transcription");
        check(parse("fechar aplicativo").op==Op.CLOSE_APP&&parse("fecha o zap").op==Op.CLOSE_APP,"close app");
        check(Navigation.inScope(parse("digite boa tarde"),WA,WA),"stay on selected messenger");
        check(!Navigation.inScope(parse("digite boa tarde"),WA,YT),"reject moved window");
        check(!Navigation.inScope(parse("Pesquise neblina no YouTube"),WA,WA),"no implicit switch");
        check(!Navigation.inScope(parse("Abre o YouTube"),WA,WA),"require close first");
        check(!Navigation.inScope(parse("Abra o navegador e pesquise o clima"),WA,WA),"no forced internet");
        check(Navigation.inScope(parse("Abra o YouTube"),"",WA),"new app after close");
        check(Navigation.inScope(parse("Feche o WhatsApp"),WA,WA),"release with spoken close");
        check(!Navigation.inScope(parse("Feche o WhatsApp"),WA,YT),"never close different foreground");
        check(parse("Mostra o mouse").op==Op.POINTER&&parse("mostrar mouse").op==Op.POINTER,"cursor wake");
        check(parse("desce").op==Op.DOWN&&VoicePointer.command("desce",false).isEmpty(),"normal scroll if cursor off");
        check(VoicePointer.command("vai pra esquerda",true).equals("left1"),"left");
        check(VoicePointer.command("um pouquinho pra direita",true).equals("right0"),"fine move");
        check(VoicePointer.command("desce",true).equals("down1"),"down");
        check(VoicePointer.command("sobe duas vezes",true).equals("up2"),"repeat");
        check(VoicePointer.command("clica aqui",true).equals("tap"),"targeted tap");
        check(VoicePointer.command("clique aqui",false).isEmpty(),"no tap without cursor");
        check(VoicePointer.command("esconder o mouse",true).equals("off"),"hide pointer");
        check(VoicePointer.command("não clica",true).isEmpty(),"negation");
        check(VoicePointer.command("Digite desce",true).isEmpty(),"dictation is data");
        VoicePointer cursor=new VoicePointer();
        check(cursor.move("center",WA,7,700,1500)&&cursor.x==350&&cursor.y==750,"center");
        check(cursor.move("left1",WA,7,700,1500)&&cursor.x<350,"move");
        check(cursor.move("left9",WA,7,700,1500)&&cursor.x==4,"clamp");
        check(!cursor.move("right1",WA,8,700,1500)&&!cursor.visible(),"drop cursor if window changes");
        cursor.move("center",WA,7,700,1500);
        check(!cursor.move("down1",YT,7,700,1500),"drop cursor if app changes");
        cursor.move("center",WA,7,700,1500);
        check(!cursor.move("up2",WA,7,1500,700),"drop after rotation");
        for(String label:new String[]{"Enviar","Chamada de voz","Microfone","Pagar","Compartilhar","Senha","Confirmar","Gravar áudio","Excluir","Videochamada"})
            check(!Navigation.pointerSafe(label),"pointer denies "+label);
        check(Navigation.pointerSafe("Pesquisar"),"search safe");
        d=new Device();d.results("Nilo");d.directSendMode=true;
        String reply=d.run("manda mensagem pro Nilo");
        check(d.rowClicks==1&&d.s.title.equals("Nilo")&&d.writes==1&&d.flow.needsReply()&&reply.contains("mensagem"),"open only after search");
        check(d.s.draft.isEmpty()&&d.sends==0,"recipient alone never sends");
        d.run("bom dia");check(d.s.draft.equals("bom dia")&&d.flow.awaiting()&&d.sends==0,"review continuation");
        d.run("confirmo o envio");check(d.sends==1,"one confirmed send");
        d=new Device();d.results("Nilo");d.chat("Nilo");
        d.run("manda mensagem pro Nilo");
        check(d.writes==0&&d.rowClicks==0&&d.flow.needsReply(),"already in correct conversation");
        d.run("manda um oi");check(d.s.draft.equals("oi")&&d.sends==0&&d.flow.awaiting(),"short natural greeting");
        d=new Device();d.results("Nilo");d.chat("Outra");d.keyboard=true;
        d.run("manda mensagem pro Nilo");
        check(d.backs==2&&d.rowClicks==1&&d.s.title.equals("Nilo"),"first back dismisses keyboard");
        d=new Device();d.results("Nilo");d.chat("Outra");d.s.draft="anterior";
        d.run("manda mensagem pro Nilo");
        check(d.backs==0&&"anterior".equals(d.s.draft)&&d.writes==0,"draft in old chat preserved");
        d=new Device();d.results("Nilo");d.wrongHeader=true;
        d.run("manda mensagem pro Nilo dizendo oi");
        check(d.writes==1&&d.s.draft.isEmpty()&&d.sends==0&&!d.flow.needsReply(),"wrong title blocks typing");
        d=new Device();d.results("Nilo Sol","Nilo Lua");d.directSendMode=true;
        d.run("manda mensagem pro Nilo dizendo boa tarde");
        check(d.flow.choosing()&&d.rowClicks==0&&d.sends==0,"two names require choice");
        d.run("a segunda");
        check(d.s.title.equals("Nilo Lua")&&d.rowClicks==1&&d.s.draft.equals("boa tarde")&&d.flow.awaiting()&&d.sends==0,"ordinal preserves request");
        d=new Device();d.results("Nilo Sol","Nilo Lua");
        d.run("Mande mensagem pro Nilo");d.run("Nilo Lua");
        check(d.s.title.equals("Nilo Lua")&&d.flow.needsReply()&&d.s.draft.isEmpty(),"full name confirmation");
        d=new Device();d.results("Nilo Sol","Nilo Lua");
        d.run("Mande mensagem pro Nilo");java.util.Collections.reverse(d.s.contacts);d.run("a segunda");
        check(d.rowClicks==0&&d.sends==0&&!d.flow.choosing(),"never re-use changed result list");
        d=new Device();d.results("Nilo Sol","Nilo Lua");
        d.run("Mande mensagem pro Nilo");d.clock+=31000;d.run("a primeira");
        check(d.rowClicks==0&&!d.flow.choosing(),"choice expires");
        d=new Device();d.results("Nilo Sol");d.run("Mande mensagem pro Nilo");
        check(d.rowClicks==0&&d.flow.choosing(),"single partial match still asks");
        d.run("clica na primeira");check(d.rowClicks==1&&d.s.title.equals("Nilo Sol"),"choose first");
        d=new Device();d.results("Nilo Sol","Nilo Lua");d.run("pesquise Nilo");d.run("a segunda");
        check(d.s.title.equals("Nilo Lua")&&d.rowClicks==1&&!d.flow.needsReply(),"manual search then second");
        d=new Device();d.results("Nilo");d.s.app="";
        d.run("Abra o WhatsApp e mande mensagem pro Nilo");
        check(d.launches==1&&d.rowClicks==1&&d.flow.needsReply(),"chain search on launch");
        d=new Device();d.chat("Nilo");d.directSendMode=true;d.run("fala pra ele que vou chegar");
        check(d.s.draft.equals("vou chegar")&&d.sends==0&&d.flow.awaiting(),"reply to visible chat only");
        d=new Device();d.s.unavailable="Tela protegida";d.run("manda mensagem pro Nilo");
        check(d.launches==0&&d.writes==0,"protected foreground cannot trigger implicit app switch");
        d=new Device();d.results("Nilo Sol","Nilo Lua");
        d.run("clica na lupa");check(d.flow.needsQuery(d.clock),"messenger search expects a name");
        d.flow.run(follow("Nilo"),d);
        check(d.flow.matchesChoices(d.s,d.clock)&&d.rowClicks==0&&d.flow.choosing(),"numbered matched results");
        d.flow.invalidateChoices();d.run("a segunda");
        check(d.rowClicks==0&&!d.flow.choosing(),"scroll invalidates previous list");
        check(ordinal("clica na segunda conversa")==2 && ordinal("a segunda da lista")==2,"list ordinals");
        String personId="conversations_row_contact_name";
        check(Navigation.rowName("Nilo Mar","nilo",personId,Navigation.contactSection("Conversas"),315,340,105,210),"chat in top section");
        check(Navigation.rowName("Nilo Sol","nilo","",Navigation.contactSection("Pessoas"),320,345,105,210),"visible name without a stable id");
        check(!Navigation.rowName("Nilo foi ao parque","nilo","",Navigation.contactSection("Mensagens"),315,340,106,210),"message results are not contacts");
        check(!Navigation.rowName("Nilo","nilo",personId,Navigation.contactSection("Mensagens"),315,340,106,210),"section beats a reused title id");
        check(!Navigation.rowName("Nilo","nilo","",null,315,340,106,210),"unmarked item is not a contact");
        check(!Navigation.rowName("Nilo","nilo","row_preview",true,315,340,106,210),"preview rejected");
        check(!Navigation.rowName("Nilo","nilo","",true,390,340,106,210),"second line rejected");
        check(!Navigation.rowName("Nilo","nilo","",true,112,340,700,210),"not an entire list");
        check(!Navigation.rowName("Nilópolis","nilo",personId,true,315,340,105,210),"word boundary");
        check(!Navigation.rowName("Nilo","nilo",personId,false,315,340,105,210),"closed section");
        check(Navigation.contactSection("Links")==Boolean.FALSE&&Navigation.contactSection("Perguntar")==null,"ignore chips");
        d=new Device();d.results("Nilo");d.s.app="";d.s.home=true;d.s.unavailable="Painel inicial";
        d.run("manda mensagem pro Nilo");
        check(d.launches==1&&d.rowClicks==1&&d.flow.needsReply()&&d.sends==0,"named order from home");
        d=new Device();d.results("Nilo Lua","Nilo Sol");d.run("manda mensagem pro Nilo");d.flow.expire();d.run("a segunda");
        check(d.rowClicks==0&&!d.flow.choosing(),"delayed timeout cannot reinterpret an ordinal");
        System.out.println("OK: "+checks+" assertions. Simulated window adapter, no live messages.");
    }
}
