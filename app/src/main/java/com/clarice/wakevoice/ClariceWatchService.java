package com.clarice.wakevoice;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Toast;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static com.clarice.wakevoice.VoiceOrder.*;
import com.clarice.wakevoice.WatchFlow.Screen;

/**
 * User-directed control only. No screen polling, HTTP bridge, coordinates or stored screen text.
 * All state other than the opt-in is scoped to an explicit, time-limited voice session.
 */
public final class ClariceWatchService extends AccessibilityService {
    public static volatile ClariceWatchService instance;
    private final WatchFlow flow = new WatchFlow();
    private final AtomicLong sequence = new AtomicLong();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private static final String PREF = "watch_local_v15";

    public static boolean optedIn(Context c) {
        return c.getSharedPreferences(PREF,MODE_PRIVATE).getBoolean("on",false);
    }
    public static void enableLocal(Context c,boolean on) {
        c.getSharedPreferences(PREF,MODE_PRIVATE).edit().putBoolean("on",on).apply();
        cancel();
    }
    public static boolean isAccessibilityEnabled(Context c) {
        AccessibilityManager manager = c.getSystemService(AccessibilityManager.class);
        if(manager==null)return false;
        String name = new ComponentName(c,ClariceWatchService.class).flattenToShortString();
        for(AccessibilityServiceInfo info:manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK))
            if(name.equals(info.getId()) || (info.getResolveInfo()!=null &&
                 info.getResolveInfo().serviceInfo!=null && c.getPackageName().equals(info.getResolveInfo().serviceInfo.packageName)
                 && ClariceWatchService.class.getName().equals(info.getResolveInfo().serviceInfo.name)))return true;
        return false;
    }
    public static void cancel(){
        ClariceWatchService live=instance;
        if(live!=null){live.sequence.incrementAndGet();live.flow.clear();}
    }
    public static boolean needsReply(){ClariceWatchService live=instance;return live!=null && live.flow.needsReply();}
    public static boolean expectsName(){ClariceWatchService live=instance;return live!=null && live.flow.expectsName();}
    public static boolean reviewing(){
        ClariceWatchService live=instance;
        return live!=null && live.flow.awaiting();
    }
    @Override protected void onServiceConnected(){super.onServiceConnected();instance=this;}
    @Override public void onInterrupt(){cancel();}
    @Override public void onAccessibilityEvent(AccessibilityEvent e){
        if(e==null || e.getEventType()!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || !flow.expecting())return;
        if(e.getPackageName()!=null&&!chat(e.getPackageName().toString()))flow.clear();
    }
    private void disconnect(){
        sequence.incrementAndGet();flow.clear();
        if(instance==this)instance=null;
        main.removeCallbacksAndMessages(null);worker.shutdownNow();
    }
    @Override public boolean onUnbind(Intent i){disconnect();return super.onUnbind(i);}
    @Override public void onDestroy(){disconnect();super.onDestroy();}
    private boolean unlocked(){
        KeyguardManager lock=getSystemService(KeyguardManager.class);
        PowerManager power=getSystemService(PowerManager.class);
        AudioManager audio=getSystemService(AudioManager.class);
        return lock!=null&&!lock.isKeyguardLocked()&&power!=null&&power.isInteractive()&&
            audio!=null&&audio.getMode()!=AudioManager.MODE_IN_CALL&&audio.getMode()!=AudioManager.MODE_IN_COMMUNICATION;
    }
    public void submit(VoiceOrder order,BooleanSupplier active,Consumer<String> reply){
        final long request=sequence.incrementAndGet();
        final long limit=SystemClock.elapsedRealtime()+23000;
        if(worker.isShutdown())return;
        try{
            worker.execute(()->{
                if(request!=sequence.get())return;
                String answer;
                try{
                    UiImpl ui=new UiImpl(()->request==sequence.get()&&active.getAsBoolean()&&
                        SystemClock.elapsedRealtime()<limit);
                    ui.guard();
                    ui.progress(order.summary());
                    answer=flow.run(order,ui);
                    if(flow.expecting()){
                        main.post(()->{if(request==sequence.get()&&flow.awaiting())
                            Toast.makeText(this,"Confira o rascunho. Diga “confirmo o envio” ou “cancelar”.",Toast.LENGTH_LONG).show();});
                        main.postDelayed(()->{if(request==sequence.get())flow.clear();},30000);
                    }
                }catch(RuntimeException stopped){
                    flow.clear();
                    answer=unlocked()?"A tela mudou ou o controle foi interrompido. Confira antes de repetir.":
                            "Controle pausado durante ligação ou bloqueio de tela.";
                }
                if(request==sequence.get()&&active.getAsBoolean())reply.accept(answer);
            });
        }catch(java.util.concurrent.RejectedExecutionException stopped){flow.clear();}
    }

    // Only the three controls in our own visible test dialog, during a user-initiated run.
    private AccessibilityNodeInfo probeNode(String id,int window,UiImpl ui){
        ui.guard();
        AccessibilityNodeInfo root=getRootInActiveWindow();
        if(root==null||!getPackageName().contentEquals(str(root.getPackageName()))||
                (window!=-1&&root.getWindowId()!=window))return null;
        List<AccessibilityNodeInfo> found=root.findAccessibilityNodeInfosByViewId(getPackageName()+":id/"+id);
        return found.size()==1&&usable(found.get(0))?found.get(0):null;
    }
    public void testVisibleControls(BooleanSupplier visible,Consumer<String> done){
        cancel();
        long gen=sequence.incrementAndGet();
        long end=SystemClock.elapsedRealtime()+9500;
        worker.execute(()->{
            String problem="Não encontrei a janela de teste. Confira a acessibilidade.";
            try{
                UiImpl ui=new UiImpl(()->gen==sequence.get()&&visible.getAsBoolean()&&SystemClock.elapsedRealtime()<end);
                AccessibilityNodeInfo input=null;
                for(int i=0;i<12&&input==null;i++){ui.waitMs(145);input=probeNode("voice_probe_input",-1,ui);}
                if(input==null)throw new IllegalStateException();
                int w=input.getWindowId();
                problem="Localizei a janela. O campo de texto não respondeu.";
                if(!ui.replaceText(input,"Boa tarde, tudo bem?",w,""))throw new IllegalStateException();
                ui.waitMs(650);
                problem="A digitação funcionou. O toque não respondeu.";
                AccessibilityNodeInfo button=probeNode("voice_probe_click",w,ui);
                if(button==null||!click(button))throw new IllegalStateException();
                ui.waitMs(600);
                problem="A rolagem não respondeu.";
                AccessibilityNodeInfo scroll=probeNode("voice_probe_scroll",w,ui);
                if(scroll==null||!scroll.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
                    throw new IllegalStateException();
                ui.waitMs(720);
                problem="";
            }catch(RuntimeException stopped){/* the dialog verifies actual effects independently */}
            final String result=problem;
            main.post(()->{if(visible.getAsBoolean())done.accept(result);});
        });
    }

    private static String str(CharSequence c){return c==null?"":c.toString().trim();}
    private static String id(AccessibilityNodeInfo n){
        String v=str(n.getViewIdResourceName());return v.substring(v.lastIndexOf('/')+1);
    }
    private static boolean usable(AccessibilityNodeInfo n){
        return n!=null&&n.isVisibleToUser()&&n.isEnabled()&&!n.isPassword();
    }
    private static Rect bounds(AccessibilityNodeInfo n){Rect b=new Rect();n.getBoundsInScreen(b);return b;}
    private static AccessibilityNodeInfo clickable(AccessibilityNodeInfo n){
        for(int p=0;n!=null&&p<5;p++,n=n.getParent()){
            if(n.isPassword())return null;
            if(n.isClickable()&&usable(n))return n;
        }
        return null;
    }
    private static boolean click(AccessibilityNodeInfo n){
        AccessibilityNodeInfo button=clickable(n);
        return button!=null&&button.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }
    private static String currentText(AccessibilityNodeInfo n){
        if(n==null||(Build.VERSION.SDK_INT>=26&&n.isShowingHintText()))return "";
        return n.getText()==null?"":n.getText().toString();
    }
    private static boolean youtubeItem(String title,String rid){
        if(title.length()<4||title.matches("^(?:mais opcoes|opcoes|menu|anuncio|patrocinado|anunciante|reproduzir anuncio).*"))return false;
        return rid.matches("video_title|video_renderer|video_card|video_item|video_thumbnail|media_item_title")||
            title.matches(".*(?:visualizac|mil views| views|assistindo agora|\\d+ minutos|\\d+ segundos|\\d+ horas|\\d+ semanas|\\d+ dias|\\d+ meses|\\d+ anos|\\d+:\\d{2}).*");
    }
    static final class Page {
        final Screen screen=new Screen();
        final List<AccessibilityNodeInfo> videos=new ArrayList<>(),names=new ArrayList<>(),possibleNames=new ArrayList<>();
        final java.util.Map<AccessibilityNodeInfo,String> controls=new java.util.LinkedHashMap<>();
        AccessibilityNodeInfo search,composer,magnifier,submit,send,scrolling,focused;
        final int topLimit;
        int scrollScore,shape,searchFields,composers,senders;
        String header="",topTitle="";
        boolean unclearHeader,unclearTitle,privatePage;
        Page(int top){topLimit=top;}
        void examine(AccessibilityNodeInfo n){
            String rid=id(n);
            boolean yt=YT.equals(screen.app), messaging=chat(screen.app);
            String desc=key(str(n.getContentDescription()));
            Rect b=bounds(n);
            shape=31*shape+b.hashCode()+rid.hashCode();
            if(n.isScrollable()){
                int score=Math.max(1,b.width())*Math.max(1,b.height());
                if(score>scrollScore){scrolling=n;scrollScore=score;}
            }
            if(n.isEditable()){
                String hint=Build.VERSION.SDK_INT>=26?key(str(n.getHintText())):"";
                if(!Navigation.safeEditor(hint,desc,rid,n.getInputType())){privatePage=true;return;}
                if(n.isFocused())focused=n;
                if(Navigation.looksLikeSearch(rid,desc,hint)){
                    search=n;searchFields++;
                }else if(messaging&&Navigation.whatsappComposer(rid,hint,desc)){
                    composer=n;composers++;
                }
                return;
            }
            boolean nearTop=b.centerY()<topLimit;
            boolean contact=messaging&&Navigation.whatsappPerson(rid);
            boolean title=messaging&&Navigation.whatsappTitle(rid);
            boolean navText=!messaging||contact||title||nearTop||rid.contains("search");
            String value=navText?str(n.getText()):"";
            String label=desc.isEmpty()?key(value):desc;
            if(!messaging && (Navigation.protectedLabel(rid)||Navigation.protectedLabel(label)) && nearTop)privatePage=true;
            if(Navigation.magnifier(rid,desc)||(nearTop&&Navigation.magnifier("",value))){
                if(clickable(n)!=null){
                    if(magnifier==null||b.top<bounds(magnifier).top)magnifier=n;
                    if(rid.matches("search_go_btn|search_submit|search_button"))submit=n;
                }
            }
            if(!messaging || (nearTop && label.matches("pesquisar|buscar|search|voltar|conversas|chats|contatos|nova conversa|arquivadas"))){
                if(Navigation.safeTap(label)&&!label.matches(".*[0-9]{5,}.*")){
                    AccessibilityNodeInfo button=clickable(n);
                    if(button!=null&&!button.isEditable()&&!button.isCheckable()&&
                        (str(button.getContentDescription()).isEmpty()||Navigation.safeTap(str(button.getContentDescription()))))
                        controls.putIfAbsent(button,label);
                }
            }
            if(!messaging){
                shape=31*shape+label.hashCode();
                if(yt&&youtubeItem(label,rid)){
                    AccessibilityNodeInfo item=clickable(n);
                    if(item!=null&&!videos.contains(item))videos.add(item);
                }
                if(rid.matches("search_go_btn|search_submit")&&n.isClickable())submit=n;
                return;
            }
            if(title&&!value.isEmpty()){
                if(!header.isEmpty()&&!header.equals(value))unclearHeader=true;
                header=value;
            }
            if(nearTop&&value.length()>=2&&value.length()<90&&rid.isEmpty()
                    &&str(n.getClassName()).endsWith("TextView")&&!value.matches(".*[0-9]:[0-9].*")
                    &&!key(value).matches("(?:online|offline|digitando.*|visto .*|ultima vez.*|last seen.*|conectando.*|mensagem|pesquisar|search)")){
                if(!topTitle.isEmpty()&&!topTitle.equals(value))unclearTitle=true;
                topTitle=value;
            }
            if(contact&&!value.isEmpty())names.add(n);
            if(!nearTop&&rid.isEmpty()&&str(n.getClassName()).endsWith("TextView"))
                possibleNames.add(n);
            boolean sendId=rid.matches("send|send_button|send_message_button|send_btn|button_send|send_message");
            boolean sendLabel=desc.matches("enviar|send|enviar mensagem|send message");
            if(n.isClickable()&&!nearTop&&((sendId&&(desc.isEmpty()||sendLabel))||(rid.isEmpty()&&sendLabel))){
                send=n;senders++;
            }
        }
        void complete(){
            if(searchFields!=1)search=null;
            if(composers!=1)composer=null;
            if(senders!=1||composer==null)send=null;
            if(send!=null){
                Rect row=bounds(composer),target=bounds(send);
                if(target.bottom<row.top||target.top>row.bottom)send=null;
            }
            screen.title=unclearHeader?"":header;
            if(composer!=null&&header.isEmpty()&&!unclearTitle)screen.title=topTitle;
            screen.search=search!=null;screen.composer=composer!=null;
            screen.send=send!=null;screen.magnifier=magnifier!=null;screen.scroll=scrolling!=null;
            screen.draft=currentText(composer);screen.query=currentText(search);
            screen.focused=focused!=null;
            screen.buttons=controls.size();
            Collections.sort(videos,Comparator.comparingInt(a->bounds(a).top));
            screen.results=videos.size();screen.shape=Integer.toString(shape);
        }
    }
    static Page scan(Page p,AccessibilityNodeInfo root){
            String pkg=str(root.getPackageName());
            ArrayDeque<AccessibilityNodeInfo> queue=new ArrayDeque<>();
            queue.add(root);
            int nodes=0;
            while(!queue.isEmpty()&&nodes++<340){
                AccessibilityNodeInfo n=queue.removeFirst();
                if(!pkg.equals(str(n.getPackageName())))continue;
                if(n.isPassword()){if(n.isVisibleToUser())p.privatePage=true;continue;}
                if(usable(n))p.examine(n);
                for(int i=0;i<n.getChildCount()&&queue.size()<340;i++){
                    AccessibilityNodeInfo child=n.getChild(i);
                    if(child!=null)queue.addLast(child);
                }
            }
            if(p.privatePage){
                Page blocked=new Page(p.topLimit);
                blocked.screen.unavailable="Tela protegida. Assuma o controle para continuar.";
                return blocked;
            }
            p.complete();
            return p;
        }
    private final class UiImpl implements WatchFlow.Ui {
        final BooleanSupplier active;
        UiImpl(BooleanSupplier a){active=a;}
        void guard(){
            if(instance!=ClariceWatchService.this||!active.getAsBoolean()||!optedIn(ClariceWatchService.this)||
                    !unlocked()||Thread.currentThread().isInterrupted())throw new IllegalStateException();
        }
        private Page inspect(){
            guard();
            int top=(int)(getResources().getDisplayMetrics().density*112);
            Page p=new Page(top);
            AccessibilityNodeInfo root=getRootInActiveWindow();
            if(root==null){p.screen.unavailable="O Android ainda não mostrou a janela. Tente de novo.";return p;}
            String pkg=str(root.getPackageName());
            if(!PhoneDirectory.permitted(ClariceWatchService.this,pkg)){
                p.screen.unavailable="Abra o app desejado. Para controlar outros apps, marque o app em Testes e apps.";
                return p;
            }
            p.screen.other=!PhoneDirectory.builtIn(pkg);
            p.screen.app=pkg;p.screen.window=root.getWindowId();
            return scan(p,root);
        }
        private Page check(Screen expected){
            Page p=inspect();
            Screen s=p.screen;
            if(!s.app.equals(expected.app)||s.window!=expected.window||!s.title.equals(expected.title)
                    ||!s.query.equals(expected.query)||!s.draft.equals(expected.draft))
                throw new IllegalStateException();
            guard();
            return p;
        }
        @Override public Screen read(){return inspect().screen;}
        @Override public long now(){return SystemClock.elapsedRealtime();}
        @Override public void waitMs(long t){SystemClock.sleep(t);guard();}
        @Override public boolean launch(String app){
            guard();
            if(!PhoneDirectory.builtIn(app))return false;
            Intent i=getPackageManager().getLaunchIntentForPackage(app);
            if(i==null)return false;
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        }
        @Override public boolean openSearch(Screen s){return click(check(s).magnifier);}
        @Override public boolean type(Screen s, boolean inSearch, String text){
            Page p=check(s);
            AccessibilityNodeInfo n=inSearch?p.search:p.composer;
            if(!usable(n)||(!inSearch&&(!chat(s.app)||s.title.isEmpty()||!s.draft.isEmpty())))return false;
            return replaceText(n,text,s.window,inSearch?s.query:s.draft);
        }
        private long lastToast;
        @Override public void progress(String status){
            if(now()-lastToast<1400)return;
            lastToast=now();
            main.post(()->{
                if(active.getAsBoolean())Toast.makeText(ClariceWatchService.this,status,Toast.LENGTH_SHORT).show();
            });
        }
        @Override public boolean openFavorite(String name){
            guard();
            Intent intent=PhoneDirectory.favorite(ClariceWatchService.this,name);
            if(intent==null||!WA.equals(packageNow()))return false;
            try{startActivity(intent);return true;}
            catch(android.content.ActivityNotFoundException missing){return false;}
        }
        @Override public boolean searchVideo(Screen s,String query){
            if(!YT.equals(s.app)||query.trim().isEmpty())return false;
            check(s);
            Intent i=new Intent(Intent.ACTION_SEARCH).setPackage(YT)
                .putExtra(android.app.SearchManager.QUERY,query).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try{startActivity(i);return true;}catch(android.content.ActivityNotFoundException missing){return false;}
        }
        private String packageNow(){
            guard();
            AccessibilityNodeInfo root=getRootInActiveWindow();
            return root==null?"":str(root.getPackageName());
        }
        private String openNamed(String wanted){
            java.util.Map<String,String> labels=PhoneDirectory.installed(ClariceWatchService.this);
            String pkg=Navigation.resolve(labels,wanted);
            if(pkg==null)return "Não encontrei esse app. Diga o nome como aparece no ícone.";
            if(pkg.isEmpty())return "Dois apps têm esse nome. Abra o correto na tela.";
            Intent i=getPackageManager().getLaunchIntentForPackage(pkg);
            if(i==null)return "O Android não ofereceu uma tela de abertura.";
            guard();
            if(!pkg.equals(packageNow()))startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            long end=now()+4400;
            while(now()<end){
                if(pkg.equals(packageNow())){
                    if(PhoneDirectory.permitted(ClariceWatchService.this,pkg))return "Aplicativo aberto. Pode dar o próximo comando.";
                    if(!PhoneDirectory.selectable(pkg,labels.get(pkg)))return "Aplicativo aberto. Essa tela fica com você.";
                    return "Aplicativo aberto. Para clicar e digitar aqui, escolha esse app em Testes e apps.";
                }
                waitMs(125);
            }
            return "Pedi a abertura. Não confirmei qual aplicativo ficou na tela.";
        }
        private String internet(String query){
            if(query.isEmpty())return "O que devo pesquisar?";
            android.net.Uri url=new android.net.Uri.Builder().scheme("https").authority("www.google.com")
                .appendPath("search").appendQueryParameter("q",query).build();
            Intent open=new Intent(Intent.ACTION_VIEW,url).addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            guard();
            try{startActivity(open);return "Pedi a pesquisa ao navegador. Confira os resultados.";}
            catch(android.content.ActivityNotFoundException missing){return "Não encontrei um navegador.";}
        }
        private String writeOther(Screen s,VoiceOrder o){
            boolean searchMode=o.op==Op.SEARCH||o.op==Op.SUBMIT;
            if(searchMode&&!s.search){
                if(!s.magnifier||o.op==Op.SUBMIT||!openSearch(s))return "Não vi um campo de busca. Diga toque em pesquisar.";
                long end=now()+2500;String pkg=s.app;
                do {
                    waitMs(125);s=read();
                    if(!s.app.equals(pkg))return "A janela mudou. Parei.";
                }while(!s.search&&now()<end);
            }
            Page p=check(s);
            AccessibilityNodeInfo n=searchMode?p.search:p.focused;
            if(!usable(n)||!n.isEditable())return "Toque no campo onde quer digitar e repita o pedido.";
            if(!searchMode&&!currentText(n).trim().isEmpty())return "Já existe texto no campo. Eu preservei o conteúdo.";
            String text=o.op==Op.SUBMIT?currentText(n):o.text;
            if(text.trim().isEmpty())return "Diga o texto depois da palavra digite.";
            if(o.op!=Op.SUBMIT&&!currentText(n).equals(text)){
                if(!replaceText(n,text,s.window,currentText(n)))return "O campo não aceitou a digitação.";
                waitMs(230);
            }
            Page after=inspect();
            if(!after.screen.app.equals(s.app)||s.window!=after.screen.window)return "A janela mudou. Confira o texto.";
            n=searchMode?after.search:after.focused;
            if(!usable(n)||!text.equals(currentText(n)))return "Não confirmei o texto no campo. Confira a tela.";
            if(!searchMode)return "Texto digitado no campo selecionado.";
            guard();
            if(Build.VERSION.SDK_INT>=30 && n.isFocused() &&
                n.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER)
                && n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId()))
                return "Acionei a pesquisa. Confira o resultado.";
            return "Preenchi a busca. Confirme a pesquisa no teclado.";
        }
        @Override public String local(VoiceOrder o,Screen s){
            guard();
            if(o.op==Op.LAUNCH)return openNamed(o.text);
            if(o.op==Op.INTERNET)return internet(o.text);
            if(o.op==Op.HOME)return performGlobalAction(GLOBAL_ACTION_HOME)?"Acionei a tela inicial.":"Não consegui voltar ao início.";
            if(!PhoneDirectory.permitted(ClariceWatchService.this,s.app))return "O app não está autorizado.";
            if(o.op==Op.READ)return "Vejo "+s.buttons+" controles por nome."+
                (s.focused?" Um campo está selecionado.":"")+(s.scroll?" Há uma área de rolagem.":"");
            if(s.other&&(o.op==Op.WRITE||o.op==Op.SEARCH||o.op==Op.SUBMIT))return writeOther(s,o);
            Page p=check(s);
            if(o.op==Op.LIST){
                StringBuilder text=new StringBuilder();
                for(String label:new java.util.LinkedHashSet<>(p.controls.values())){
                    if(text.length()+label.length()>110)break;
                    if(text.length()>0)text.append(" • ");
                    text.append(label);
                }
                if(text.length()==0)return "Não localizei botões com nomes legíveis.";
                final String labels=text.toString();
                main.post(()->{if(active.getAsBoolean() && unlocked())Toast.makeText(ClariceWatchService.this,labels,Toast.LENGTH_LONG).show();});
                return "Veja os nomes na tela. Diga toque em, seguido do nome.";
            }
            if(o.op!=Op.TAP||!Navigation.safeTap(o.text))return "Esse botão exige sua ação direta. Para mensagens, peça enviar.";
            AccessibilityNodeInfo found=null;
            for(java.util.Map.Entry<AccessibilityNodeInfo,String> item:p.controls.entrySet()){
                if(!sameLabel(item.getValue(),o.text))continue;
                if(found!=null)return "Existe mais de um botão com esse nome. Escolha na tela.";
                found=item.getKey();
            }
            if(found==null)return "Não vi um botão com esse nome. Diga mostre os botões.";
            Page fresh=check(s);
            if(!sameLabel(o.text,fresh.controls.getOrDefault(found,"")))return "O botão mudou. Parei.";
            guard();
            if(!found.refresh()||!usable(found)||found.getWindowId()!=s.window||!found.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                return "O botão não aceitou o toque.";
            waitMs(300);
            Screen after=read();
            return !s.app.equals(after.app)||!s.shape.equals(after.shape)?"Toque realizado. A tela mudou.":"Toque aceito. Confira se a tela mudou.";
        }
        private boolean replaceText(AccessibilityNodeInfo n,String text,int window,String expected){
            guard();
            if(!n.isFocused())n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            Bundle args=new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,text);
            guard();
            return n.refresh()&&usable(n)&&n.isEditable()&&n.getWindowId()==window
                    &&str(n.getPackageName()).equals(packageNow())&&currentText(n).equals(expected)
                    &&n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args);
        }
        @Override public boolean submitSearch(Screen s){
            if(!YT.equals(s.app))return false;
            Page p=check(s);
            if(!usable(p.search))return false;
            if(Build.VERSION.SDK_INT>=30&&p.search.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER))
                return p.search.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
            if(usable(p.submit)&&!p.submit.equals(p.search)&&!p.submit.equals(p.search.getParent()))
                return click(p.submit);
            // No submission has been attempted. Hand off the same visible query to YouTube.
            Intent i=new Intent(Intent.ACTION_SEARCH).setPackage(YT).putExtra(android.app.SearchManager.QUERY,s.query)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try{startActivity(i);return true;}catch(android.content.ActivityNotFoundException e){return false;}
        }
        @Override public int openContact(Screen s,String name){
            if(!chat(s.app)||!s.search||!key(name).equals(key(s.query)))return 0;
            Page p=check(s);
            List<AccessibilityNodeInfo> matches=new ArrayList<>();
            List<AccessibilityNodeInfo> candidates=p.names.isEmpty()?p.possibleNames:p.names;
            for(AccessibilityNodeInfo n:candidates){
                if(!sameContact(str(n.getText()),name))continue;
                AccessibilityNodeInfo row=clickable(n);
                if(row!=null&&!matches.contains(row))matches.add(row);
            }
            guard();
            if(matches.size()>1)return -1;
            return matches.size()==1&&click(matches.get(0))?1:0;
        }
        @Override public boolean sendChecked(Screen s){
            if(!chat(s.app)||s.title.isEmpty()||s.draft.isEmpty()||s.search||!s.composer||!s.send)return false;
            Page p=check(s);
            if(!p.screen.composer||p.screen.search||!p.screen.send)return false;
            guard();
            return p.send.refresh() && usable(p.send) && p.send.getWindowId()==s.window
                    && p.send.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }
        @Override public boolean openResult(Screen s,int i){
            if(!YT.equals(s.app)||s.search||i<1)return false;
            Page p=check(s);
            return s.shape.equals(p.screen.shape)&&i<=p.videos.size()&&click(p.videos.get(i-1));
        }
        @Override public boolean scroll(Screen s,boolean up){
            AccessibilityNodeInfo n=check(s).scrolling;
            return usable(n)&&n.performAction(up?AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD:AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
        }
        @Override public boolean back(Screen s){check(s);return performGlobalAction(GLOBAL_ACTION_BACK);}
        @Override public boolean play(Screen s,Op op){
            if(!YT.equals(s.app))return false;
            check(s);
            int code;
            switch(op){
                case PLAY:code=KeyEvent.KEYCODE_MEDIA_PLAY;break;
                case PAUSE:code=KeyEvent.KEYCODE_MEDIA_PAUSE;break;
                case NEXT:code=KeyEvent.KEYCODE_MEDIA_NEXT;break;
                case PREV:code=KeyEvent.KEYCODE_MEDIA_PREVIOUS;break;
                default:return false;
            }
            AudioManager a=getSystemService(AudioManager.class);
            if(a==null)return false;
            a.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,code));
            a.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,code));
            return true;
        }
    }
}
