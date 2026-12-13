package com.markov.mtxdash;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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

    @PluginMethod
    public void dial(PluginCall call) {   // открыть набор номера (звонит сам человек)
        Intent it = new Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:" + call.getString("phone", "")));
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); getContext().startActivity(it); call.resolve();
    }
}
