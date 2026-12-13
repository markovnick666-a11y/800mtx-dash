package com.markov.mtxdash;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.location.GnssStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import com.getcapacitor.JSObject;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

// Своя служба GPS: спутники напрямую (GPS_PROVIDER), без Google-сервисов, с журналом для диагностики.
// Точки копятся в памяти, поэтому если экран приложения «спал», трек дописывается, когда оно проснётся.
public class GpsService extends Service {
    static final String CH = "gps_track";
    static final int NID = 8001;
    static volatile boolean running = false;
    static final ArrayDeque<JSObject> buf = new ArrayDeque<>();
    static final ArrayDeque<String> log = new ArrayDeque<>();
    static long seq = 0, lastGpsT = 0, lastNetT = 0, startT = 0;
    static int sats = 0, used = 0; static float cn0 = 0;
    static boolean gpsOn = true, netOn = false;
    static volatile boolean appGone = false;
    static long lastMoveT = 0;
    static GpsPlugin sink = null;

    private LocationManager lm;
    private PowerManager.WakeLock wl;
    private final Handler h = new Handler(Looper.getMainLooper());
    private boolean gapLogged = false;
    private GnssStatus.Callback gnss;
    private BroadcastReceiver scr;

    static synchronized void note(String s) {
        String t = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        log.addLast(t + " " + s);
        while (log.size() > 400) log.removeFirst();
    }
    static synchronized List<JSObject> since(long s) {
        List<JSObject> r = new ArrayList<>();
        for (JSObject o : buf) if (o.optLong("seq") > s) r.add(o);
        return r;
    }
    static synchronized List<String> logLines() { return new ArrayList<>(log); }

    private final LocationListener gpsL = new LocationListener() {
        @Override public void onLocationChanged(Location l) { got(l, "gps"); }
        @Override public void onProviderDisabled(String p) { gpsOn = false; note("GPS выключен в настройках телефона"); }
        @Override public void onProviderEnabled(String p) { gpsOn = true; note("GPS включён"); }
        @Override public void onStatusChanged(String p, int s, Bundle b) { }
    };
    private final LocationListener netL = new LocationListener() {
        @Override public void onLocationChanged(Location l) { got(l, "net"); }
        @Override public void onProviderDisabled(String p) { netOn = false; }
        @Override public void onProviderEnabled(String p) { netOn = true; }
        @Override public void onStatusChanged(String p, int s, Bundle b) { }
    };

    private void got(Location l, String src) {
        long now = System.currentTimeMillis();
        if ("gps".equals(src)) {
            if (gapLogged && lastGpsT > 0) note("GPS вернулся через " + ((now - lastGpsT) / 1000) + " с, спутники " + used + "/" + sats);
            gapLogged = false; lastGpsT = now;
            if (l.hasSpeed() && l.getSpeed() > 2) lastMoveT = now;
        } else {
            if (now - lastGpsT < 15000) return;          // есть спутники — точки по вышкам и Wi-Fi не нужны
            lastNetT = now;
        }
        JSObject o = new JSObject();
        synchronized (GpsService.class) {
            o.put("seq", ++seq);
            o.put("lat", l.getLatitude()); o.put("lon", l.getLongitude());
            o.put("acc", l.hasAccuracy() ? l.getAccuracy() : 999);
            if (l.hasSpeed()) o.put("spd", l.getSpeed());
            if (l.hasAltitude()) o.put("alt", l.getAltitude());
            if (l.hasBearing()) o.put("hdg", l.getBearing());
            if (Build.VERSION.SDK_INT >= 26 && l.hasVerticalAccuracy()) o.put("altAcc", l.getVerticalAccuracyMeters());
            o.put("t", l.getTime() > 0 && Math.abs(l.getTime() - now) < 60000 ? l.getTime() : now);
            o.put("src", src); o.put("sats", sats); o.put("used", used);
            buf.addLast(o);
            while (buf.size() > 5000) buf.removeFirst();
        }
        GpsPlugin p = sink; if (p != null) p.emit(o);
    }

    private final Runnable watch = new Runnable() {
        @Override public void run() {
            long now = System.currentTimeMillis();
            if (lastGpsT > 0 && now - lastGpsT > 8000 && !gapLogged) {
                gapLogged = true;
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                String extra = "";
                try { if (pm.isPowerSaveMode()) extra += ", включено энергосбережение"; if (Build.VERSION.SDK_INT >= 23 && pm.isDeviceIdleMode()) extra += ", телефон в режиме сна (Doze)"; } catch (Exception e) { }
                note("Нет точек GPS 8 с: спутников видно " + sats + ", в расчёте " + used + (cn0 > 0 ? ", сигнал " + Math.round(cn0) + " дБ" : "") + (gpsOn ? "" : ", GPS выключен") + extra);
            }
            if (appGone && now - lastMoveT > 30 * 60000L) { note("Приложение закрыто и 30 мин стоянки: GPS выключен"); stopSelf(); return; }
            h.postDelayed(this, 2000);
        }
    };

    @Override public IBinder onBind(Intent i) { return null; }

    @SuppressLint("MissingPermission")
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && "stop".equals(intent.getAction())) { stopSelf(); return START_NOT_STICKY; }
        promote();
        if (running) return START_STICKY;
        running = true; startT = System.currentTimeMillis(); lastMoveT = startT;
        note(intent == null ? "Служба GPS перезапущена системой" : "Служба GPS запущена");
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mtxdash:gps");
            wl.setReferenceCounted(false); wl.acquire(12 * 3600 * 1000L);
        } catch (Exception e) { note("Не удалось удержать процессор: " + e.getMessage()); }
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        try {
            gpsOn = lm.isProviderEnabled(LocationManager.GPS_PROVIDER);
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, gpsL, Looper.getMainLooper());
            if (!gpsOn) note("GPS выключен в настройках телефона");
        } catch (SecurityException e) { note("Нет разрешения на геопозицию"); }
        catch (Exception e) { note("GPS недоступен: " + e.getMessage()); }
        try {
            if (lm.getAllProviders().contains(LocationManager.NETWORK_PROVIDER)) {
                netOn = lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000, 0, netL, Looper.getMainLooper());
            }
        } catch (Exception e) { }
        if (Build.VERSION.SDK_INT >= 24) {
            gnss = new GnssStatus.Callback() {
                @Override public void onSatelliteStatusChanged(GnssStatus s) {
                    int n = s.getSatelliteCount(), u = 0; float sum = 0;
                    for (int i = 0; i < n; i++) if (s.usedInFix(i)) { u++; sum += s.getCn0DbHz(i); }
                    sats = n; used = u; cn0 = u > 0 ? sum / u : 0;
                }
                @Override public void onStopped() { note("Приёмник GPS остановлен системой"); }
            };
            try { lm.registerGnssStatusCallback(gnss, h); } catch (SecurityException e) { } catch (Exception e) { }
        }
        scr = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                String a = i.getAction();
                if (Intent.ACTION_SCREEN_OFF.equals(a)) note("Экран погас");
                else if (Intent.ACTION_SCREEN_ON.equals(a)) note("Экран включён");
                else if (PowerManager.ACTION_POWER_SAVE_MODE_CHANGED.equals(a)) {
                    try { note(((PowerManager) getSystemService(POWER_SERVICE)).isPowerSaveMode() ? "Включилось энергосбережение" : "Энергосбережение выключено"); } catch (Exception e) { }
                }
            }
        };
        IntentFilter f = new IntentFilter(); f.addAction(Intent.ACTION_SCREEN_OFF); f.addAction(Intent.ACTION_SCREEN_ON); f.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        try { registerReceiver(scr, f); } catch (Exception e) { }
        h.postDelayed(watch, 2000);
        return START_STICKY;
    }

    private void promote() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CH) == null) {
            NotificationChannel ch = new NotificationChannel(CH, "Запись трека", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false); nm.createNotificationChannel(ch);
        }
        Intent open = getPackageManager().getLaunchIntentForPackage(getPackageName());
        PendingIntent pi = open == null ? null : PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CH) : new Notification.Builder(this);
        b.setContentTitle("800MT-X Dash").setContentText("GPS работает, трек пишется").setSmallIcon(getApplicationInfo().icon).setOngoing(true);
        if (pi != null) b.setContentIntent(pi);
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NID, b.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            else startForeground(NID, b.build());
        } catch (Exception e) { note("Не удалось закрепить службу: " + e.getClass().getSimpleName()); }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) { note("Приложение смахнули из недавних, GPS продолжает работать"); super.onTaskRemoved(rootIntent); }

    @Override
    public void onDestroy() {
        running = false;
        note("Служба GPS остановлена");
        h.removeCallbacksAndMessages(null);
        try { if (lm != null) { lm.removeUpdates(gpsL); lm.removeUpdates(netL); if (gnss != null && Build.VERSION.SDK_INT >= 24) lm.unregisterGnssStatusCallback(gnss); } } catch (Exception e) { }
        try { if (scr != null) unregisterReceiver(scr); } catch (Exception e) { }
        try { if (wl != null && wl.isHeld()) wl.release(); } catch (Exception e) { }
        super.onDestroy();
    }

    @Override
    public void onLowMemory() { note("Мало памяти: система может выгрузить приложение"); super.onLowMemory(); }
}
