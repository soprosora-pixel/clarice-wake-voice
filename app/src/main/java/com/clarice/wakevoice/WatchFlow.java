package com.clarice.wakevoice;

import static com.clarice.wakevoice.VoiceOrder.*;

/** One in-memory conversation. Each step re-reads the visible window before acting. */
public final class WatchFlow {
    public static final class Screen {
        public String app = "", title = "", draft = "", query = "", shape = "", summary = "";
        public int window, results;
        public boolean home, search, magnifier, composer, send, scroll, other, focused, playing, player, searchResults;
        public int buttons;
        public final java.util.List<String> contacts=new java.util.ArrayList<>();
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
        default boolean selectContact(Screen s,int position,String name){return false;}
        default boolean searchDirectory(){return false;}
        default int visibleContact(Screen s,String name){return 0;}
        default boolean focusComposer(Screen s){return false;}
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
    // A choice refers to the exact ordered list that the user saw, for this one task.
    private static final class Choices {
        final String pkg,query;
        final int window;
        final java.util.List<String> names;
        final VoiceOrder task;
        volatile boolean invalid;
        final long expires;
        Choices(Screen s, VoiceOrder task,long now){
            pkg=s.app;query=s.query;window=s.window;
            names=new java.util.ArrayList<>(s.contacts);
            this.task=task;expires=now+30000;
        }
        boolean valid(Screen s,long now){
            return !invalid && now<expires && s.search && !s.composer && pkg.equals(s.app)&&window==s.window
                &&query.equals(s.query)&&names.equals(s.contacts);
        }
    }
    private volatile Choices choices;
    private volatile boolean expiredSelection;
    public void expire(){
        boolean hadChoices=choices!=null;
        clear();
        expiredSelection=hadChoices;
    }
    public boolean choosing(){return choices!=null;}
    public boolean matchesChoices(Screen s,long now){Choices c=choices;return c!=null&&c.valid(s,now);}
    public void invalidateChoices(){Choices c=choices;if(c!=null)c.invalid=true;}
    private String choose(Choices c,Screen current,VoiceOrder answer,Ui ui){
        if(!c.valid(current,ui.now()))return "Os resultados mudaram. Pesquise o nome novamente.";
        int rank=answer.op==Op.RESULT||answer.op==Op.CHOOSE?answer.index:ordinal(answer.text);
        String heard=answer.text.replaceFirst("(?iu)^(?:a |o |é |escolho |quero )+","");
        if(rank==0)for(int i=0;i<c.names.size();i++){
            if(sameContact(c.names.get(i),heard)){
                if(rank!=0)return "Existem nomes iguais. Abra a conversa na tela.";
                rank=i+1;
            }
        }
        if(rank<1||rank>c.names.size()){
            choices=c;return "Diga a posição do contato na lista, ou cancelar.";
        }
        String name=c.names.get(rank-1);
        if(!ui.selectContact(current,rank-1,name))return "Não consegui selecionar essa conversa.";
        Screen opened=await(ui,4200,x->c.pkg.equals(x.app)&&x.composer&&sameContact(x.title,name));
        if(opened==null)return "Não confirmei o nome no topo. Não escrevi nada.";
        VoiceOrder task=c.task;
        if(task==null)return "Conversa aberta.";
        // A partial name or an ordinal always gets a review before sending.
        return message(ui,opened,task.op==Op.WRITE?writeOnly(c.pkg,name,task.text):followSend(c.pkg,name,task.text,false));
    }
    private volatile Follow follow;
    private volatile Screen awaitingQuery;
    private volatile long queryUntil;
    public boolean needsQuery(long now){return awaitingQuery!=null&&now<queryUntil;}
    private void expectQuery(Screen s, Ui ui){
        queryUntil=ui.now()+15000;
        Screen prompt=new Screen();
        prompt.app=s.app;prompt.window=s.window;prompt.search=s.search;prompt.query=s.query;
        awaitingQuery=prompt;
    }
    private static boolean sameSearch(Screen a,Screen b){
        return a!=null&&allowed(a.app)&&a.app.equals(b.app)&&a.window==b.window
            &&a.search&&b.search&&a.query.equals(b.query);
    }
    public boolean needsReply(){return follow!=null||choices!=null;}
    public boolean expectsName(){Follow f=follow;return f!=null&&!f.text.isEmpty();}
    public boolean expecting(){return needsReply()||awaiting();}
    public void clear(){pending.set(null);follow=null;choices=null;awaitingQuery=null;expiredSelection=false;}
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
    private static final String RESULTS="Vejo os resultados no YouTube.";
    private Screen readySearch(Ui ui,Screen initial){
        if(initial.search)return initial;
        final String pkg=initial.app;
        Screen base=initial;
        if(!base.magnifier&&(YT.equals(pkg)||(chat(pkg)&&ui.searchDirectory()))){
            // Wait for the toolbar after launch, without clicking stale nodes.
            base=await(ui,1800,x->!pkg.equals(x.app)||x.magnifier||x.search||x.composer);
            if(base==null||!pkg.equals(base.app)||base.composer)return null;
            if(base.search)return base;
        }
        if(!ui.openSearch(base))return null;
        Screen field=await(ui,2400,x->x.search||(!x.app.isEmpty()&&!pkg.equals(x.app)));
        return field!=null&&pkg.equals(field.app)&&field.search?field:null;
    }
    private String searchBox(Ui ui,Screen s,boolean ask){
        if(!s.other&&!allowed(s.app))return unavailable(s);
        ui.progress("Localizando a lupa");
        Screen field=readySearch(ui,s);
        if(field==null)return "Não encontrei um campo de pesquisa acessível.";
        if(allowed(field.app))expectQuery(field,ui);
        return ask?"O que devo digitar?":"Pesquisa aberta.";
    }
    private String submit(Ui ui, Screen s) {
        if(s.query.trim().isEmpty())return "Qual vídeo devo pesquisar?";
        ui.progress("Confirmando pesquisa");
        if(!ui.submitSearch(s)) return "Preenchi a pesquisa. Não encontrei como confirmar nesse teclado.";
        Screen result=await(ui,4000,x->YT.equals(x.app) && !x.search && x.results>0);
        return result!=null ? RESULTS : "Pedi a busca. Não consegui conferir os resultados.";
    }
    private String search(Ui ui,Screen current,String query,boolean runSearch,String contact){
        return search(ui,current,query,runSearch,contact,null);
    }
    private String search(Ui ui, Screen current, String query, boolean runSearch, String contact,VoiceOrder task) {
        if(query.trim().isEmpty())return "O que devo pesquisar?";
        String pkg=current.app;
        if(chat(pkg)&&!current.composer&&!current.search&&!current.magnifier&&ui.searchDirectory()){
            Screen ready=await(ui,2100,x->!pkg.equals(x.app)||x.magnifier||x.search||x.composer);
            if(ready==null||!pkg.equals(ready.app))return "Aguarde a lista do aplicativo e tente novamente.";
            current=ready;
        }
        if(!current.search && chat(pkg) && current.composer){
            if(!current.draft.trim().isEmpty())return "Existe um rascunho nesta conversa. Abra a lista de contatos primeiro.";
            if(!ui.back(current))return "Abra a lista de conversas do aplicativo.";
            Screen prior=current;
            current=await(ui,950,s->pkg.equals(s.app)&&!s.composer&&(s.magnifier||s.search));
            if(current==null){
                Screen again=ui.read();
                // The first Back may dismiss just the keyboard. Never back out of the list.
                if(again.composer&&again.draft.isEmpty()&&prior.app.equals(again.app)&&prior.window==again.window
                        &&sameContact(prior.title,again.title)&&ui.back(again))
                    current=await(ui,2100,x->pkg.equals(x.app)&&!x.composer&&(x.magnifier||x.search));
            }
            if(current==null)return "Não encontrei a lista de conversas. Deixei a tela como está.";
        }
        if(!ui.searchDirectory() && !contact.isEmpty() && !current.search && !current.composer && chat(pkg)){
            int visible=ui.visibleContact(current,contact);
            if(visible>0)return null;
            if(visible<0)return "Qual dos dois contatos? Encontrei mais de uma correspondência.";
        }
        if(!current.search){
            ui.progress("Localizando a pesquisa");
            Screen field=readySearch(ui,current);
            if(field==null){
                // Only an explicit search can fall back to the app search intent.
                Screen fresh=ui.read();
                if(runSearch&&YT.equals(pkg)&&pkg.equals(fresh.app)&&!fresh.search&&ui.searchVideo(fresh,query)){
                    Screen found=await(ui,3900,x->YT.equals(x.app)&&!x.search&&x.results>0&&x.searchResults);
                    return found!=null?RESULTS:"Pedi a busca. Não confirmei os resultados.";
                }
                return "Não consegui abrir o campo de pesquisa.";
            }
            current=field;
        }
        ui.progress("Digitando");
        if(!current.query.equals(query) && !ui.type(current,true,query)){
            Screen fresh=ui.read();
            if(!(pkg.equals(fresh.app)&&current.window==fresh.window&&fresh.search&&current.query.equals(fresh.query)&&ui.type(fresh,true,query)))
                return "O campo de pesquisa não aceitou o texto.";
        }
        Screen edited=await(ui,1800,s->pkg.equals(s.app)&&s.search&&s.query.equals(query));
        if(edited==null)return "O texto da pesquisa não ficou como solicitado.";
        if(!contact.isEmpty()){
            ui.progress("Conferindo o contato");
            long end=ui.now()+4100;
            ui.waitMs(400);
            do{
                Screen list=ui.read();
                if(!pkg.equals(list.app)||!list.search||!query.equals(list.query))break;
                if(!list.contacts.isEmpty()){
                    ui.waitMs(190);
                    Screen settled=ui.read();
                    if(!pkg.equals(settled.app)||!settled.search||!query.equals(settled.query)
                            ||list.window!=settled.window||!list.contacts.equals(settled.contacts))continue;
                    if(list.contacts.size()>1||!sameContact(list.contacts.get(0),contact)){
                        choices=new Choices(settled,task,ui.now());
                        return list.contacts.size()==1?"Um nome parecido. Diga a primeira ou cancelar.":
                            "Encontrei "+list.contacts.size()+" opções. Qual é o número ou nome completo?";
                    }
                    if(ui.selectContact(settled,0,settled.contacts.get(0)))return null;
                    return "Não consegui tocar no contato. Confira a lista.";
                }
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
    private String searchContacts(Ui ui,Screen s,String query){
        String result=search(ui,s,query,true,"");
        if(!result.startsWith("Preenchi"))return result;
        long until=ui.now()+2700;
        do{
            ui.waitMs(180);
            Screen list=ui.read();
            if(!list.app.equals(s.app)||!list.search||!list.query.equals(query))return "A busca mudou. Parei.";
            if(!list.contacts.isEmpty()){
                Choices captured=new Choices(list,null,ui.now());
                ui.waitMs(220);
                if(!captured.valid(ui.read(),ui.now()))continue;
                choices=captured;
                return "Encontrei "+list.contacts.size()+" opções. Diga qual abrir.";
            }
        }while(ui.now()<until);
        return result;
    }
    private String message(Ui ui, Screen s, VoiceOrder o){
        if(!o.who.isEmpty() && !(s.composer && sameContact(s.title,o.who))){
            if(s.composer&&!s.draft.trim().isEmpty())
                return "Existe um rascunho nesta conversa. Mantive o texto anterior.";
            ui.progress("Procurando a conversa");
            if(ui.searchDirectory()||!WA.equals(s.app)||!ui.openFavorite(o.who)){
                String problem=search(ui,s,o.who,true,o.who,o);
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
            follow=new Follow(s,"",ui.now(),false);
            return "Conversa aberta. Qual é a mensagem?";
        }
        if(o.op==Op.CONTACT)return "Conversa aberta. Mantive o rascunho anterior.";
        String draft=o.text.isEmpty()?s.draft:o.text;
        if(draft.trim().isEmpty()){follow=new Follow(s,"",ui.now(),false);return "Qual é a mensagem?";}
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
        return "Confira o destinatário e o texto na tela. Diga confirmo o envio ou cancelar.";
    }
    public String run(VoiceOrder order, Ui ui) {
        String first = runSingle(order, ui);
        if (order.next == null || order.destructive || order.op == Op.DANGEROUS) return first;
        if (first != null && (first.startsWith("Não ") || first.startsWith("Proteção") || first.startsWith("Sem acesso")
                || first.startsWith("Dois apps") || first.startsWith("Qual ") || first.startsWith("Para quem"))) {
            return first;
        }
        Screen beforeNext=ui.read();
        if(!order.app.isEmpty()&&!order.app.equals(beforeNext.app))return "A tela mudou. Parei.";
        if(order.op==Op.LAUNCH && !first.startsWith("Aplicativo aberto."))return first;
        if(order.op==Op.TAP&&!sameSearch(awaitingQuery,beforeNext))return first;
        return run(order.next, ui);
    }
    private String runSingle(VoiceOrder order, Ui ui) {
        Choices results=choices;choices=null;
        boolean stale=expiredSelection;expiredSelection=false;
        Screen priorField=awaitingQuery;
        awaitingQuery=null;
        Follow last=follow;
        follow=null;
        Review review=pending.getAndSet(null);
        if(stale&&(order.op==Op.CHOOSE||order.op==Op.RESULT||order.op==Op.FOLLOW))
            return "A seleção expirou. Pesquise novamente.";
        if(order.op==Op.CANCEL)return "Cancelei. Nenhum novo envio.";
        if(order.destructive || order.op==Op.DANGEROUS)return "Esta ação envolve exclusão ou perda de dados. Deixei a tela sob seu controle para você concluir manualmente.";
        if(order.op==Op.HELP)return "Diga mande uma mensagem para, depois o nome, dizendo, e o texto.";
        Screen s=ui.read();
        if(results!=null && (order.op==Op.CHOOSE||order.op==Op.RESULT||order.op==Op.FOLLOW||
                order.op==Op.TAP||order.op==Op.LAUNCH))return choose(results,s,order,ui);
        if(chat(s.app)&&s.search&&!s.contacts.isEmpty()&&(order.op==Op.CHOOSE||order.op==Op.RESULT||
                (order.op==Op.TAP&&!isSearchTarget(order.text))||order.op==Op.LAUNCH)){
            return choose(new Choices(s,null,ui.now()),s,order,ui);
        }
        if(order.op==Op.CHOOSE)return "Não há opções pendentes.";
        if(order.op==Op.POINTER||order.op==Op.CLOSE_APP)return ui.local(order,s);
        if(order.op==Op.CHECK_APP){
            if(!allowed(s.app))return "Não confirmei qual aplicativo está aberto. Não vou mudar de tela.";
            return "Agora vejo "+nameOf(s)+". Não vou mudar de aplicativo.";
        }
        if(order.op==Op.FOCUS_MESSAGE){
            if(!chat(s.app)||!s.composer||s.search||s.title.isEmpty())
                return "Abra a conversa em que deseja escrever.";
            if(!ui.focusComposer(s))return "Não consegui selecionar o campo de mensagem.";
            Screen fresh=ui.read();
            if(!s.app.equals(fresh.app)||s.window!=fresh.window||!s.title.equals(fresh.title)
                    ||!fresh.composer||fresh.search||!fresh.draft.equals(s.draft))return "A tela mudou. Parei.";
            if(!fresh.draft.isEmpty())return "Campo selecionado. Mantive o rascunho anterior.";
            follow=new Follow(fresh,"",ui.now(),false);
            return "Campo selecionado. Qual é a mensagem?";
        }
        if(order.op==Op.ASK_ACTION)return "Qual botão ou campo você quer usar?";
        if(order.op==Op.FOLLOW && last==null && priorField!=null){
            if(key(order.text).matches("^(?:nao|nunca|cancela|esquece)\\b.*"))return "Cancelei.";
            if(ui.now()>=queryUntil||!sameSearch(priorField,s))
                return "A busca mudou. Diga digite e o texto.";
            if(chat(s.app))return searchContacts(ui,s,order.text);
            return search(ui,s,order.text,false,"");
        }
        if(order.op==Op.FOLLOW){
            if(last==null||!last.matches(s,ui.now())||order.text.trim().isEmpty()||order.text.length()>1200)
                return "A tela mudou ou o tempo acabou. Peça a mensagem novamente.";
            if(last.text.isEmpty())return message(ui,s,followSend(last.pkg,last.title,order.text,last.directSend));
            String name=order.text.replaceFirst("(?iu)^(?:pra|para|pro)\\s+(?:(?:o|a)\\s+)?","").replaceFirst("[.?!]+$","").trim();
            if(name.isEmpty()||name.length()>90||name.matches(".*[?:;].*"))return "Repita o pedido com o nome do contato.";
            return message(ui,s,followSend(last.pkg,name,last.text,last.directSend));
        }
        if(order.op==Op.SEND && order.app.isEmpty() && order.who.isEmpty() && !chat(s.app)
                && !order.directSend)return "Abra a conversa em que deseja escrever.";
        if((order.op==Op.CONTACT||order.op==Op.SEND)&&order.app.isEmpty()){
            if(!s.unavailable.isEmpty()&&!(s.home&&!order.who.isEmpty()))return unavailable(s);
            if(!chat(s.app)&&!s.app.isEmpty())return "Você quer abrir o WhatsApp ou o Telegram?";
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
        if(order.op==Op.TAP && !order.app.isEmpty()&&!order.app.equals(s.app))
            return "O aplicativo solicitado não está em primeiro plano.";
        if(order.op==Op.TAP && isSearchTarget(order.text))return searchBox(ui,s,false);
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
            if(order.op!=Op.OPEN && order.op!=Op.SEARCH && order.op!=Op.PLAY_QUERY && order.op!=Op.ASK_TEXT && !(YT.equals(order.app)&&order.op==Op.WRITE) && !(chat(order.app)&&(!order.who.isEmpty()||!order.text.isEmpty())))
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
            case ASK_TEXT:return YT.equals(s.app)?searchBox(ui,s,true):"Diga digite e o texto.";
            case PLAY_QUERY:
                if(!YT.equals(s.app))return "Quer que eu procure no YouTube?";
                String found=search(ui,s,order.text,true,"");
                if(!RESULTS.equals(found))return found;
                return playFirst(ui,ui.read());
            case SEARCH:return chat(s.app)?searchContacts(ui,s,order.text):search(ui,s,order.text,true,"");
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
                if(YT.equals(s.app)){
                    Screen opened=await(ui,2400,x->!YT.equals(x.app)||x.player);
                    return opened!=null&&YT.equals(opened.app)&&opened.player?
                        "Abri o "+order.index+"º resultado.":"Toquei no resultado. Não confirmei o player.";
                }
                return changed(ui,s,"Abri o "+order.index+"º resultado.");
            case DOWN:case UP:
                if(!ui.scroll(s,order.op==Op.UP))return "Não consegui rolar mais nessa direção.";
                return changed(ui,s,"A lista mudou de posição.");
            case BACK:
                return ui.back(s)?"Acionei voltar.":"Não consegui voltar.";
            case PLAY:case PAUSE:case NEXT:case PREV:
                if(!YT.equals(s.app))return "Abra o YouTube para esse comando.";
                if(order.op==Op.PLAY&&!s.player&&s.results>0&&s.searchResults)return playFirst(ui,s);
                if(order.op==Op.PLAY&&s.search&&!s.query.isEmpty()){
                    String result=submit(ui,s);
                    if(!RESULTS.equals(result))return result;
                    return playFirst(ui,ui.read());
                }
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
    private String playFirst(Ui ui, Screen results){
        if(!YT.equals(results.app)||results.search||results.results<1)
            return "Não identifiquei um vídeo nos resultados.";
        ui.progress("Abrindo o primeiro vídeo");
        if(!ui.openResult(results,1))return "O primeiro resultado mudou.";
        Screen player=await(ui,3800,x->(!x.app.isEmpty()&&!YT.equals(x.app))||x.player);
        if(player==null||!YT.equals(player.app)||!player.player)
            return "Toquei no vídeo. Não confirmei o player.";
        String state=ui.playVerified(player,Op.PLAY);
        return "started".equals(state)||"already_playing".equals(state) ?
            "Reprodução verificada." : "Abri o vídeo. Não confirmei a reprodução.";
    }
    private static String unavailable(Screen s){
        return s.unavailable.isEmpty()?"Sem acesso à janela. Abra o aplicativo por voz ou verifique o controle local.":s.unavailable;
    }
    private String changed(Ui ui,Screen initial,String ok){
        return await(ui,2100,s->s.app.equals(initial.app)&&!s.shape.isEmpty()&&!s.shape.equals(initial.shape))!=null
               ?ok:"Não confirmei mudança na tela.";
    }
}
