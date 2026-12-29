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
        boolean wrongHeader, brokenSearch, uncertain, rejectSend;
        long clock=100;
        String run(String text) {
            VoiceOrder o=parse(text);
            if(o==null)throw new AssertionError("Unparsed: "+text);
            return flow.run(o,this);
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
            if(!brokenSearch)delay=3;
            return true;
        }
        public boolean type(Screen old,boolean search,String value){
            if(search && !old.search)throw new AssertionError("Missing search field");
            if(!search && !old.composer)throw new AssertionError("Missing message field");
            writes++;
            if(search)s.query=value;
            else{s.draft=value;s.send=true;}
            return true;
        }
        public boolean submitSearch(Screen old){
            if(!YT.equals(old.app))throw new AssertionError("Search leaked into another app");
            submissions++;s.search=false;s.results=3;
            return true;
        }
        public int openContact(Screen old,String name){
            if(choices!=1)return choices==0?0:-1;
            chat(wrongHeader?"Different":name);
            return 1;
        }
        void chat(String title){
            s=new Screen();s.app=WA;s.window=12;s.composer=true;s.title=title;
        }
        public boolean sendChecked(Screen old){
            if(rejectSend)return false;
            sends++;
            if(!uncertain){s.draft="";s.send=false;}
            return true;
        }
        public boolean openResult(Screen old,int index){selection=index;return true;}
        public boolean scroll(Screen old,boolean up){scrolls+=up?-1:1;return true;}
        public boolean back(Screen old){return launch(old.app);}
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
        System.out.println("OK: "+checks+" assertions. Simulated window adapter, no live messages.");
    }
}
