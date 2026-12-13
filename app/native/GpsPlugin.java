package com.markov.mtxdash;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.PowerManager;

import androidx.core.content.ContextCompat;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

@CapacitorPlugin(name = "Gps", permissions = {
    @Permission(alias = "loc", strings = { Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION }),
    @Permission(alias = "notif", strings = { "android.permission.POST_NOTIFICATIONS" })
})
public class GpsPlugin extends Plugin {
    @Override public void load() { GpsService.sink = this; }
    @Override protected void handleOnDestroy() { if (GpsService.sink == this) GpsService.sink = null; }

    void emit(JSObject o) { notifyListeners("fix", o); }

    @PluginMethod
    public void start(PluginCall call) {
        if (getPermissionState("loc") != PermissionState.GRANTED) { requestPermissionForAlias("loc", call, "locCb"); return; }
        if (Build.VERSION.SDK_INT >= 33 && getPermissionState("notif") != PermissionState.GRANTED) { requestPermissionForAlias("notif", call, "notifCb"); return; }
        go(call);
    }
    @PermissionCallback private void locCb(PluginCall call) {
        if (getPermissionState("loc") != PermissionState.GRANTED) { GpsService.note("Доступ к геопозиции не дан"); call.reject("Нет доступа к геопозиции", "NOT_AUTHORIZED"); return; }
        if (Build.VERSION.SDK_INT >= 33 && getPermissionState("notif") != PermissionState.GRANTED) { requestPermissionForAlias("notif", call, "notifCb"); return; }
        go(call);
    }
    @PermissionCallback private void notifCb(PluginCall call) { go(call); }

    private void go(PluginCall call) {
        Context c = getContext();
        try {
            Intent i = new Intent(c, GpsService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
            JSObject r = new JSObject(); r.put("ok", true); r.put("seq", GpsService.seq); call.resolve(r);
        } catch (Exception e) { GpsService.note("Служба не запустилась: " + e.getClass().getSimpleName()); call.reject("start_failed"); }
    }

    @PluginMethod
    public void stop(PluginCall call) {
        try { getContext().stopService(new Intent(getContext(), GpsService.class)); } catch (Exception e) { }
        call.resolve();
    }

    @PluginMethod
    public void since(PluginCall call) {
        long s = call.getLong("seq", 0L);
        JSArray a = new JSArray();
        for (JSObject o : GpsService.since(s)) a.put(o);
        JSObject r = new JSObject(); r.put("fixes", a); r.put("seq", GpsService.seq); call.resolve(r);
    }

    @PluginMethod
    public void note(PluginCall call) { GpsService.note(call.getString("text", "")); call.resolve(); }

    @PluginMethod
    public void state(PluginCall call) {
        JSObject r = new JSObject();
        long now = System.currentTimeMillis();
        r.put("running", GpsService.running);
        r.put("gpsOn", GpsService.gpsOn); r.put("netOn", GpsService.netOn);
        r.put("sats", GpsService.sats); r.put("used", GpsService.used); r.put("cn0", Math.round(GpsService.cn0));
        r.put("gpsAge", GpsService.lastGpsT > 0 ? (now - GpsService.lastGpsT) : -1);
        r.put("netAge", GpsService.lastNetT > 0 ? (now - GpsService.lastNetT) : -1);
        r.put("up", GpsService.startT > 0 ? (now - GpsService.startT) : 0);
        r.put("seq", GpsService.seq);
        try {
            PowerManager pm = (PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
            r.put("saver", pm.isPowerSaveMode());
            if (Build.VERSION.SDK_INT >= 23) r.put("battery", pm.isIgnoringBatteryOptimizations(getContext().getPackageName()));
        } catch (Exception e) { }
        r.put("always", Build.VERSION.SDK_INT < 29 || ContextCompat.checkSelfPermission(getContext(), Manifest.permission.ACCESS_BACKGROUND_LOCATION) == 0);
        r.put("device", Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE);
        JSArray l = new JSArray(); for (String s : GpsService.logLines()) l.put(s);
        r.put("log", l);
        call.resolve(r);
    }
}
