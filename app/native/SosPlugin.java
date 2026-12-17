package com.markov.mtxdash;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.Settings;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.telephony.SmsManager;
import android.telephony.TelephonyManager;

import androidx.core.content.ContextCompat;

import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

import java.util.ArrayList;

// SOS: SMS уходит сразу, без экрана подтверждения. Разрешение на SMS Android спрашивает один раз.
@CapacitorPlugin(name = "Sos", permissions = { @Permission(alias = "sms", strings = { Manifest.permission.SEND_SMS }) })
public class SosPlugin extends Plugin {
    private static final String ACT = "com.markov.mtxdash.SOS_SENT";

    @PluginMethod
    public void ask(PluginCall call) {
        if (getPermissionState("sms") == PermissionState.GRANTED) { JSObject r = new JSObject(); r.put("sms", "granted"); call.resolve(r); return; }
        requestPermissionForAlias("sms", call, "askDone");
    }

    @PermissionCallback
    private void askDone(PluginCall call) {
        JSObject r = new JSObject(); r.put("sms", getPermissionState("sms") == PermissionState.GRANTED ? "granted" : "denied"); call.resolve(r);
    }

    @PluginMethod
    public void send(PluginCall call) {
        String phone = call.getString("phone", ""), text = call.getString("text", "");
        if (phone.isEmpty()) { call.reject("no_phone"); return; }
        if (getPermissionState("sms") != PermissionState.GRANTED) { call.reject("no_permission"); return; }
        TelephonyManager tm = (TelephonyManager) getContext().getSystemService(Context.TELEPHONY_SERVICE);
        if (tm == null || tm.getSimState() != TelephonyManager.SIM_STATE_READY) { call.reject("no_sim"); return; }
        try {
            SmsManager sm = Build.VERSION.SDK_INT >= 31 ? getContext().getSystemService(SmsManager.class) : SmsManager.getDefault();
            ArrayList<String> parts = sm.divideMessage(text);
            final int n = parts.size();
            final int[] left = { n }, bad = { 0 };
            final boolean[] done = { false };
            final Handler h = new Handler(Looper.getMainLooper());
            final BroadcastReceiver[] rcv = new BroadcastReceiver[1];
            rcv[0] = new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) {
                    if (getResultCode() != Activity.RESULT_OK) bad[0] = getResultCode();
                    if (--left[0] > 0 || done[0]) return;
                    done[0] = true;
                    try { getContext().unregisterReceiver(rcv[0]); } catch (Exception e) {}
                    JSObject r = new JSObject(); r.put("sent", bad[0] == 0); r.put("code", bad[0]); call.resolve(r);
                }
            };
            ContextCompat.registerReceiver(getContext(), rcv[0], new IntentFilter(ACT), ContextCompat.RECEIVER_NOT_EXPORTED);
            ArrayList<PendingIntent> pis = new ArrayList<>();
            for (int k = 0; k < n; k++) {
                Intent it = new Intent(ACT).setPackage(getContext().getPackageName());
                pis.add(PendingIntent.getBroadcast(getContext(), 7000 + k, it, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
            }
            sm.sendMultipartTextMessage(phone, null, parts, pis, null);
            h.postDelayed(() -> {   // нет ответа от сети за 25 с — сообщаем как «ушло, но без подтверждения»
                if (done[0]) return; done[0] = true;
                try { getContext().unregisterReceiver(rcv[0]); } catch (Exception e) {}
                JSObject r = new JSObject(); r.put("sent", true); r.put("unconfirmed", true); call.resolve(r);
            }, 25000);
        } catch (Exception e) { call.reject("error: " + e.getMessage()); }
    }

    private String waPkg() {
        PackageManager pm = getContext().getPackageManager();
        for (String p : new String[] { "com.whatsapp", "com.whatsapp.w4b" }) { try { pm.getPackageInfo(p, 0); return p; } catch (Exception e) {} }
        return null;
    }

    private boolean simReady() {
        TelephonyManager tm = (TelephonyManager) getContext().getSystemService(Context.TELEPHONY_SERVICE);
        return tm != null && tm.getSimState() == TelephonyManager.SIM_STATE_READY;
    }

    @PluginMethod
    public void info(PluginCall call) {
        JSObject r = new JSObject();
        r.put("auto", SosA11y.isOn(getContext())); r.put("wa", waPkg() != null); r.put("sim", simReady());
        r.put("sms", getPermissionState("sms") == PermissionState.GRANTED);
        call.resolve(r);
    }

    @PluginMethod
    public void openA11y(PluginCall call) {
        Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS); i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getContext().startActivity(i); call.resolve();
    }

    // Открыть чат прямо в приложении WhatsApp с готовым текстом. Если служба SOS включена — она сама нажмёт «Отправить».
    @PluginMethod
    public void wa(PluginCall call) {
        String phone = call.getString("phone", "").replaceAll("[^0-9]", ""), text = call.getString("text", "");
        boolean want = call.getBoolean("auto", true);
        String pkg = waPkg();
        if (pkg == null) { call.reject("no_whatsapp"); return; }
        final boolean on = want && SosA11y.isOn(getContext());
        final long t0 = System.currentTimeMillis();
        if (on) { SosA11y.sentAt = 0; SosA11y.armUntil = t0 + 20000; }
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=" + phone + "&text=" + Uri.encode(text)));
        i.setPackage(pkg); i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { getContext().startActivity(i); } catch (Exception e) { SosA11y.armUntil = 0; call.reject("open_failed"); return; }
        if (!on) { JSObject r = new JSObject(); r.put("sent", false); r.put("opened", true); r.put("auto", false); call.resolve(r); return; }
        final Handler h = new Handler(Looper.getMainLooper());
        h.postDelayed(new Runnable() {
            @Override public void run() {
                if (SosA11y.sentAt >= t0) { JSObject r = new JSObject(); r.put("sent", true); r.put("auto", true); call.resolve(r); return; }
                if (System.currentTimeMillis() - t0 > 20000) { SosA11y.armUntil = 0; JSObject r = new JSObject(); r.put("sent", false); r.put("opened", true); r.put("auto", true); r.put("timeout", true); call.resolve(r); return; }
                h.postDelayed(this, 300);
            }
        }, 300);
    }

    @PluginMethod
    public void dial(PluginCall call) {   // открыть набор номера (звонит сам человек)
        Intent it = new Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:" + call.getString("phone", "")));
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); getContext().startActivity(it); call.resolve();
    }

    // CFMOTO Ride: что прочитали с его экрана
    @PluginMethod
    public void cf(PluginCall call) {
        JSObject r = new JSObject(); r.put("at", SosA11y.cfAt); r.put("a11y", SosA11y.isOn(getContext())); r.put("data", SosA11y.cfJson());
        r.put("installed", getContext().getPackageManager().getLaunchIntentForPackage("com.cfmoto.cfmotointernational") != null);
        call.resolve(r);
    }
    // Уведомления CFMOTO Ride, пойманные слушателем уведомлений
    @PluginMethod
    public void cfNotes(PluginCall call) {
        JSObject r = new JSObject();
        r.put("data", MediaListener.notesJson((long) (double) call.getDouble("since", 0.0)));
        call.resolve(r);
    }
    // Авто-сбор: на ~8 с открываем CFMOTO Ride, служба читает и листает экран, потом возвращаемся в приборку
    @PluginMethod
    public void cfScan(PluginCall call) {
        android.content.Context c = getContext();
        Intent i = c.getPackageManager().getLaunchIntentForPackage("com.cfmoto.cfmotointernational");
        if (i == null) { call.reject("CFMOTO Ride не установлен"); return; }
        int ms = call.getInt("ms", 16000);
        SosA11y.cfScanUntil = System.currentTimeMillis() + ms; SosA11y.cfScrolls = 0; SosA11y.cfStep = 0; SosA11y.cfStepAt = 0;
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); c.startActivity(i);
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        for (int t = 2500; t < ms; t += 1300) h.postDelayed(SosA11y::scanTick, t);
        h.postDelayed(() -> {
            Intent b = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
            if (b != null) { b.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT); c.startActivity(b); }
        }, ms);
        call.resolve();
    }
}
