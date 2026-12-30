package com.clarice.wakevoice;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import androidx.test.platform.app.InstrumentationRegistry;
import com.clarice.wakevoice.ClariceWatchService.Page;
import static com.clarice.wakevoice.VoiceOrder.*;
import static org.junit.Assert.*;
import org.junit.Test;
import java.util.concurrent.atomic.AtomicInteger;

/** Real Android views in our activity only. No third party application, account or external send. */
public final class AndroidWindowTest {
    final Instrumentation inst=InstrumentationRegistry.getInstrumentation();
    final AtomicInteger taps=new AtomicInteger();
    MainActivity activity;
    UiAutomation ui;
    EditText field;
    ScrollView list;
    int dp(int units){return Math.round(units*activity.getResources().getDisplayMetrics().density);}
    void fixture(){
        LinearLayout box=new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView title=new TextView(activity);
        title.setText("Ana Silva");title.setId(R.id.conversation_contact_name);
        box.addView(title,-1,dp(52));
        list=new ScrollView(activity);
        TextView rows=new TextView(activity);
        StringBuilder s=new StringBuilder();
        for(int i=0;i<40;i++)s.append("Exemplo ").append(i).append('\n');
        rows.setText(s.toString());list.addView(rows);box.addView(list,-1,dp(170));
        LinearLayout row=new LinearLayout(activity);
        field=new EditText(activity);field.setHint("Mensagem");field.setShowSoftInputOnFocus(false);field.setId(R.id.entry);
        row.addView(field,new LinearLayout.LayoutParams(0,dp(65),1));
        Button send=new Button(activity);send.setId(R.id.send);send.setContentDescription("Enviar");
        send.setText("Enviar");send.setOnClickListener(v->{taps.incrementAndGet();field.setText("");});
        row.addView(send,-2,dp(64));box.addView(row);
        activity.setContentView(box);
    }
    Page screen(){
        AccessibilityNodeInfo root=ui.getRootInActiveWindow();
        assertNotNull(root);
        assertEquals(activity.getPackageName(),String.valueOf(root.getPackageName()));
        root.refresh();
        Page p=new Page(dp(112));p.screen.app=WA;p.screen.window=root.getWindowId();
        return ClariceWatchService.scan(p,root);
    }
    class Adapter implements WatchFlow.Ui {
        public WatchFlow.Screen read(){return screen().screen;}
        public long now(){return SystemClock.elapsedRealtime();}
        public void waitMs(long ms){SystemClock.sleep(ms);}
        public boolean launch(String a){throw new AssertionError("Unexpected launch");}
        public boolean openSearch(WatchFlow.Screen s){return false;}
        public boolean focusComposer(WatchFlow.Screen s){
            AccessibilityNodeInfo editor=screen().composer;
            if(!editor.isFocused())editor.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            inst.waitForIdleSync();
            return screen().composer.isFocused();
        }
        public boolean type(WatchFlow.Screen s,boolean search,String text){
            assertFalse(search);
            Page p=screen();
            assertTrue(p.screen.draft.isEmpty());
            Bundle args=new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,text);
            return p.composer.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args);
        }
        public boolean submitSearch(WatchFlow.Screen s){return false;}
        public int openContact(WatchFlow.Screen s,String query){return 0;}
        public boolean sendChecked(WatchFlow.Screen s){
            Page p=screen();
            assertEquals("Ana Silva",p.screen.title);assertEquals("oi",p.screen.draft);
            return p.send.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }
        public boolean openResult(WatchFlow.Screen s,int i){return false;}
        public boolean scroll(WatchFlow.Screen s,boolean up){return screen().scrolling.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);}
        public boolean back(WatchFlow.Screen s){return false;}
        public boolean play(WatchFlow.Screen s,Op op){return false;}
    }
    @Test public void searchNamesIgnoreMessages(){
        ui=inst.getUiAutomation();
        AccessibilityServiceInfo info=ui.getServiceInfo();
        info.flags|=AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        ui.setServiceInfo(info);
        activity=(MainActivity)inst.startActivitySync(new Intent(inst.getTargetContext(),MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            inst.runOnMainSync(()->{
                LinearLayout box=new LinearLayout(activity);
                box.setOrientation(LinearLayout.VERTICAL);
                EditText q=new EditText(activity);
                q.setShowSoftInputOnFocus(false);
                q.setId(R.id.search_src_text);
                q.setHint("Pesquisar");q.setText("Nilo");box.addView(q,-1,dp(56));
                for(String title:new String[]{"Conversas","Nilo Mar","Nilo Sol","Renata","Mensagens","Nilo Oculto"}){
                    if(title.equals("Conversas")||title.equals("Mensagens")){
                        TextView section=new TextView(activity);
                        section.setText(title);
                        box.addView(section,-1,dp(42));
                        continue;
                    }
                    LinearLayout item=new LinearLayout(activity);
                    item.setOrientation(LinearLayout.VERTICAL);
                    item.setOnClickListener(v->taps.incrementAndGet());
                    TextView name=new TextView(activity);
                    if(!title.equals("Nilo Sol"))name.setId(R.id.conversations_row_contact_name);
                    name.setText(title);
                    item.addView(name,-1,dp(31));
                    TextView preview=new TextView(activity);
                    preview.setText("Nilo apareceu na prévia");
                    item.addView(preview,-1,dp(25));
                    box.addView(item,-1,dp(62));
                }
                activity.setContentView(box);
            });
            inst.waitForIdleSync();SystemClock.sleep(650);
            Page p=screen();
            assertTrue(p.screen.search);
            assertFalse(p.screen.composer);
            assertEquals(java.util.Arrays.asList("Nilo Mar","Nilo Sol"),p.screen.contacts);
            assertEquals(2,p.contactRows.size());
            assertTrue(p.contactRows.get(1).getParent().performAction(AccessibilityNodeInfo.ACTION_CLICK));
            inst.waitForIdleSync();
            assertEquals(1,taps.get());
        }finally{inst.runOnMainSync(activity::finish);}
    }
    @Test public void privateReportExport() throws Exception {
        String secret="private-sample-invalid.example";
        String masked=MatrixSnapshot.codes(secret,"BRAIN:"+secret,secret,"Falha "+secret);
        assertEquals("outro CHAT outro RESPOSTA_CHAT",masked);
        assertEquals("Android WRITE YouTube TEXTO_RECUSADO", MatrixSnapshot.codes("android_ondevice",
               "WRITE", YT,"O campo de pesquisa não aceitou o texto."));
        android.content.Context ctx=inst.getTargetContext();
        MatrixSnapshot.INSTANCE.mark(MatrixSnapshot.Event.EMPTY_STT);
        String report=MatrixSnapshot.render(ctx);
        assertTrue(report.contains("EMPTY_STT"));
        assertFalse(report.contains("http://"));
        assertFalse(report.contains(secret));
        java.io.File dir=new java.io.File(ctx.getCacheDir(),"matrix-reports");
        assertTrue(dir.isDirectory()||dir.mkdirs());
        java.io.File txt=java.io.File.createTempFile("test-report-",".txt",dir);
        try{
            byte[] bytes=report.getBytes("UTF-8");
            try(java.io.FileOutputStream out=new java.io.FileOutputStream(txt)){out.write(bytes);}
            android.net.Uri uri=androidx.core.content.FileProvider.getUriForFile(ctx,ctx.getPackageName()+".matrix.files",txt);
            assertEquals("content",uri.getScheme());
            try(java.io.InputStream in=ctx.getContentResolver().openInputStream(uri)){
                assertNotNull(in);
                for(byte value:bytes)assertEquals(value&255,in.read());
                assertEquals(-1,in.read());
            }
            try{
                androidx.core.content.FileProvider.getUriForFile(ctx,ctx.getPackageName()+".matrix.files",new java.io.File(ctx.getCacheDir(),"outside.txt"));
                fail("Other cache files must stay private");
            }catch(IllegalArgumentException ok){}
        }finally{txt.delete();MatrixSnapshot.INSTANCE.clear();}
    }
    @Test public void testVisibleAndroidControls(){
        ui=inst.getUiAutomation();
        AccessibilityServiceInfo info=ui.getServiceInfo();
        info.flags|=AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        ui.setServiceInfo(info);
        activity=(MainActivity)inst.startActivitySync(new Intent(inst.getTargetContext(),MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            inst.runOnMainSync(this::fixture);
            inst.waitForIdleSync();
            SystemClock.sleep(850);
            WatchFlow f=new WatchFlow();
            Adapter adapter=new Adapter();
            assertEquals("Ana Silva",screen().screen.title);
            assertTrue(screen().screen.composer);
            assertTrue(screen().screen.send);
            assertTrue(f.run(parse("Toque no campo de mensagem"),adapter).startsWith("Campo selecionado"));
            assertTrue(f.needsReply());
            assertEquals(0,taps.get());
            f.clear();
            String first=f.run(parse("Abrir WhatsApp envie um oi pra Ana Silva"),adapter);
            assertTrue(first,f.awaiting());
            assertEquals(0,taps.get());
            inst.runOnMainSync(()->assertEquals("oi",field.getText().toString()));
            f.run(parse("Confirmo o envio"),adapter);
            f.run(parse("Confirmo o envio"),adapter);
            inst.waitForIdleSync();
            assertEquals(1,taps.get());
            // Verify R2 no-send draft never sends and keeps text clean
            String noSendMsg = f.run(parse("Digite no WhatsApp boa tarde sem enviar"), adapter);
            assertFalse(f.awaiting());
            inst.runOnMainSync(() -> assertEquals("boa tarde", field.getText().toString()));
            assertEquals(1, taps.get());
            assertTrue(noSendMsg.contains("Rascunho"));
            assertTrue(adapter.scroll(screen().screen,false));
            SystemClock.sleep(800);
            inst.runOnMainSync(()->assertTrue(list.getScrollY()>0));
            inst.runOnMainSync(()->field.setInputType(0x81));
            SystemClock.sleep(500);
            assertFalse(screen().screen.composer);
        }finally{inst.runOnMainSync(activity::finish);}
    }
    // Real views in the test app, with a synthetic search panel and no account.
    @Test public void searchAndTypeOnly(){
        ui=inst.getUiAutomation();
        activity=(MainActivity)inst.startActivitySync(new Intent(inst.getTargetContext(),MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            inst.runOnMainSync(()->{
                LinearLayout layout=new LinearLayout(activity);
                layout.setOrientation(LinearLayout.VERTICAL);
                Button icon=new Button(activity);
                icon.setContentDescription("Pesquisar no YouTube, botão");
                layout.addView(icon,-1,dp(48));
                field=new EditText(activity);
                field.setVisibility(android.view.View.GONE);
                field.setHint("Pesquisar no YouTube");
                field.setShowSoftInputOnFocus(false);
                layout.addView(field,-1,dp(56));
                icon.setOnClickListener(v->{taps.incrementAndGet();field.setVisibility(android.view.View.VISIBLE);field.requestFocus();});
                activity.setContentView(layout);
            });
            inst.waitForIdleSync();SystemClock.sleep(650);
            Adapter a=new Adapter(){
                @Override public WatchFlow.Screen read(){return panel().screen;}
                Page panel(){
                    AccessibilityNodeInfo r=ui.getRootInActiveWindow();
                    assertNotNull(r);
                    assertEquals(activity.getPackageName(),String.valueOf(r.getPackageName()));
                    r.refresh();
                    Page p=new Page(dp(112));p.screen.app=YT;p.screen.window=r.getWindowId();
                    return ClariceWatchService.scan(p,r);
                }
                @Override public boolean openSearch(WatchFlow.Screen s){
                    AccessibilityNodeInfo n=panel().magnifier;
                    return n!=null&&n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                }
                @Override public boolean type(WatchFlow.Screen s, boolean searching, String value){
                    assertTrue(searching);
                    AccessibilityNodeInfo n=panel().search;
                    assertNotNull(n);
                    Bundle b=new Bundle();
                    b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,value);
                    return n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,b);
                }
            };
            WatchFlow w=new WatchFlow();
            assertEquals("Pesquisa aberta.",w.run(parse("Lica na lupa de pesquisa"),a));
            assertEquals("Texto digitado na pesquisa.",w.run(parse("Digite no YouTube Aurora Boreal"),a));
            inst.waitForIdleSync();
            assertEquals(1,taps.get());
            inst.runOnMainSync(()->assertEquals("Aurora Boreal",field.getText().toString()));
        }finally{inst.runOnMainSync(activity::finish);}
    }
}
