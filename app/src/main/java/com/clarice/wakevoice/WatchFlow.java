package com.clarice.wakevoice;

import static com.clarice.wakevoice.VoiceOrder.*;

/** One in-memory conversation. Each step re-reads the visible window before acting. */
public final class WatchFlow {
    public static final class Screen {
        public String app = "", title = "", draft = "", query = "", shape = "";
        public int window, results;
        public boolean search, magnifier, composer, send, scroll;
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
    }
    private static final class Review {
        final String title, draft;
        final int window;
        final long until;
        Review(Screen s, long t){title=s.title; draft=s.draft; window=s.window; until=t+30000;}
        boolean matches(Screen s,long t) {
            return t<until && s.window==window && WA.equals(s.app) && s.composer && s.send
                && !title.isEmpty() && title.equals(s.title) && !draft.trim().isEmpty() && draft.equals(s.draft);
        }
    }
    private final java.util.concurrent.atomic.AtomicReference<Review> pending = new java.util.concurrent.atomic.AtomicReference<>();
    public void clear(){pending.set(null);}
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
    private static String nameOf(Screen s){return WA.equals(s.app)?"WhatsApp":"YouTube";}
    private static boolean allowed(String s){return WA.equals(s)||YT.equals(s);}
    private static String describe(Screen s) {
        if(!allowed(s.app))return "Não vejo uma janela disponível do YouTube ou WhatsApp.";
        String part = s.composer?"a conversa com campo de mensagem":s.search?"o campo de pesquisa":
            s.results>0?s.results+" opções de vídeo na tela":s.magnifier?"o botão de pesquisa":
            s.scroll?"uma lista que pode rolar":"a janela, sem controles reconhecíveis";
        return "No "+nameOf(s)+" vejo "+part+".";
    }
    private String submit(Ui ui, Screen s) {
        if(s.query.trim().isEmpty())return "Qual vídeo devo pesquisar?";
        if(!ui.submitSearch(s)) return "Preenchi a pesquisa. Não encontrei como confirmar nesse teclado.";
        Screen result=await(ui,4000,x->YT.equals(x.app) && !x.search && x.results>0);
        return result!=null ? "Vejo os resultados no YouTube." : "Pedi a busca. Não consegui conferir os resultados.";
    }
    private String search(Ui ui, Screen current, String query, boolean runSearch, String contact) {
        if(query.trim().isEmpty())return "O que devo pesquisar?";
        String pkg=current.app;
        if(!current.search && WA.equals(pkg) && current.composer){
            if(!current.draft.trim().isEmpty())return "Existe um rascunho nesta conversa. Abra a lista de contatos primeiro.";
            if(!ui.back(current))return "Abra a lista de conversas do WhatsApp.";
            current=await(ui,2400,s->WA.equals(s.app)&&!s.composer&&(s.magnifier||s.search));
            if(current==null)return "Não encontrei a lista de conversas. Deixei a tela como está.";
        }
        if(!current.search){
            if(!ui.openSearch(current))return "Não localizei a lupa. Abra a busca e repita o pedido.";
            current=await(ui,3000,s->pkg.equals(s.app)&&s.search);
            if(current==null)return "A busca não apareceu. Não digitei em outro campo.";
        }
        if(!current.query.equals(query) && !ui.type(current,true,query))
            return "Não consegui preencher o campo de pesquisa.";
        Screen edited=await(ui,1800,s->pkg.equals(s.app)&&s.search&&s.query.equals(query));
        if(edited==null)return "O texto da pesquisa não ficou como solicitado.";
        if(!contact.isEmpty()){
            long end=ui.now()+3300;
            ui.waitMs(400);
            do{
                Screen list=ui.read();
                if(!WA.equals(list.app)||!list.search||!query.equals(list.query))break;
                int choice=ui.openContact(list, contact);
                if(choice>0)return null;
                if(choice<0)return "Encontrei mais de uma correspondência. Abra a conversa correta e diga o texto.";
                ui.waitMs(180);
            }while(ui.now()<end);
            return "Não identifiquei um contato único com esse nome. Abra a conversa e diga o texto.";
        }
        if(!runSearch)return "Texto digitado na pesquisa.";
        if(YT.equals(pkg))return submit(ui,edited);
        return "Preenchi a busca do WhatsApp. Confira a lista.";
    }
    private String message(Ui ui, Screen s, VoiceOrder o){
        if(!o.who.isEmpty() && !(s.composer && key(s.title).equals(key(o.who)))){
            String problem=search(ui,s,o.who,true,o.who);
            if(problem!=null)return problem;
            s=await(ui,3000,x->WA.equals(x.app)&&x.composer&&key(x.title).equals(key(o.who)));
        }
        if(s==null||!WA.equals(s.app)||!s.composer||s.title.trim().isEmpty())
            return "Não confirmei a conversa. Abra o contato desejado no WhatsApp.";
        if(!o.who.isEmpty()&&!key(s.title).equals(key(o.who)))return "O nome da conversa é diferente. Parei.";
        if(o.op==Op.CONTACT)return "Conversa aberta. Diga digite, seguido do texto.";
        String draft=o.text.isEmpty()?s.draft:o.text;
        if(draft.trim().isEmpty())return "Qual mensagem? Diga digite, seguido do texto.";
        if(!s.draft.equals(draft)){
            if(!s.draft.trim().isEmpty())return "Já existe um rascunho. Mantive o texto anterior.";
            if(!ui.type(s,false,draft))return "Não consegui preencher a mensagem.";
        }
        String title=s.title;
        int w=s.window;
        Screen ready=await(ui,2200,x->WA.equals(x.app)&&x.window==w&&x.composer&&title.equals(x.title)
            && draft.equals(x.draft)&&(o.op!=Op.SEND||x.send));
        if(ready==null)return "Confira o texto e a conversa na tela. Não enviei.";
        if(o.op==Op.WRITE)return "Rascunho pronto. Para pedir o envio, diga enviar.";
        pending.set(new Review(ready,ui.now()));
        return "Confira o destinatário e o texto na tela. Confirme o envio ou diga cancelar.";
    }
    public String run(VoiceOrder order, Ui ui) {
        Review review=pending.getAndSet(null);
        if(order.op==Op.CANCEL)return "Cancelei. Nenhum novo envio.";
        if(order.op==Op.HELP)return "Diga mande uma mensagem para, depois o nome, dizendo, e o texto.";
        Screen s=ui.read();
        if(order.op==Op.CONFIRM){
            if(review==null||!review.matches(s,ui.now()))return "Sem envio válido para confirmar. Confira a conversa e peça enviar novamente.";
            if(!ui.sendChecked(s))return "Não confirmei o botão Enviar. Não vou repetir.";
            Screen after=await(ui,2200,x->WA.equals(x.app)&&x.composer&&x.window==review.window
                &&x.title.equals(review.title)&&x.draft.isEmpty());
            return after==null?"Toquei em enviar. Confira o resultado, não vou repetir."
                              :"Toquei em enviar e o campo ficou vazio. Confira a entrega no WhatsApp.";
        }
        if(order.op==Op.READ)return describe(s);
        if(!order.app.isEmpty()&&!order.app.equals(s.app)){
            if(order.op!=Op.OPEN && order.op!=Op.SEARCH && !(WA.equals(order.app)&&!order.who.isEmpty()))
                return "Abra o aplicativo desejado primeiro.";
            if(!ui.launch(order.app))return "Não consegui abrir esse aplicativo.";
            s=await(ui,4800,x->order.app.equals(x.app) && (x.composer||x.search||x.magnifier||x.scroll||x.results>0));
            if(s==null)return "Não consegui confirmar a janela do aplicativo. Verifique a tela.";
        }
        if(!allowed(s.app))return "Abra o YouTube ou WhatsApp e repita o comando.";
        switch(order.op) {
            case OPEN:return nameOf(s)+" aberto.";
            case SEARCH:return search(ui,s,order.text,true,"");
            case SUBMIT:return YT.equals(s.app)&&s.search?submit(ui,s):"Diga pesquisar, seguido do que procura.";
            case WRITE:
                if(s.search||YT.equals(s.app))return search(ui,s,order.text,false,"");
                return message(ui,s,order);
            case SEND:case CONTACT:return message(ui,s,order);
            case RESULT:
                if(s.search||order.index>s.results)return "Não vejo esse resultado de vídeo na tela.";
                if(!ui.openResult(s,order.index))return "O vídeo não está mais disponível nessa posição.";
                return changed(ui,s,"A tela mudou. Confira o vídeo.");
            case DOWN:case UP:
                if(!ui.scroll(s,order.op==Op.UP))return "Não consegui rolar mais nessa direção.";
                return changed(ui,s,"A lista mudou de posição.");
            case BACK:
                return ui.back(s)?"Acionei voltar.":"Não consegui voltar.";
            case PLAY:case PAUSE:case NEXT:case PREV:
                if(!YT.equals(s.app))return "Abra o YouTube para esse comando.";
                return ui.play(s,order.op)?"Acionei o controle do vídeo.":"Não localizei o controle do vídeo.";
            default:return "Não executei essa ação.";
        }
    }
    private String changed(Ui ui,Screen initial,String ok){
        return await(ui,2100,s->s.app.equals(initial.app)&&!s.shape.isEmpty()&&!s.shape.equals(initial.shape))!=null
               ?ok:"Não confirmei mudança na tela.";
    }
}
