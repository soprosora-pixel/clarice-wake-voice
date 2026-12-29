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
    static boolean permitted(Context c,String pkg){
        return builtIn(pkg)||(selected(c).contains(pkg)&&!Navigation.restrictedApp(pkg,""));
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
