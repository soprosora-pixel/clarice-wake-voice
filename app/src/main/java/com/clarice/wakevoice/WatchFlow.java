package com.clarice.wakevoice;

import static com.clarice.wakevoice.VoiceOrder.*;

/** One in-memory conversation. Each step re-reads the visible window before acting. */
public final class WatchFlow {
    public static final class Screen {
        public String app = "", title = "", draft = "", query = "", shape = "", summary = "";
        public int window, results;
        public boolean search, magnifier, composer, send, scroll, other, focused, playing;
        public int buttons;
        public String unavailable="";
    }
    public interface Ui {
        Screen read();
        long now();
        void waitMs(long ms);
        boolean launch(String app);
        boolean openSearch(Screen s);
        boolean type(Screen s, boolean inSearch, String text);
        boolean submitSearch(Screen s);
        int openContact(Screen s,String name);
        boolean sendChecked(Screen s);
        boolean openResult(Screen s, int index);
        boolean scroll(Screen s, boolean up);
        boolean back(Screen s);
        boolean play(Screen s, Op which);
        default boolean openFavorite(String name){return false;}
        default boolean searchVideo(Screen s,String query){return false;}
        default String local(VoiceOrder o,Screen s){return "Controle indisponível.";}
        default void progress(String status){}
        default boolean isDirectSend(){return false;}
        default String playVerified(Screen s, Op which){return play(s, which) ? "ok" : "fail";}
        default boolean clearField(Screen s){return false;}
        default boolean switchPreviousApp(){return false;}
    }
    private static final class Review {
        final String title, draft, app;
        final int window;
        final long until;
        Review(Screen s, long t){app=s.app;title=s.title; draft=s.draft; window=s.window; until=t+30000;}
        boolean matches(Screen s,long t) {
            return t<until && s.window==window && app.equals(s.app) && chat(s.app) && s.composer && s.send
                && !title.isEmpty() && title.equals(s.title) && !draft.trim().isEmpty() && draft.equals(s.draft);
        }
    }
    private final java.util.concurrent.atomic.AtomicReference<Review> pending = new java.util.concurrent.atomic.AtomicReference<>();
    private static final class Follow {
        final String pkg,title,text;
        final long until;
        final int window;
        final boolean directSend;
        Follow(Screen s,String draft,long now,boolean direct){
            pkg=s.app;title=s.title;window=s.window;text=draft;until=now+30000;directSend=direct;
        }
        boolean matches(Screen s,long now) {
            return now<until&&pkg.equals(s.app)&&window==s.window&&title.equals(s.title)
                &&(text.isEmpty()?s.composer&&s.draft.isEmpty():!s.composer);
        }
    }
    private volatile Follow follow;
    public boolean needsReply(){return follow!=null;}
    public boolean expectsName(){Follow f=follow;return f!=null&&!f.text.isEmpty();}
    public boolean expecting(){return needsReply()||awaiting();}
    public void clear(){pending.set(null);follow=null;}
    public boolean awaiting(){return pending.get()!=null;}
    private interface Condition { boolean met(Screen s); }
    private Screen await(Ui ui, int ms, Condition test) {
        long end=ui.now()+ms;
        do{
            Screen s=ui.read();
            if(test.met(s))return s;
            ui.waitMs(110);
        }while(ui.now()<end);
        return null;
    }
    private static String nameOf(Screen s){return appName(s.app);}
    private static boolean allowed(String s){return chat(s)||YT.equals(s);}
    private static String describe(Screen s) {
        if(!s.unavailable.isEmpty())return s.unavailable;
        if(!s.summary.isEmpty())return s.summary;
        String part = s.composer?"a conversa com campo de mensagem":s.search?"o campo de pesquisa":
            s.results>0?s.results+" opções de vídeo na tela":s.magnifier?"o botão de pesquisa":
            s.scroll?"uma lista que pode rolar":"a janela, sem controles reconhecíveis";
        return "No "+nameOf(s)+" vejo "+part+".";
    }
    private String submit(Ui ui, Screen s) {
        if(s.query.trim().isEmpty())return "Qual vídeo devo pesquisar?";
        ui.progress("Confirmando pesquisa");
        if(!ui.submitSearch(s)) return "Preenchi a pesquisa. Não encontrei como confirmar nesse teclado.";
        Screen result=await(ui,4000,x->YT.equals(x.app) && !x.search && x.results>0);
        return result!=null ? "Vejo os resultados no YouTube." : "Pedi a busca. Não consegui conferir os resultados.";
    }
    private String search(Ui ui, Screen current, String query, boolean runSearch, String contact) {
        if(query.trim().isEmpty())return "O que devo pesquisar?";
        String pkg=current.app;
        if(!current.search && chat(pkg) && current.composer){
            if(!current.draft.trim().isEmpty())return "Existe um rascunho nesta conversa. Abra a lista de contatos primeiro.";
            if(!ui.back(current))return "Abra a lista de conversas do aplicativo.";
            current=await(ui,2400,s->pkg.equals(s.app)&&!s.composer&&(s.magnifier||s.search));
            if(current==null)return "Não encontrei a lista de conversas. Deixei a tela como está.";
        }
        if(!current.search){
            ui.progress("Localizando a pesquisa");
            String currentShape=current.shape;
            if(YT.equals(pkg) && !current.magnifier && runSearch && ui.searchVideo(current,query)){
                Screen found=await(ui,4500,x->YT.equals(x.app)&&!x.search&&x.results>0&&!x.shape.equals(currentShape));
                return found!=null?"A busca do YouTube abriu com opções de vídeo.":"Pedi a busca ao YouTube. Confira a tela.";
            }
            if(!ui.openSearch(current))return "Não localizei a lupa. Abra a busca e repita o pedido.";
            current=await(ui,3000,s->pkg.equals(s.app)&&s.search);
            if(current==null)return "A busca não apareceu. Não digitei em outro campo.";
        }
        ui.progress("Digitando");
        if(!current.query.equals(query) && !ui.type(current,true,query))
            return "Não consegui preencher o campo de pesquisa.";
        Screen edited=await(ui,1800,s->pkg.equals(s.app)&&s.search&&s.query.equals(query));
        if(edited==null)return "O texto da pesquisa não ficou como solicitado.";
        if(!contact.isEmpty()){
            ui.progress("Conferindo o contato");
            long end=ui.now()+4100;
            ui.waitMs(400);
            do{
                Screen list=ui.read();
                if(!pkg.equals(list.app)||!list.search||!query.equals(list.query))break;
                int choice=ui.openContact(list, contact);
                if(choice>0)return null;
                if(choice<0)return "Qual dos dois contatos? Encontrei mais de uma correspondência.";
                ui.waitMs(180);
            }while(ui.now()<end);
            return "Não identifiquei um contato único com esse nome. Abra a conversa e diga o texto.";
        }
        if(!runSearch)return "Texto digitado na pesquisa.";
        if(YT.equals(pkg))return submit(ui,edited);
        return "Preenchi a busca. Confira a lista.";
    }
    private String message(Ui ui, Screen s, VoiceOrder o){
        if(!o.who.isEmpty() && !(s.composer && sameContact(s.title,o.who))){
            if(s.composer&&!s.draft.trim().isEmpty())
                return "Existe um rascunho nesta conversa. Mantive o texto anterior.";
            ui.progress("Procurando a conversa");
            if(!WA.equals(s.app)||!ui.openFavorite(o.who)){
                String problem=search(ui,s,o.who,true,o.who);
                if(problem!=null)return problem;
            }
            s=await(ui,5000,x->o.app.equals(x.app)&&x.composer&&sameContact(x.title,o.who));
        }
        if(s!=null && chat(s.app) && !s.composer && !s.search && o.who.isEmpty() && !o.text.isEmpty()){
            follow=new Follow(s,o.text,ui.now(),o.op==Op.SEND&&o.directSend);
            return "Para quem?";
        }
        if(s==null||!chat(s.app)||!s.composer||s.title.trim().isEmpty())
            return "Não confirmei a conversa. Abra o contato desejado.";
        if(!o.who.isEmpty()&&!sameContact(s.title,o.who))return "O nome da conversa é diferente. Parei.";
        if(o.op==Op.CONTACT&&s.draft.isEmpty()){
            follow=new Follow(s,"",ui.now(),o.directSend);
            return "Conversa aberta. Qual é a mensagem?";
        }
        if(o.op==Op.CONTACT)return "Conversa aberta. Mantive o rascunho anterior.";
        String draft=o.text.isEmpty()?s.draft:o.text;
        if(draft.trim().isEmpty()){follow=new Follow(s,"",ui.now(),o.op==Op.SEND&&o.directSend);return "Qual é a mensagem?";}
        if(!s.draft.equals(draft)){
            if(!s.draft.trim().isEmpty())return "Já existe um rascunho. Mantive o texto anterior.";
            ui.progress("Digitando");
            if(!ui.type(s,false,draft))return "Não consegui preencher a mensagem.";
        }
        String title=s.title;
        int w=s.window;
        String pkg=s.app;
        Screen ready=await(ui,2200,x->pkg.equals(x.app)&&x.window==w&&x.composer&&title.equals(x.title)
            && draft.equals(x.draft)&&(o.op!=Op.SEND||x.send));
        if(ready==null)return "Não confirmei o rascunho e o botão de envio. Confira a tela. Não enviei.";
        if(o.op==Op.WRITE)return "Rascunho pronto. Não enviei.";
        if(ui.isDirectSend() && o.directSend && !o.who.isEmpty()){
            ui.progress("Enviando mensagem");
            if(!ui.sendChecked(ready))return "Não confirmei o botão Enviar. Não enviei.";
            Screen after=await(ui,2200,x->pkg.equals(x.app)&&x.composer&&x.window==w
                &&x.title.equals(title)&&x.draft.isEmpty());
            return after==null?"Toquei em enviar. Confira o resultado, não vou repetir."
                              :"Mensagem enviada para "+title+".";
        }
        pending.set(new Review(ready,ui.now()));
        return "Confira o destinatário e o texto na tela. Confirme o envio ou diga cancelar.";
    }
    public String run(VoiceOrder order, Ui ui) {
        String first = runSingle(order, ui);
        if (order.next == null || order.destructive || order.op == Op.DANGEROUS) return first;
        if (first != null && (first.startsWith("Não ") || first.startsWith("Proteção") || first.startsWith("Sem acesso")
                || first.startsWith("Dois apps") || first.startsWith("Qual ") || first.startsWith("Para quem"))) {
            return first;
        }
        ui.waitMs(250);
        return run(order.next, ui);
    }
    private String runSingle(VoiceOrder order, Ui ui) {
        Follow last=follow;
        follow=null;
        Review review=pending.getAndSet(null);
        if(order.op==Op.CANCEL)return "Cancelei. Nenhum novo envio.";
        if(order.destructive || order.op==Op.DANGEROUS)return "Esta ação envolve exclusão ou perda de dados. Deixei a tela sob seu controle para você concluir manualmente.";
        if(order.op==Op.HELP)return "Diga mande uma mensagem para, depois o nome, dizendo, e o texto.";
        Screen s=ui.read();
        if(order.op==Op.FOLLOW){
            if(last==null||!last.matches(s,ui.now())||order.text.trim().isEmpty()||order.text.length()>1200)
                return "A tela mudou ou o tempo acabou. Peça a mensagem novamente.";
            if(last.text.isEmpty())return message(ui,s,followSend(last.pkg,last.title,order.text,last.directSend));
            String name=order.text.replaceFirst("(?iu)^(?:pra|para|pro)\\s+(?:(?:o|a)\\s+)?","").replaceFirst("[.?!]+$","").trim();
            if(name.isEmpty()||name.length()>90||name.matches(".*[?:;].*"))return "Repita o pedido com o nome do contato.";
            return message(ui,s,followSend(last.pkg,name,last.text,last.directSend));
        }
        if((order.op==Op.CONTACT||order.op==Op.SEND)&&order.app.isEmpty()){
            return runSingle(forApp(order,chat(s.app)?s.app:WA),ui);
        }
        if(order.op==Op.CONFIRM){
            if(review==null||!review.matches(s,ui.now()))return "Sem envio válido para confirmar. Confira a conversa e peça enviar novamente.";
            if(!ui.sendChecked(s))return "Não confirmei o botão Enviar. Não vou repetir.";
            Screen after=await(ui,2200,x->review.app.equals(x.app)&&x.composer&&x.window==review.window
                &&x.title.equals(review.title)&&x.draft.isEmpty());
            return after==null?"Toquei em enviar. Confira o resultado, não vou repetir."
                              :"Toquei em enviar e o campo ficou vazio. Confira a entrega no aplicativo.";
        }
        if(order.op==Op.PREV_APP){
            return ui.switchPreviousApp() ? "Voltei ao aplicativo anterior." : "Não há aplicativo anterior registrado; use voltar.";
        }
        if(order.op==Op.LAUNCH||order.op==Op.HOME||order.op==Op.INTERNET)return ui.local(order,s);
        if(order.op==Op.TAP||order.op==Op.LIST){
            if(!s.other&&!allowed(s.app))return unavailable(s);
            return ui.local(order,s);
        }
        if(order.op==Op.READ){
            if(s.other)return ui.local(order,s);
            if(!allowed(s.app))return unavailable(s);
            return describe(s);
        }
        if(!order.app.isEmpty()&&!order.app.equals(s.app)){
            if(order.op!=Op.OPEN && order.op!=Op.SEARCH && !(YT.equals(order.app)&&order.op==Op.WRITE) && !(chat(order.app)&&(!order.who.isEmpty()||!order.text.isEmpty())))
                return "Abra o aplicativo desejado primeiro.";
            ui.progress("Abrindo "+appName(order.app));
            if(!ui.launch(order.app))return "Não consegui abrir esse aplicativo.";
            s=await(ui,5800,x->order.app.equals(x.app) && (order.op==Op.OPEN||x.composer||x.search||x.magnifier||x.scroll||x.results>0||x.buttons>0));
            if(s==null)return "Não consegui confirmar a janela do aplicativo. Verifique a tela.";
        }
        if(!allowed(s.app)&&!s.other)return unavailable(s);
        if(s.other&&(order.op==Op.SEARCH||order.op==Op.WRITE||order.op==Op.SUBMIT||order.op==Op.RESULT||order.op==Op.CLEAR_TEXT||order.op==Op.CORRECT))
            return ui.local(order,s);
        switch(order.op) {
            case OPEN:return nameOf(s)+" aberto.";
            case SEARCH:return search(ui,s,order.text,true,"");
            case SUBMIT:return YT.equals(s.app)&&s.search?submit(ui,s):"Diga pesquisar, seguido do que procura.";
            case CLEAR_TEXT:return ui.clearField(s) ? "Campo limpo." : "Não consegui limpar o campo.";
            case CORRECT:
                if(!ui.clearField(s))return "Não consegui limpar o campo para corrigir.";
                ui.waitMs(150);
                s=ui.read();
                return ui.type(s, s.search, order.text) ? "Texto corrigido para "+order.text+"." : "Não consegui preencher o texto corrigido.";
            case WRITE:
                if(s.search||YT.equals(s.app))return search(ui,s,order.text,false,"");
                return message(ui,s,order);
            case SEND:case CONTACT:return message(ui,s,order);
            case RESULT:
                if(s.search||order.index>s.results)return "Não vejo esse resultado de vídeo na tela.";
                ui.progress("Selecionando o "+order.index+"º resultado");
                if(!ui.openResult(s,order.index))return "O vídeo não está mais disponível nessa posição.";
                return changed(ui,s,"Abri o "+order.index+"º resultado.");
            case DOWN:case UP:
                if(!ui.scroll(s,order.op==Op.UP))return "Não consegui rolar mais nessa direção.";
                return changed(ui,s,"A lista mudou de posição.");
            case BACK:
                return ui.back(s)?"Acionei voltar.":"Não consegui voltar.";
            case PLAY:case PAUSE:case NEXT:case PREV:
                if(!YT.equals(s.app))return "Abra o YouTube para esse comando.";
                ui.progress("Verificando reprodução");
                String pr = ui.playVerified(s,order.op);
                if("already_playing".equals(pr))return "O vídeo já está reproduzindo.";
                if("already_paused".equals(pr))return "O vídeo já está pausado.";
                if("started".equals(pr))return "Reprodução iniciada e verificada.";
                if("paused".equals(pr))return "Reprodução pausada e verificada.";
                if("ok".equals(pr))return "Acionei o controle do vídeo.";
                return "Não confirmei mudança na reprodução. Confira o player.";
            default:return "Não executei essa ação.";
        }
    }
    private static String unavailable(Screen s){
        return s.unavailable.isEmpty()?"Sem acesso à janela. Abra o aplicativo por voz ou verifique o controle local.":s.unavailable;
    }
    private String changed(Ui ui,Screen initial,String ok){
        return await(ui,2100,s->s.app.equals(initial.app)&&!s.shape.isEmpty()&&!s.shape.equals(initial.shape))!=null
               ?ok:"Não confirmei mudança na tela.";
    }
}
