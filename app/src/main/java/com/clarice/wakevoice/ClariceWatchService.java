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
    private static final String PREF = "watch_local_v14";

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
    public static boolean reviewing(){
        ClariceWatchService live=instance;
        return live!=null && live.flow.awaiting();
    }
    @Override protected void onServiceConnected(){super.onServiceConnected();instance=this;}
    @Override public void onInterrupt(){cancel();}
    @Override public void onAccessibilityEvent(AccessibilityEvent e){
        if(e==null || e.getEventType()!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || !flow.awaiting())return;
        if(e.getPackageName()!=null && !WA.contentEquals(e.getPackageName()))flow.clear();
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
        final long limit=SystemClock.elapsedRealtime()+16000;
        if(worker.isShutdown())return;
        try{
            worker.execute(()->{
                if(request!=sequence.get())return;
                String answer;
                try{
                    UiImpl ui=new UiImpl(()->request==sequence.get()&&active.getAsBoolean()&&
                        SystemClock.elapsedRealtime()<limit);
                    ui.guard();
                    main.post(()->{if(request==sequence.get())Toast.makeText(this,"Clarice • Controle local",Toast.LENGTH_SHORT).show();});
                    answer=flow.run(order,ui);
                    if(flow.awaiting()){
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
    private static final class Page {
        final Screen screen=new Screen();
        final List<AccessibilityNodeInfo> videos=new ArrayList<>();
        final List<AccessibilityNodeInfo> names=new ArrayList<>();
        AccessibilityNodeInfo search, composer, magnifier, submit, send, scrolling;
        int scrollScore, shape;
        int searchFields, composers, senders;
        String header="";
        boolean unclearHeader;
        void examine(AccessibilityNodeInfo n){
            final String rid=id(n);
            final boolean yt=YT.equals(screen.app);
            final String desc=key(str(n.getContentDescription()));
            final boolean editor=n.isEditable();
            final Rect b=bounds(n);
            shape=31*shape+b.hashCode()+rid.hashCode();
            if(n.isScrollable()){
                int score=Math.max(1,b.width())*Math.max(1,b.height());
                if(score>scrollScore){scrolling=n;scrollScore=score;}
            }
            if(editor){
                int variation=n.getInputType() & 0xff;
                if(variation==0x81||variation==0x91||variation==0xe1||variation==0x12)return;
                String hint=Build.VERSION.SDK_INT>=26?key(str(n.getHintText())):"";
                if(rid.contains("search")||(!yt && hint.contains("meta ai") && hint.contains("pesquis"))||hint.matches("^(pesquis|busc|procur|search).*")||
                        desc.matches("^(pesquis|busc|procur|search).*")){
                    search=n;searchFields++;
                }else if(!yt && (rid.matches("entry|message_input|conversation_entry|text_entry|compose_text")||
                        hint.matches("mensagem|message|digite uma mensagem|type a message"))){
                    composer=n;composers++;
                }
                return;
            }
            if(rid.matches("menuitem_search|search|search_button|search_icon|action_search|search_bar|search_box|search_text|search_container|search_bar_container|search_bar_inner_layout")||
                    desc.matches("(pesquisar|pesquisa|buscar|search|procurar)( no youtube| no whatsapp| aqui)?")||
                    (!yt && desc.matches("(pergunte|perguntar).*meta ai.*(pesquis|busc).*"))){
                if(clickable(n)!=null){
                    if(magnifier==null || b.top<bounds(magnifier).top)magnifier=n;
                    if(rid.matches("search_go_btn|search_submit|search_button")||desc.equals("pesquisar")||desc.equals("search"))
                        submit=n;
                }
            }
            if(yt){
                String label=desc.isEmpty()?key(str(n.getText())):desc;
                shape=31*shape+label.hashCode();
                if(youtubeItem(label,rid)){
                    AccessibilityNodeInfo item=clickable(n);
                    if(item!=null&&!videos.contains(item))videos.add(item);
                }
                if(rid.matches("search_go_btn|search_submit")&&n.isClickable())submit=n;
                return;
            }
            // Do not collect chat history, attachments, phone numbers or notification text.
            if(rid.matches("conversation_contact_name|conversation_title|conversation_header_title|conversation_name|contact_name_title|chat_title")){
                String value=str(n.getText());
                if(!value.isEmpty()){
                    if(!header.isEmpty()&&!header.equals(value))unclearHeader=true;
                    header=value;
                }
            }
            if(rid.matches("contactpicker_row_name|conversations_row_contact_name|contact_name|contact_row_name|search_result_contact_name")){
                if(!str(n.getText()).isEmpty())names.add(n);
            }
            if(rid.matches("send|send_button|send_message_button|send_btn")&&n.isClickable()
                    &&(desc.isEmpty()||desc.equals("enviar")||desc.equals("send")||desc.equals("enviar mensagem")||desc.equals("send message"))){
                send=n;senders++;
            }
        }
        void complete(){
            if(searchFields!=1)search=null;
            if(composers!=1)composer=null;
            if(senders!=1)send=null;
            screen.title=unclearHeader?"":header;
            screen.search=search!=null;screen.composer=composer!=null;
            screen.send=send!=null;screen.magnifier=magnifier!=null;screen.scroll=scrolling!=null;
            screen.draft=currentText(composer);screen.query=currentText(search);
            Collections.sort(videos,Comparator.comparingInt(a->bounds(a).top));
            screen.results=videos.size();screen.shape=Integer.toString(shape);
        }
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
            Page p=new Page();
            AccessibilityNodeInfo root=getRootInActiveWindow();
            if(root==null)return p;
            String pkg=str(root.getPackageName());
            if(!YT.equals(pkg)&&!WA.equals(pkg))return p;
            p.screen.app=pkg;p.screen.window=root.getWindowId();
            ArrayDeque<AccessibilityNodeInfo> queue=new ArrayDeque<>();
            queue.add(root);
            int nodes=0;
            while(!queue.isEmpty()&&nodes++<340){
                AccessibilityNodeInfo n=queue.removeFirst();
                if(n.isPassword()||!pkg.equals(str(n.getPackageName())))continue;
                if(usable(n))p.examine(n);
                for(int i=0;i<n.getChildCount()&&queue.size()<340;i++){
                    AccessibilityNodeInfo child=n.getChild(i);
                    if(child!=null)queue.addLast(child);
                }
            }
            p.complete();
            return p;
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
            if(!YT.equals(app)&&!WA.equals(app))return false;
            Intent i=getPackageManager().getLaunchIntentForPackage(app);
            if(i==null)return false;
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        }
        @Override public boolean openSearch(Screen s){return click(check(s).magnifier);}
        @Override public boolean type(Screen s, boolean inSearch, String text){
            Page p=check(s);
            AccessibilityNodeInfo n=inSearch?p.search:p.composer;
            if(!usable(n)||(!inSearch&&(!WA.equals(s.app)||s.title.isEmpty()||!s.draft.isEmpty())))return false;
            n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            Bundle args=new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,text);
            guard();
            return n.refresh()&&usable(n)&&n.isEditable()&&n.getWindowId()==s.window
                    &&currentText(n).equals(inSearch?s.query:s.draft)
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
            if(!WA.equals(s.app)||!s.search||!key(name).equals(key(s.query)))return 0;
            Page p=check(s);
            List<AccessibilityNodeInfo> matches=new ArrayList<>();
            for(AccessibilityNodeInfo n:p.names)if(key(str(n.getText())).equals(key(name)))matches.add(n);
            if(matches.size()>1)return -1;
            return matches.size()==1&&click(matches.get(0))?1:0;
        }
        @Override public boolean sendChecked(Screen s){
            if(!WA.equals(s.app)||s.title.isEmpty()||s.draft.isEmpty()||s.search||!s.composer||!s.send)return false;
            Page p=check(s);
            if(!p.screen.composer||p.screen.search||!p.screen.send)return false;
            guard();
            return p.send.performAction(AccessibilityNodeInfo.ACTION_CLICK);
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
