package com.clarice.wakevoice;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Path;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static com.clarice.wakevoice.VoiceOrder.*;
import com.clarice.wakevoice.WatchFlow.Screen;

/**
 * User-directed local accessibility controller (Eyes, Feet, Hands, Fingers).
 * Non-blocking JarvisOverlay shows live status & target element highlight.
 */
public final class ClariceWatchService extends AccessibilityService {
    public static volatile ClariceWatchService instance;
    private final WatchFlow flow = new WatchFlow();
    private final AtomicLong sequence = new AtomicLong();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile JarvisOverlay overlay;
    private final VoicePointer pointer=new VoicePointer();
    static boolean pointerActive(){ClariceWatchService l=instance;return l!=null&&l.pointer.visible();}
    static boolean pinned(){ClariceWatchService l=instance;return l!=null&&!l.pinnedApp.isEmpty();}
    private void dropPointer(){
        pointer.clear();
        if(overlay!=null)overlay.position(-1,-1);
    }
    private volatile String sessionApp="";
    private volatile String pinnedApp="";
    static boolean inMessenger(){
        ClariceWatchService l=instance;return l!=null && chat(l.foreground());
    }
    static boolean hasChoice(){
        ClariceWatchService l=instance;return l!=null && l.flow.choosing();
    }
    private volatile long actionToken;
    private volatile long searchWindowUntil;
    private volatile boolean hasSearchResults;
    public static boolean runningAction(){
        ClariceWatchService l=instance;
        return l!=null && l.actionToken!=0 && l.actionToken==l.sequence.get();
    }
    public static boolean queryDue(){
        ClariceWatchService l=instance;
        return l!=null && l.flow.needsQuery(SystemClock.elapsedRealtime()) && l.unlocked() && (YT.equals(l.foreground())||chat(l.foreground()));
    }
    public static void forgetContext(){
        ClariceWatchService l=instance;
        if(l!=null){l.dropPointer();l.sessionApp="";l.pinnedApp="";l.hasSearchResults=false;l.searchWindowUntil=0;}
    }
    private String foreground(){
        try{
            if(!unlocked()||!optedIn(this))return "";
            AccessibilityNodeInfo r=getRootInActiveWindow();
            String pkg=r==null?"":str(r.getPackageName());
            return PhoneDirectory.permitted(this,pkg)?pkg:"";
        }catch(RuntimeException ignored){return "";}
    }
    // Process-local comparison only. No UI contents or window ids go into reports.
    static String windowToken(){
        ClariceWatchService l=instance;
        if(l==null||!optedIn(l)||!l.unlocked())return "";
        try{
            AccessibilityNodeInfo r=l.getRootInActiveWindow();
            return r==null?"":str(r.getPackageName())+"#"+r.getWindowId();
        }catch(RuntimeException ignored){return "";}
    }
    public static String activePackage(){
        ClariceWatchService l=instance;
        return l==null?"":l.foreground();
    }
    public static void showVoiceState(String status){
        ClariceWatchService l=instance;
        if(l==null||l.overlay==null)return;
        if(status.isEmpty()||!optedIn(l)||!l.unlocked()){l.overlay.hide();return;}
        if(!runningAction())l.overlay.show(status,null);
    }
    private static boolean usesCurrentApp(VoiceOrder o){
        switch(o.op){
            case OPEN: case CLOSE_APP: case LAUNCH: case HOME: case PREV_APP: case INTERNET:
            case READ: case CHECK_APP: case CANCEL: case DANGEROUS: return false;
            default: return o.app.isEmpty();
        }
    }
    private volatile String currentPkg = "";
    private volatile String previousPkg = "";
    private static final String PREF = "watch_local_v15";

    public static boolean optedIn(Context c) {
        return c.getSharedPreferences(PREF,MODE_PRIVATE).getBoolean("on",false);
    }
    public static void enableLocal(Context c,boolean on) {
        c.getSharedPreferences(PREF,MODE_PRIVATE).edit().putBoolean("on",on).apply();
        cancel();forgetContext();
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
        if(live!=null){
            live.sequence.incrementAndGet();
            live.flow.clear();
            live.dropPointer();
            if(live.overlay!=null)live.overlay.hide();
        }
    }
    public static boolean needsReply(){ClariceWatchService live=instance;return live!=null && live.flow.needsReply();}
    public static boolean expectsName(){ClariceWatchService live=instance;return live!=null && live.flow.expectsName();}
    public static boolean reviewing(){
        ClariceWatchService live=instance;
        return live!=null && live.flow.awaiting();
    }
    public static String describeCurrentScreenBrief(Context c) {
        ClariceWatchService live = instance;
        if (live == null) return "";
        try {
            AccessibilityNodeInfo root = live.getRootInActiveWindow();
            if (root == null) return "";
            String pkg = str(root.getPackageName());
            if (!live.unlocked() || !optedIn(c) || !PhoneDirectory.permitted(c,pkg)) return "";
            int top = (int)(c.getResources().getDisplayMetrics().density * 112);
            Page p = new Page(top);
            p.screen.app = pkg;
            p.screen.window = root.getWindowId();
            p = scan(p, root);
            if(p.privatePage||!p.screen.unavailable.isEmpty())return "";
            // Capabilities and package only. Never send screen text, titles or button labels to chat.
            return "Wake Voice Android. Controle local ativo em "+pkg+". Busca="+
                (p.screen.search||p.screen.magnifier)+", rolagem="+p.screen.scroll+
                ", campo="+p.screen.focused+", resultados="+p.screen.results+
                ". O APK pode tocar, digitar e navegar por ordens de voz. "
                +"Só confirme uma execução quando houver resultado do controlador.";
        } catch (Exception ignored) {
            return "";
        }
    }

    @Override protected void onServiceConnected(){
        super.onServiceConnected();
        instance=this;
        overlay=new JarvisOverlay(this);
    }
    @Override public void onInterrupt(){cancel();}
    @Override public void onAccessibilityEvent(AccessibilityEvent e){
        if(e==null)return;
        if(e.getEventType()==AccessibilityEvent.TYPE_VIEW_SCROLLED&&flow.choosing()&&!runningAction()
                &&chat(str(e.getPackageName()))){
            flow.invalidateChoices();
            if(overlay!=null)overlay.choices(Collections.emptyList());
        }
        if(e.getEventType()==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED){
            CharSequence pChar=e.getPackageName();
            if(pChar!=null){
                String nextPkg=pChar.toString();
                if(!nextPkg.isEmpty()&&!nextPkg.equals(currentPkg)&&!"com.android.systemui".equals(nextPkg)){
                    if(!nextPkg.contains("inputmethod")&&!nextPkg.equals(getPackageName())&&overlay!=null)
                        overlay.choices(Collections.emptyList());
                    if(!currentPkg.isEmpty()&&!getPackageName().equals(currentPkg)) previousPkg=currentPkg;
                    currentPkg=nextPkg;
                    if(!nextPkg.contains("inputmethod")&&!nextPkg.equals(getPackageName())
                            && !sessionApp.isEmpty()&&!nextPkg.equals(sessionApp))dropPointer();
                }
                if(!nextPkg.equals(YT) && !Navigation.restrictedApp(nextPkg,"")
                    && !nextPkg.equals(getPackageName()) && !nextPkg.contains("inputmethod")){
                    searchWindowUntil=0; hasSearchResults=false;
                }
                if(nextPkg.matches(".*(?:launcher|quickstep).*")&&!runningAction()){
                    pinnedApp="";sessionApp="";flow.clear();dropPointer();
                }
                if(flow.expecting() && !chat(nextPkg) && !nextPkg.equals(getPackageName()) && !Navigation.restrictedApp(nextPkg,"")) flow.clear();
            }
        }
    }
    private void disconnect(){
        sequence.incrementAndGet();flow.clear();
        if(overlay!=null){overlay.destroy();overlay=null;}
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
        actionToken=request;
        final String atDispatch=foreground();
        final long limit=SystemClock.elapsedRealtime()+22000;
        if(worker.isShutdown())return;
        try{
            worker.execute(()->{
                if(request!=sequence.get())return;
                String answer;
                try{
                    UiImpl ui=new UiImpl(()->request==sequence.get()&&active.getAsBoolean()&&
                        SystemClock.elapsedRealtime()<limit);
                    ui.guard();
                    if(overlay!=null)overlay.choices(Collections.emptyList());
                    String visible=foreground();
                    if(!Navigation.inScope(order,pinnedApp,visible)){
                        flow.clear();
                        answer="Mantive o aplicativo atual. Para trocar, diga fechar aplicativo.";
                    }else if(usesCurrentApp(order)&&((!sessionApp.isEmpty()&&!sessionApp.equals(visible))
                            ||(!atDispatch.isEmpty()&&!atDispatch.equals(visible)))){
                        flow.clear();
                        answer="A tela mudou. Qual aplicativo devo usar?";
                    }else{
                        ui.progress(order.summary());
                        answer=flow.run(order,ui);
                    }
                    if(request==sequence.get()){
                        String after=foreground();
                        if((order.op==Op.HOME&&answer.startsWith("Acionei"))||(order.op==Op.CLOSE_APP&&answer.startsWith("Pedi"))
                                ||(order.op==Op.PREV_APP&&answer.startsWith("Voltei"))){
                            pinnedApp="";sessionApp="";dropPointer();
                        }else if(!after.isEmpty()&&((order.op==Op.OPEN&&order.app.equals(after))
                                ||(order.op==Op.LAUNCH&&answer.startsWith("Aplicativo aberto."))
                                ||(!order.app.isEmpty()&&order.app.equals(after)&&pinnedApp.isEmpty())
                                ||(order.app.isEmpty()&&chat(after)&&pinnedApp.isEmpty()))){
                            if(order.op!=Op.POINTER&&!pinnedApp.equals(after))dropPointer();
                            pinnedApp=after;
                            sessionApp=after;
                        }else if(pinnedApp.isEmpty())sessionApp=after;
                    }
                    if(flow.choosing()&&request==sequence.get()&&overlay!=null){
                        Page list=ui.inspect();
                        if(flow.matchesChoices(list.screen,ui.now())){
                            List<Rect> labels=new ArrayList<>();
                            for(AccessibilityNodeInfo row:list.contactRows)labels.add(bounds(row));
                            overlay.choices(labels);
                        }
                    }
                    if(flow.expecting()){
                        main.post(()->{if(request==sequence.get()&&flow.awaiting())
                            Toast.makeText(this,"Confira o rascunho. Diga “confirmo o envio” ou “cancelar”.",Toast.LENGTH_LONG).show();});
                        main.postDelayed(()->{if(request==sequence.get())flow.expire();},30000);
                    }
                }catch(RuntimeException stopped){
                    flow.clear();
                    answer=unlocked()?"A tela mudou ou o controle foi interrompido. Confira antes de repetir.":
                            "Controle pausado durante ligação ou bloqueio de tela.";
                } finally {
                    if(actionToken==request)actionToken=0;
                    if (overlay != null) {
                        main.postDelayed(() -> {
                            if (request == sequence.get() && overlay != null && !WakeWordService.Companion.isWatchAuthorized()) overlay.hide();
                        }, 1400L);
                    }
                }
                if(request==sequence.get()&&active.getAsBoolean())reply.accept(answer);
            });
        }catch(java.util.concurrent.RejectedExecutionException stopped){actionToken=0;flow.clear();}
    }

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
                if(button==null||!clickNode(button))throw new IllegalStateException();
                ui.waitMs(600);
                problem="A rolagem não respondeu.";
                AccessibilityNodeInfo scroll=probeNode("voice_probe_scroll",w,ui);
                if(scroll==null||!scroll.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
                    throw new IllegalStateException();
                ui.waitMs(720);
                problem="";
            }catch(RuntimeException stopped){/* verified independently */}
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
        for(int p=0;n!=null&&p<6;p++,n=n.getParent()){
            if(n.isPassword())return null;
            if(n.isClickable()&&usable(n))return n;
        }
        return null;
    }
    private static boolean clickNode(AccessibilityNodeInfo n){
        AccessibilityNodeInfo button=clickable(n);
        return button!=null&&button.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }
    private boolean tapBoundsFallback(AccessibilityNodeInfo n) {
        if (n == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false;
        Rect r = bounds(n);
        if (r.isEmpty() || r.width() <= 2 || r.height() <= 2) return false;
        return tapAt(r.centerX(),r.centerY());
    }
    private boolean tapAt(int x,int y){
        Path path = new Path();
        path.moveTo(x,y);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 55))
                .build();
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean ok = new AtomicBoolean(false);
        boolean dispatched = dispatchGesture(gesture, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription gestureDescription) {
                ok.set(true);
                latch.countDown();
            }
            @Override public void onCancelled(GestureDescription gestureDescription) {
                latch.countDown();
            }
        }, main);
        if (!dispatched) return false;
        try { latch.await(1100, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
        return ok.get();
    }
    private boolean clickSmart(AccessibilityNodeInfo n, String label) {
        if(n==null||!n.refresh()||!usable(n)||!unlocked())return false;
        AccessibilityNodeInfo owner=getRootInActiveWindow();
        if(owner==null||owner.getWindowId()!=n.getWindowId()||!str(owner.getPackageName()).equals(str(n.getPackageName())))return false;
        Rect r = bounds(n);
        if (overlay != null && !r.isEmpty()) overlay.show(label, r);
        if (clickNode(n)) return true;
        if(!n.refresh()||!usable(n)||!r.equals(bounds(n))||!unlocked()||!runningAction())return false;
        AccessibilityNodeInfo latest=getRootInActiveWindow();
        return latest!=null&&latest.getWindowId()==n.getWindowId()
            &&str(latest.getPackageName()).equals(str(n.getPackageName()))&&tapBoundsFallback(n);
    }
    private static String currentText(AccessibilityNodeInfo n){
        if(n==null||(Build.VERSION.SDK_INT>=26&&n.isShowingHintText()))return "";
        return n.getText()==null?"":n.getText().toString();
    }
    private static boolean youtubeItem(String title,String rid){
        if(title.length()<4 || Navigation.isAdLabel(title)) return false;
        if(title.matches("^(?:mais opcoes|opcoes|menu|shorts|inscrever-se|gostei|nao gostei|compartilhar).*"))return false;
        return rid.matches("video_title|video_renderer|video_card|video_item|video_thumbnail|media_item_title|title")||
            title.matches(".*(?:visualizac|mil views| views|assistindo agora|\\d+ minutos|\\d+ segundos|\\d+ horas|\\d+ semanas|\\d+ dias|\\d+ meses|\\d+ anos|\\d+:\\d{2}).*");
    }
    static final class Page {
        final Screen screen=new Screen();
        final List<AccessibilityNodeInfo> videos=new ArrayList<>(), listItems=new ArrayList<>(),
            names=new ArrayList<>(), possibleNames=new ArrayList<>();
        final java.util.Map<AccessibilityNodeInfo,String> controls=new java.util.LinkedHashMap<>();
        final List<AccessibilityNodeInfo> contactRows=new ArrayList<>();
        final java.util.TreeMap<Integer,Boolean> sections=new java.util.TreeMap<>();
        AccessibilityNodeInfo newChat;
        final List<AccessibilityNodeInfo> pointerTargets=new ArrayList<>();
        final List<String> visibleSnippets=new ArrayList<>();
        AccessibilityNodeInfo search,composer,magnifier,submit,send,scrolling,focused,firstEditable;
        AccessibilityNodeInfo playerPlay,playerPause,playerNext,playerPrev,playerSurface;
        final int topLimit;
        int scrollScore,shape,searchFields,composers,senders,editablesCount;
        String header="",topTitle="";
        boolean unclearHeader,unclearTitle,privatePage,hasPriceCue;
        boolean searchTransition;
        AccessibilityNodeInfo topEditor;
        Page(int top){topLimit=top;}
        void examine(AccessibilityNodeInfo n){
            String rid=id(n);
            boolean yt=YT.equals(screen.app), messaging=chat(screen.app);
            String desc=key(str(n.getContentDescription()));
            Rect b=bounds(n);
            shape=31*shape+b.hashCode()+rid.hashCode();
            if(n.isClickable()||n.isEditable())pointerTargets.add(n);
            if(n.isScrollable()){
                int score=Math.max(1,b.width())*Math.max(1,b.height());
                if(score>scrollScore){scrolling=n;scrollScore=score;}
            }
            if(n.isEditable() || (yt && n.getActionList().contains(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT))){
                String hint=Build.VERSION.SDK_INT>=26?key(str(n.getHintText())):"";
                if(!Navigation.safeEditor(hint,desc,rid,n.getInputType())){privatePage=true;return;}
                editablesCount++;
                if(firstEditable==null)firstEditable=n;
                if(n.isFocused())focused=n;
                if(yt&&b.centerY()<topLimit*1.45 && (n.isFocused()||searchTransition)
                        && !rid.contains("comment")&&!hint.contains("coment")&&!desc.contains("coment"))topEditor=n;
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
            if(messaging){
                Boolean group=Navigation.contactSection(str(n.getText()));
                if(group!=null&&clickable(n)==null)sections.put(b.centerY(),group);
                if(desc.matches("nova conversa|iniciar conversa|new chat|new conversation")&&clickable(n)!=null)newChat=n;
            }
            boolean navText=!messaging||contact||title||nearTop||rid.contains("search");
            String value=navText?str(n.getText()):"";
            String label=desc.isEmpty()?key(value):desc;
            if(!messaging && (Navigation.protectedLabel(rid)||Navigation.protectedLabel(label)) && nearTop)privatePage=true;
            if(!messaging && Navigation.hasPriceOrOrderCue(value+" "+desc)) hasPriceCue=true;
            if(!messaging && visibleSnippets.size()<8 && !value.isEmpty() && value.length()<=80 && !Navigation.protectedLabel(value)){
                if(!visibleSnippets.contains(value))visibleSnippets.add(value);
            }
            if(Navigation.magnifier(rid,desc)||(nearTop&&Navigation.magnifier("",value))){
                if(clickable(n)!=null || (yt&&nearTop&&Navigation.magnifier("",desc))){
                    if(magnifier==null||b.top<bounds(magnifier).top)magnifier=n;
                    if(rid.matches("search_go_btn|search_submit|search_button"))submit=n;
                }
            }
            if(yt){
                if(Navigation.isPlayerPlayControl(rid,desc)&&clickable(n)!=null)playerPlay=n;
                if(Navigation.isPlayerPauseControl(rid,desc)&&clickable(n)!=null)playerPause=n;
                if(Navigation.isPlayerNextControl(rid,desc)&&clickable(n)!=null)playerNext=n;
                if(Navigation.isPlayerPrevControl(rid,desc)&&clickable(n)!=null)playerPrev=n;
                if((rid.contains("watch_player")||rid.contains("player_view")||desc.contains("player de video"))&&n.isClickable())
                    playerSurface=n;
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
                } else if (!yt && b.top > topLimit && !label.isEmpty() && label.length() >= 4 && !Navigation.isAdLabel(label)) {
                    AccessibilityNodeInfo item=clickable(n);
                    if(item!=null && Navigation.safeTap(label) && !listItems.contains(item)) listItems.add(item);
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
            if(!nearTop&&messaging&&!contact&&str(n.getClassName()).endsWith("TextView"))
                possibleNames.add(n);
            boolean sendId=rid.matches("send|send_button|send_message_button|send_btn|button_send|send_message");
            boolean sendLabel=desc.matches("enviar|send|enviar mensagem|send message");
            if(n.isClickable()&&!nearTop&&((sendId&&(desc.isEmpty()||sendLabel))||(rid.isEmpty()&&sendLabel))){
                send=n;senders++;
            }
        }
        private void collectRows(){
            if(!screen.search||screen.composer||screen.query.isEmpty())return;
            // Order by geometry, not traversal. Only the first label of a row can be a name.
            List<AccessibilityNodeInfo> candidates=new ArrayList<>(names);
            candidates.addAll(possibleNames);
            Collections.sort(candidates,Comparator.comparingInt(n->bounds(n).top));
            java.util.Set<AccessibilityNodeInfo> seen=new java.util.HashSet<>();
            for(AccessibilityNodeInfo n:candidates){
                Rect b=bounds(n);
                if(b.top<bounds(search).bottom)continue;
                java.util.Map.Entry<Integer,Boolean> section=sections.floorEntry(b.centerY());
                AccessibilityNodeInfo row=clickable(n);
                if(!usable(row)||row.isCheckable()||!seen.add(row))continue;
                Rect rb=bounds(row);
                String name=str(n.getText());
                if(!Navigation.rowName(name,screen.query,id(n),section==null?null:section.getValue(),
                        b.centerY(),rb.centerY(),rb.height(),topLimit))continue;
                screen.contacts.add(name);
                contactRows.add(n);
            }
        }
        void complete(){
            if(YT.equals(screen.app)&&searchFields==0&&editablesCount==1&&topEditor!=null){
                search=topEditor;searchFields++;
            }
            if(searchFields!=1)search=null;
            if(composers!=1)composer=null;
            if(senders!=1||composer==null)send=null;
            if(send!=null){
                Rect row=bounds(composer),target=bounds(send);
                if(target.bottom<row.top||target.top>row.bottom)send=null;
            }
            if(focused==null && editablesCount==1 && firstEditable!=null) focused=firstEditable;
            screen.title=unclearHeader?"":header;
            if(composer!=null&&header.isEmpty()&&!unclearTitle)screen.title=topTitle;
            screen.search=search!=null;screen.composer=composer!=null;
            screen.send=send!=null;screen.magnifier=magnifier!=null;screen.scroll=scrolling!=null;
            screen.draft=currentText(composer);screen.query=currentText(search);
            if(chat(screen.app)){
                collectRows();
                if(newChat!=null&&!screen.composer&&!screen.search)screen.magnifier=true;
            }
            screen.focused=focused!=null;
            screen.buttons=controls.size();
            screen.playing=playerPause!=null;
            screen.player=playerPlay!=null||playerPause!=null||playerSurface!=null;
            Collections.sort(videos,Comparator.comparingInt(a->bounds(a).top));
            Collections.sort(listItems,Comparator.comparingInt(a->bounds(a).top));
            screen.results=YT.equals(screen.app)?videos.size():listItems.size();
            screen.shape=Integer.toString(shape);
            StringBuilder sum=new StringBuilder();
            sum.append("App ").append(appName(screen.app).equals("aplicativo")?screen.app:appName(screen.app));
            if(!screen.title.isEmpty())sum.append(", título ").append(screen.title);
            if(screen.composer)sum.append(", campo de mensagem aberto");
            else if(screen.search)sum.append(", barra de pesquisa aberta");
            else if(screen.results>0)sum.append(", ").append(screen.results).append(" resultados visíveis");
            else if(screen.magnifier)sum.append(", lupa visível");
            if(!screen.contacts.isEmpty())sum.append(", ").append(screen.contacts.size()).append(" contatos correspondentes");
            if(screen.buttons>0)sum.append(", ").append(screen.buttons).append(" botões");
            if(hasPriceCue)sum.append(", valores/pagamento visíveis");
            if(!visibleSnippets.isEmpty()){
                sum.append(". Textos: ");
                for(int i=0;i<Math.min(4,visibleSnippets.size());i++){
                    if(i>0)sum.append("; ");
                    sum.append(visibleSnippets.get(i));
                }
            }
            screen.summary=sum.toString();
        }
    }
    static Page scan(Page p,AccessibilityNodeInfo root){
        String pkg=str(root.getPackageName());
        ArrayDeque<AccessibilityNodeInfo> queue=new ArrayDeque<>();
        queue.add(root);
        int nodes=0;
        while(!queue.isEmpty()&&nodes++<360){
            AccessibilityNodeInfo n=queue.removeFirst();
            if(!pkg.equals(str(n.getPackageName())))continue;
            if(n.isPassword()){if(n.isVisibleToUser())p.privatePage=true;continue;}
            if(usable(n))p.examine(n);
            for(int i=0;i<n.getChildCount()&&queue.size()<360;i++){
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
        @Override public boolean isDirectSend() {
            return PhoneDirectory.isDirectSendEnabled(ClariceWatchService.this);
        }
        private Page inspect(){
            guard();
            int top=(int)(getResources().getDisplayMetrics().density*112);
            Page p=new Page(top);
            AccessibilityNodeInfo root=getRootInActiveWindow();
            if(root==null){p.screen.unavailable="O Android ainda não mostrou a janela. Tente de novo.";return p;}
            String pkg=str(root.getPackageName());
            if(!PhoneDirectory.permitted(ClariceWatchService.this,pkg)){
                // A message order can start on Home or in Wake Voice. Never infer a target on a protected page.
                p.screen.home=getPackageName().equals(pkg)||pkg.matches(".*(?:launcher|quickstep).*");
                p.screen.unavailable="Abra o app desejado ou habilite em Testes e apps → Outros apps.";
                return p;
            }
            p.screen.other=!PhoneDirectory.builtIn(pkg);
            p.screen.app=pkg;p.screen.window=root.getWindowId();
            p.searchTransition=YT.equals(pkg)&&now()<searchWindowUntil;
            Page out=scan(p,root);
            if(YT.equals(out.screen.app)&&!out.screen.search&&out.screen.results>0){
                out.screen.searchResults=hasSearchResults;
            }
            return out;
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
            if(!PhoneDirectory.permitted(ClariceWatchService.this,app))return false;
            hasSearchResults=false;searchWindowUntil=0;
            Intent i=getPackageManager().getLaunchIntentForPackage(app);
            if(i==null)return false;
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        }
        @Override public boolean switchPreviousApp() {
            guard();
            String prev = previousPkg;
            if (prev == null || !PhoneDirectory.permitted(ClariceWatchService.this,prev) || prev.isEmpty() || prev.equals(currentPkg) || Navigation.restrictedApp(prev, "")) {
                return false;
            }
            Intent i = getPackageManager().getLaunchIntentForPackage(prev);
            if (i == null) return false;
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            long limit=now()+3000;
            do{
                if(prev.equals(foreground()))return true;
                waitMs(100);
            }while(now()<limit);
            return false;
        }
        @Override public boolean openSearch(Screen s){
            Page initial=check(s);
            AccessibilityNodeInfo m=initial.magnifier;
            if(m==null&&whatsapp(s.app)&&!s.composer&&initial.newChat!=null){
                if(!clickSmart(initial.newChat,"Nova conversa"))return false;
                long end=now()+1900;
                do{
                    waitMs(110);
                    Page list=inspect();
                    if(!s.app.equals(list.screen.app))return false;
                    if(list.screen.search)return true;
                    if(list.magnifier!=null){m=list.magnifier;s=list.screen;break;}
                }while(now()<end);
            }
            if(m==null||!m.refresh()||m.getWindowId()!=s.window||!usable(m))return false;
            if(YT.equals(s.app))searchWindowUntil=now()+5000;
            guard();
            return clickSmart(m,"Abrindo pesquisa");
        }
        @Override public boolean type(Screen s, boolean inSearch, String text){
            Page p=check(s);
            AccessibilityNodeInfo n=inSearch?p.search:(p.composer!=null?p.composer:p.focused);
            if(!usable(n)||(!inSearch&&chat(s.app)&&(s.title.isEmpty()||!s.draft.isEmpty())))return false;
            if(inSearch&&!n.isFocused()){
                n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                waitMs(80);
                p=check(s);n=p.search;
                if(!usable(n))return false;
            }
            if(overlay!=null)overlay.show("Digitando",bounds(n));
            return replaceText(n,text,s.window,inSearch?s.query:currentText(n));
        }
        @Override public boolean clearField(Screen s) {
            Page p = check(s);
            AccessibilityNodeInfo n = p.search != null ? p.search : (p.composer != null ? p.composer : p.focused);
            if (!usable(n)) return false;
            if (overlay != null) overlay.show("Limpando campo", bounds(n));
            return replaceText(n, "", s.window, currentText(n));
        }
        private long lastOverlayMs;
        @Override public void progress(String status){
            if(overlay!=null && now()-lastOverlayMs>=300){
                lastOverlayMs=now();
                overlay.show(status, null);
            }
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
            hasSearchResults=true;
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
            String alias = PersonalVocab.resolveAppAlias(PhoneDirectory.personalVocab(ClariceWatchService.this).getAll(), wanted);
            String pkg=Navigation.resolve(labels,alias);
            if(pkg==null)return "Não encontrei esse app. Diga o nome como aparece no ícone.";
            if(pkg.isEmpty())return "Dois apps têm esse nome. Abra o correto na tela.";
            Intent i=getPackageManager().getLaunchIntentForPackage(pkg);
            if(i==null)return "O Android não ofereceu uma tela de abertura.";
            guard();
            if(overlay!=null)overlay.show("Abrindo "+(labels.get(pkg)!=null?labels.get(pkg):alias), null);
            if(!pkg.equals(packageNow()))startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            long end=now()+4400;
            while(now()<end){
                if(pkg.equals(packageNow())){
                    if(PhoneDirectory.permitted(ClariceWatchService.this,pkg))return "Aplicativo aberto. Pode dar o próximo comando.";
                    if(!PhoneDirectory.selectable(pkg,labels.get(pkg)))return "Aplicativo aberto. Essa tela fica com você.";
                    return "Aplicativo aberto. Para clicar e digitar aqui, habilite em Testes e apps → Outros apps.";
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
            if(overlay!=null)overlay.show("Pesquisando no navegador", null);
            try{startActivity(open);return "Pedi a pesquisa ao navegador. Confira os resultados.";}
            catch(android.content.ActivityNotFoundException missing){return "Não encontrei um navegador.";}
        }
        private String writeOther(Screen s,VoiceOrder o){
            if (o.op == Op.CLEAR_TEXT) return clearField(s) ? "Campo limpo." : "Não consegui limpar o campo.";
            if (o.op == Op.CORRECT) {
                if (!clearField(s)) return "Não consegui limpar o campo para corrigir.";
                waitMs(150);
                s = read();
            }
            if (o.op == Op.RESULT) {
                Page rp = check(s);
                if (o.index < 1 || o.index > rp.listItems.size()) return "Não vejo essa opção na tela.";
                AccessibilityNodeInfo item = rp.listItems.get(o.index - 1);
                if (!clickSmart(item, "Selecionando opção " + o.index)) return "Não consegui selecionar essa opção.";
                waitMs(350);
                Screen after = read();
                return !s.shape.equals(after.shape) || !s.app.equals(after.app)
                        ? "Selecionei a " + o.index + "ª opção."
                        : "Toquei na opção. Confira a tela.";
            }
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
            if(!searchMode && o.op != Op.CORRECT && !currentText(n).trim().isEmpty())return "Já existe texto no campo. Eu preservei o conteúdo.";
            String text=o.op==Op.SUBMIT?currentText(n):o.text;
            if(text.trim().isEmpty())return "Diga o texto depois da palavra digite.";
            if(o.op!=Op.SUBMIT&&!currentText(n).equals(text)){
                if(overlay!=null)overlay.show("Digitando", bounds(n));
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
            if (usable(after.submit) && clickSmart(after.submit, "Confirmando busca"))
                return "Pesquisa enviada.";
            return "Preenchi a busca. Confirme a pesquisa no teclado.";
        }
        private String movePointer(VoiceOrder order,Screen screen){
            if(order.text.equals("off")){dropPointer();return "Ponteiro oculto.";}
            if(!PhoneDirectory.permitted(ClariceWatchService.this,screen.app)||!screen.unavailable.isEmpty()||overlay==null){
                dropPointer();return "Não posso usar o ponteiro nesta tela.";
            }
            android.util.DisplayMetrics metrics=new android.util.DisplayMetrics();
            getSystemService(android.view.WindowManager.class).getDefaultDisplay().getRealMetrics(metrics);
            int width=metrics.widthPixels,height=metrics.heightPixels;
            if(!order.text.equals("tap")){
                if(!pointer.move(order.text,screen.app,screen.window,width,height)){
                    dropPointer();return "A tela mudou. Diga mostrar mouse.";
                }
                overlay.position(pointer.x,pointer.y);
                return "Ponteiro posicionado.";
            }
            if(!pointer.matches(screen.app,screen.window,width,height)){
                dropPointer();return "Diga mostrar mouse nesta tela.";
            }
            int x=pointer.x,y=pointer.y;
            if(overlay==null||!overlay.at(x,y))return "O ponteiro não está visível. Diga mostrar mouse.";
            Page page=check(screen);
            if(page.privatePage||page.hasPriceCue)return "Confirme essa ação diretamente na tela.";
            // Only a visible accessible control can be activated. Never dispatch blind coordinates.
            AccessibilityNodeInfo target=null;
            long area=Long.MAX_VALUE;
            for(AccessibilityNodeInfo n:page.pointerTargets){
                Rect b=bounds(n);
                long size=(long)b.width()*b.height();
                if(!b.contains(x,y)||size<=0||size>=area)continue;
                area=size;target=n;
            }
            if(target==null||!target.refresh()||!usable(target)||target.getWindowId()!=screen.window
                    ||!bounds(target).contains(x,y))return "Não encontrei um controle nesse ponto.";
            if(target.equals(page.composer))return focusComposer(screen)?"Campo selecionado.":"Não consegui selecionar o campo.";
            if(target.isEditable()){
                if(!target.equals(page.search)&&chat(screen.app))return "Selecione o campo da mensagem.";
                guard();
                return target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)?"Campo selecionado.":"Não consegui selecionar o campo.";
            }
            String label=str(target.getContentDescription());
            if(label.isEmpty())label=str(target.getText());
            if(label.isEmpty()){
                for(AccessibilityNodeInfo row:page.contactRows){
                    if(target.equals(clickable(row))){label=str(row.getText());break;}
                }
            }
            if(label.isEmpty())label=id(target).replace('_',' ');
            String value=str(target.getText()),idText=id(target).replace('_',' ');
            String all=label+(label.equals(value)?"":" "+value)+(label.equals(idText)?"":" "+idText);
            if(!Navigation.pointerSafe(all)||target.equals(page.send)||target.isCheckable()
                    ||!screen.app.equals(packageNow()))return "Esse controle exige ação direta.";
            guard();
            if(overlay!=null)overlay.show("Tocando",bounds(target));
            if(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))return "Toque aceito.";
            if(!target.refresh()||!usable(target)||!bounds(target).contains(x,y)||!screen.app.equals(packageNow()))
                return "O controle mudou. Parei.";
            guard();
            return tapAt(x,y)?"Toque aceito.":"O controle não aceitou o toque.";
        }
        @Override public String local(VoiceOrder o,Screen s){
            guard();
            if(o.op==Op.POINTER)return movePointer(o,s);
            if(o.op==Op.CLOSE_APP){
                if(s.app.isEmpty()||(!o.app.isEmpty()&&!o.app.equals(s.app)))return "Esse aplicativo não está na tela.";
                if(!performGlobalAction(GLOBAL_ACTION_HOME))return "Não consegui voltar ao início.";
                dropPointer();
                return "Pedi a tela inicial.";
            }
            if(o.op==Op.LAUNCH)return openNamed(o.text);
            if(o.op==Op.INTERNET)return internet(o.text);
            if(o.op==Op.HOME)return performGlobalAction(GLOBAL_ACTION_HOME)?"Acionei a tela inicial.":"Não consegui voltar ao início.";
            if(!PhoneDirectory.permitted(ClariceWatchService.this,s.app))return "O app não está autorizado.";
            if(o.op==Op.READ)return s.summary.isEmpty() ? ("Vejo "+s.buttons+" controles por nome.") : s.summary;
            if(s.other&&(o.op==Op.WRITE||o.op==Op.SEARCH||o.op==Op.SUBMIT||o.op==Op.RESULT||o.op==Op.CLEAR_TEXT||o.op==Op.CORRECT))
                return writeOther(s,o);
            Page p=check(s);
            if(o.op==Op.LIST){
                StringBuilder text=new StringBuilder();
                for(String label:new java.util.LinkedHashSet<>(p.controls.values())){
                    if(text.length()+label.length()>140)break;
                    if(text.length()>0)text.append(" • ");
                    text.append(label);
                }
                if(text.length()==0)return "Não localizei botões com nomes legíveis.";
                final String labels=text.toString();
                main.post(()->{if(active.getAsBoolean() && unlocked())Toast.makeText(ClariceWatchService.this,labels,Toast.LENGTH_LONG).show();});
                return "Controles visíveis: "+labels;
            }
            if(o.op!=Op.TAP)return "Esse comando exige sua ação direta.";
            if("lupa".equals(key(o.text)) || "pesquisar".equals(key(o.text)) || "pesquisa".equals(key(o.text)) || "busca".equals(key(o.text))) {
                if(p.magnifier!=null && clickSmart(p.magnifier, "Tocando na lupa")) return "Abri a pesquisa.";
            }
            if(!Navigation.safeTap(o.text))return "Esse botão exige sua ação direta. Para mensagens, peça enviar.";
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
            if(!clickSmart(found, "Tocando em "+o.text))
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
            return n.refresh()&&usable(n)&&(n.isEditable()||
                    (YT.contentEquals(str(n.getPackageName()))&&n.getActionList().contains(
                        AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT)))&&n.getWindowId()==window
                    &&str(n.getPackageName()).equals(packageNow())&&currentText(n).equals(expected)
                    &&n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args);
        }
        @Override public boolean submitSearch(Screen s){
            if(!YT.equals(s.app))return false;
            Page p=check(s);
            if(!usable(p.search))return false;
            if(s.query.trim().isEmpty())return false;
            hasSearchResults=true;
            if(Build.VERSION.SDK_INT>=30&&p.search.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER)
                &&p.search.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId()))return true;
            if(usable(p.submit)&&!p.submit.equals(p.search)&&!p.submit.equals(p.search.getParent())
                &&clickSmart(p.submit, "Confirmando pesquisa"))return true;
            check(s);
            Intent i=new Intent(Intent.ACTION_SEARCH).setPackage(YT).putExtra(android.app.SearchManager.QUERY,s.query)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try{startActivity(i);return true;}catch(android.content.ActivityNotFoundException e){return false;}
        }
        @Override public boolean focusComposer(Screen s){
            Page p=check(s);
            AccessibilityNodeInfo n=p.composer;
            if(!chat(s.app)||s.search||!usable(n)||n.getWindowId()!=s.window||!n.isEditable())return false;
            if(!n.isFocused()){
                guard();
                if(!n.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            }
            long until=now()+950;
            do{
                AccessibilityNodeInfo editor=check(s).composer;
                if(usable(editor)&&editor.isFocused())return true;
                waitMs(80);
            }while(now()<until);
            return false;
        }
        @Override public int visibleContact(Screen s,String name){
            if(!chat(s.app)||s.search||s.composer||name.isEmpty())return 0;
            Page p=check(s);
            if(p.screen.search||p.screen.composer)return 0;
            // Only labelled contact rows. A message preview is never a recipient.
            AccessibilityNodeInfo match=null;
            for(AccessibilityNodeInfo n:p.names){
                if(!sameContact(str(n.getText()),name))continue;
                if(match!=null)return -1;
                match=n;
            }
            if(match==null||!match.refresh()||!usable(match)||!sameContact(str(match.getText()),name))return 0;
            AccessibilityNodeInfo row=clickable(match);
            if(row==null||row.getWindowId()!=s.window)return 0;
            guard();
            return clickSmart(row,"Abrindo conversa")?1:0;
        }
        @Override public boolean searchDirectory(){return true;}
        @Override public boolean selectContact(Screen s,int index,String name){
            if(!chat(s.app)||!s.search||s.composer||!contactMatch(name,s.query))return false;
            Page p=check(s);
            if(!p.screen.contacts.equals(s.contacts)||index<0||index>=p.contactRows.size())return false;
            AccessibilityNodeInfo node=p.contactRows.get(index);
            if(!node.refresh()||!usable(node)||node.getWindowId()!=s.window||!name.equals(str(node.getText())))return false;
            AccessibilityNodeInfo row=clickable(node);
            if(row==null||!s.app.equals(packageNow()))return false;
            guard();
            return clickSmart(row,"Abrindo conversa");
        }
        @Override public int openContact(Screen s,String name){
            if(!s.search||s.contacts.isEmpty())return 0;
            if(s.contacts.size()!=1||!sameContact(s.contacts.get(0),name))return -1;
            return selectContact(s,0,s.contacts.get(0))?1:0;
        }
        @Override public boolean sendChecked(Screen s){
            if(!chat(s.app)||s.title.isEmpty()||s.draft.isEmpty()||s.search||!s.composer||!s.send)return false;
            Page p=check(s);
            if(!p.screen.composer||p.screen.search||!p.screen.send)return false;
            guard();
            if(!p.send.refresh() || !usable(p.send) || p.send.getWindowId()!=s.window) return false;
            if(overlay!=null)overlay.show("Enviando", bounds(p.send));
            return p.send.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }
        @Override public boolean openResult(Screen s,int i){
            if(s.search||i<1)return false;
            Page p=check(s);
            List<AccessibilityNodeInfo> items = YT.equals(s.app) ? p.videos : p.listItems;
            if(!s.shape.equals(p.screen.shape)||i>items.size())return false;
            AccessibilityNodeInfo item=items.get(i-1);
            if(!item.refresh()||item.getWindowId()!=s.window||!usable(item))return false;
            return clickSmart(item, "Abrindo "+i+"º resultado");
        }
        @Override public boolean scroll(Screen s,boolean up){
            AccessibilityNodeInfo n=check(s).scrolling;
            if(overlay!=null&&n!=null)overlay.show(up?"Rolando para cima":"Rolando para baixo", null);
            return usable(n)&&n.performAction(up?AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD:AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
        }
        @Override public boolean back(Screen s){
            check(s);
            if(overlay!=null)overlay.show("Voltando", null);
            if (YT.equals(s.app)&&!s.player&&!s.search)hasSearchResults=false;
            return performGlobalAction(GLOBAL_ACTION_BACK);
        }
        @Override public boolean play(Screen s,Op op){
            return !"fail".equals(playVerified(s, op));
        }
        @Override public String playVerified(Screen s, Op op) {
            if (!YT.equals(s.app)) return "fail";
            Page p = check(s);
            // Global audio may belong to a different player. Only use controls from this app.
            if (op==Op.PLAY || op==Op.PAUSE) {
                if(p.playerPlay==null && p.playerPause==null && p.playerSurface!=null){
                    if(!clickSmart(p.playerSurface,"Exibindo controles"))return "fail";
                    waitMs(200);
                    p=inspect();
                }
                if(!YT.equals(p.screen.app)||s.window!=p.screen.window)return "fail";
                if(p.playerPause!=null && p.playerPlay!=null)return "fail";
                boolean play=op==Op.PLAY;
                if(play && p.playerPause!=null)return "already_playing";
                if(!play && p.playerPlay!=null)return "already_paused";
                AccessibilityNodeInfo n=play?p.playerPlay:p.playerPause;
                if(!usable(n)||!n.refresh()||n.getWindowId()!=s.window)return "fail";
                String fresh=key(str(n.getContentDescription()));
                if(!(play?Navigation.isPlayerPlayControl(id(n),fresh):Navigation.isPlayerPauseControl(id(n),fresh)))return "fail";
                guard();
                if(!clickSmart(n,play?"Reproduzindo":"Pausando"))return "fail";
                for (int k=0;k<9;k++){
                    waitMs(130);
                    Page next=inspect();
                    if(!YT.equals(next.screen.app)||next.screen.window!=s.window)return "fail";
                    if(play&&next.playerPause!=null&&next.playerPlay==null)return "started";
                    if(!play&&next.playerPlay!=null&&next.playerPause==null)return "paused";
                }
                return "fail";
            }
            if (op == Op.NEXT) {
                if (p.playerNext != null && clickSmart(p.playerNext, "Próximo vídeo")) return "ok";
                return "fail";
            }
            if (op == Op.PREV) {
                if (p.playerPrev != null && clickSmart(p.playerPrev, "Vídeo anterior")) return "ok";
                return "fail";
            }
            return "fail";
        }
    }
}
