package com.markov.mtxdash;

import android.Manifest;
import android.app.Activity;
import android.speech.RecognizerIntent;
import androidx.activity.result.ActivityResult;
import com.getcapacitor.annotation.ActivityCallback;
import java.util.ArrayList;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

import androidx.core.content.ContextCompat;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

// Фоновая работа GPS: «геопозиция всегда», снятие ограничений батареи, экран приложения в настройках
@CapacitorPlugin(name = "Sys")
public class SysPlugin extends Plugin {
    private boolean granted(String p) {
        return ContextCompat.checkSelfPermission(getContext(), p) == PackageManager.PERMISSION_GRANTED;
    }

    @PluginMethod
    public void info(PluginCall call) {
        Context c = getContext();
        JSObject r = new JSObject();
        boolean fine = granted(Manifest.permission.ACCESS_FINE_LOCATION);
        boolean bg = Build.VERSION.SDK_INT < 29 ? fine : granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION);
        boolean bat = true;
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            if (pm != null && Build.VERSION.SDK_INT >= 23) bat = pm.isIgnoringBatteryOptimizations(c.getPackageName());
        } catch (Exception e) { }
        r.put("fine", fine);
        r.put("always", bg);
        r.put("battery", bat);
        r.put("maker", Build.MANUFACTURER == null ? "" : Build.MANUFACTURER);
        call.resolve(r);
    }

    @PluginMethod
    public void askBattery(PluginCall call) {
        Context c = getContext();
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + c.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Exception e) {
            try {
                Intent i = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
            } catch (Exception e2) { call.reject("open_failed"); return; }
        }
        call.resolve();
    }

    @PluginMethod
    public void appSettings(PluginCall call) {
        Context c = getContext();
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            call.resolve();
        } catch (Exception e) { call.reject("open_failed"); }
    }

    // Голос → текст через системное распознавание Google (окно «Говорите»), без отдельного разрешения на микрофон
    @PluginMethod
    public void listen(PluginCall call) {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, call.getString("lang", "ru-RU"));
        i.putExtra(RecognizerIntent.EXTRA_PROMPT, "Спроси Claude");
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        try { startActivityForResult(call, i, "listenResult"); }
        catch (Exception e) { call.reject("Нет распознавания речи: " + e.getMessage()); }
    }

    @ActivityCallback
    private void listenResult(PluginCall call, ActivityResult result) {
        if (call == null) return;
        String t = "";
        Intent d = result.getData();
        if (result.getResultCode() == Activity.RESULT_OK && d != null) {
            ArrayList<String> l = d.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (l != null && !l.isEmpty()) t = l.get(0);
        }
        JSObject r = new JSObject();
        r.put("text", t);
        call.resolve(r);
    }

    // Claude по подписке, без ключа API: приложение Claude на устройстве
    private static final String CLAUDE = "com.anthropic.claude";

    @PluginMethod
    public void claudeInfo(PluginCall call) {
        JSObject r = new JSObject();
        boolean inst = false, assist = false;
        try { getContext().getPackageManager().getPackageInfo(CLAUDE, 0); inst = true; } catch (Exception e) { }
        try {
            String a = Settings.Secure.getString(getContext().getContentResolver(), "assistant");
            String v = Settings.Secure.getString(getContext().getContentResolver(), "voice_interaction_service");
            assist = (a != null && a.startsWith(CLAUDE)) || (v != null && v.startsWith(CLAUDE));
        } catch (Exception e) { }
        r.put("installed", inst);
        r.put("assistant", assist);
        call.resolve(r);
    }

    // Голосовой ассистент по умолчанию (если это Claude — сразу слушает и отвечает голосом)
    @PluginMethod
    public void assist(PluginCall call) {
        String[] acts = { Intent.ACTION_VOICE_COMMAND, Intent.ACTION_ASSIST };
        for (String a : acts) {
            try {
                Intent i = new Intent(a);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(i);
                call.resolve();
                return;
            } catch (Exception e) { }
        }
        call.reject("нет голосового ассистента");
    }

    // Передать текст в приложение Claude (новый чат с этим текстом)
    @PluginMethod
    public void toClaude(PluginCall call) {
        String t = call.getString("text", "");
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_TEXT, t);
            i.setPackage(CLAUDE);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
            call.resolve();
        } catch (Exception e) {
            try {
                Intent l = getContext().getPackageManager().getLaunchIntentForPackage(CLAUDE);
                if (l == null) { call.reject("Приложение Claude не установлено"); return; }
                l.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(l);
                call.resolve();
            } catch (Exception e2) { call.reject(e2.getMessage()); }
        }
    }

    // Apple Music: сначала «включи по запросу» (как у Google Ассистента), иначе — открыть поиск в приложении
    @PluginMethod
    public void amPlay(PluginCall call) {
        String q = call.getString("q", "");
        String AM = "com.apple.android.music";
        JSObject r = new JSObject();
        try {
            Intent i = new Intent(android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH);
            i.putExtra(android.app.SearchManager.QUERY, q);
            i.putExtra(android.provider.MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*");
            i.setPackage(AM);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
            r.put("how", "play"); call.resolve(r); return;
        } catch (Exception e) { }
        try {
            Intent v = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://music.apple.com/search?term=" + android.net.Uri.encode(q)));
            v.setPackage(AM);
            v.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(v);
            r.put("how", "search"); call.resolve(r);
        } catch (Exception e2) { call.reject("Apple Music не установлен"); }
    }
}
