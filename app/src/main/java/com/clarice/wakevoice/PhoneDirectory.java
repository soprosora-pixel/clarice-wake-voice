package com.clarice.wakevoice;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import java.util.Map;
import java.util.TreeMap;
import java.util.Set;
import java.util.Collections;
import java.util.HashSet;
import static com.clarice.wakevoice.VoiceOrder.*;

/** Local-only preferences. Launchable activities come from Android's launcher query. */
public final class PhoneDirectory {
    public static final String STT_MODE_HYBRID = "hybrid";
    public static final String STT_MODE_LEGACY = "legacy";

    public static Map<String,String> installed(Context c) {
        Map<String,String> result=new TreeMap<>();
        PackageManager pm=c.getPackageManager();
        Intent launcher=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        for(ResolveInfo item:pm.queryIntentActivities(launcher,0)){
            if(item.activityInfo==null||!item.activityInfo.enabled||!item.activityInfo.exported)continue;
            String pkg=item.activityInfo.packageName;
            CharSequence label=item.loadLabel(pm);
            if(label!=null&&!label.toString().trim().isEmpty())result.put(pkg,label.toString().trim());
        }
        return result;
    }
    public static SharedPreferences speechNames(Context c){return c.getSharedPreferences("speech_names",Context.MODE_PRIVATE);}
    public static SharedPreferences personalVocab(Context c){return c.getSharedPreferences("clarice_personal_vocab_v1",Context.MODE_PRIVATE);}
    static SharedPreferences prefs(Context c){
        return c.getSharedPreferences("voice_apps_15",Context.MODE_PRIVATE);
    }
    public static boolean builtIn(String pkg){return chat(pkg)||YT.equals(pkg);}
    public static boolean selectable(String pkg,String label){
        return !builtIn(pkg)&&!Navigation.restrictedApp(pkg,label);
    }
    public static Set<String> selected(Context c){
        return new HashSet<>(prefs(c).getStringSet("approved",Collections.emptySet()));
    }
    public static void setSelected(Context c,Set<String> ids){
        prefs(c).edit().putStringSet("approved",new HashSet<>(ids)).apply();
        ClariceWatchService.cancel();
    }
    public static int enableAllCompatible(Context c){
        Map<String,String> apps=installed(c);
        Set<String> all=new HashSet<>();
        for(Map.Entry<String,String> e:apps.entrySet()){
            if(selectable(e.getKey(),e.getValue())) all.add(e.getKey());
        }
        setSelected(c,all);
        return all.size();
    }
    static boolean permitted(Context c,String pkg){
        return builtIn(pkg)||(selected(c).contains(pkg)&&!Navigation.restrictedApp(pkg,""));
    }
    public static boolean isDirectSendEnabled(Context c){
        return prefs(c).getBoolean("jarvis_direct_send", true);
    }
    public static void setDirectSendEnabled(Context c, boolean enabled){
        prefs(c).edit().putBoolean("jarvis_direct_send", enabled).apply();
        ClariceWatchService.cancel();
    }
    public static String getSttMode(Context c){
        String m = prefs(c).getString("stt_engine_mode", STT_MODE_HYBRID);
        return STT_MODE_LEGACY.equals(m) ? STT_MODE_LEGACY : STT_MODE_HYBRID;
    }
    public static void setSttMode(Context c, String mode){
        String norm = STT_MODE_LEGACY.equals(mode) ? STT_MODE_LEGACY : STT_MODE_HYBRID;
        prefs(c).edit().putString("stt_engine_mode", norm).apply();
    }
    public static boolean saveFavorite(Context c,String name,String number){
        String id=contactKey(name);
        String digits=number.replaceAll("[ +().-]","");
        if(id.isEmpty()||!digits.matches("[1-9][0-9]{7,14}"))return false;
        prefs(c).edit().putString("contact:"+id,digits).apply();
        return true;
    }
    public static void forgetFavorites(Context c){
        SharedPreferences.Editor edit=prefs(c).edit();
        for(String k:prefs(c).getAll().keySet())if(k.startsWith("contact:"))edit.remove(k);
        edit.apply();
        ClariceWatchService.cancel();
    }
    static Intent favorite(Context c,String name){
        String digits=prefs(c).getString("contact:"+contactKey(name),"");
        if(!digits.matches("[1-9][0-9]{7,14}"))return null;
        // Do not include the message in the link. Verify the title again before typing.
        return new Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/"+digits))
                .setPackage(WA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
}
