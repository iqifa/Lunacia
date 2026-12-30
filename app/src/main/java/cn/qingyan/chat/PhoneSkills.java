package cn.qingyan.chat;

import android.content.Context;
import android.content.SharedPreferences;

/** Only retain a verified resource suffix per package and role. Never retain page text, input or coordinates. */
final class PhoneSkills {
    private static SharedPreferences data(Context context) {
        return context.getSharedPreferences("verified_controls",Context.MODE_PRIVATE);
    }

    static String known(Context context,String pkg,String role) {
        return data(context).getString(pkg+"/"+role,"");
    }

    static void remember(Context context,String pkg,String role,String tag) {
        if (!("play".equals(role)||"search_box".equals(role)) ||
                !tag.matches("[A-Za-z_][A-Za-z_0-9]{1,79}")) return;
        SharedPreferences prefs=data(context);
        SharedPreferences.Editor edit=prefs.edit();
        if (prefs.getAll().size()>=120 && !prefs.contains(pkg+"/"+role)) edit.clear();
        edit.putString(pkg+"/"+role,tag).apply();
    }

    static void clear(Context context) { data(context).edit().clear().apply(); }
}
