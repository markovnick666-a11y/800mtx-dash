package com.markov.mtxdash;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(MediaCtlPlugin.class);
        registerPlugin(SosPlugin.class);
        registerPlugin(SharePlugin.class);
        registerPlugin(SysPlugin.class);
        registerPlugin(GpsPlugin.class);
        registerPlugin(BackupPlugin.class);
        registerPlugin(UpdatePlugin.class);
        registerPlugin(WebUpdPlugin.class);
        GpsService.appGone = false;
        super.onCreate(savedInstanceState);
        SharePlugin.got(getIntent());
    }

    // Сторож чёрного экрана: если WebView не отрисовал страницу (процесс отрисовки не стартовал после
    // перезапуска/переустановки), сначала перезагружаем страницу, а если не помогло — перезапускаем приложение.
    private static int wdTries = 0;
    private final Handler wd = new Handler(Looper.getMainLooper());
    private boolean wdAnswered;

    @Override
    public void onResume() {
        super.onResume();
        wd.removeCallbacksAndMessages(null);
        wd.postDelayed(this::wdCheck, 9000);
    }

    @Override
    public void onPause() {
        wd.removeCallbacksAndMessages(null);
        super.onPause();
    }

    private void wdCheck() {
        try {
            final WebView w = bridge != null ? bridge.getWebView() : null;
            if (w == null) return;
            wdAnswered = false;
            w.evaluateJavascript("(window.__alive ? 1 : 0) + ''", v -> {
                wdAnswered = true;
                if (v != null && v.contains("1")) { wdTries = 0; return; }
                wdFix(w);
            });
            wd.postDelayed(() -> { if (!wdAnswered) wdFix(w); }, 4000);
        } catch (Exception e) { }
    }

    private void wdFix(WebView w) {
        wdTries++;
        GpsService.note("Чёрный экран: попытка " + wdTries);
        if (wdTries == 1) { try { w.reload(); } catch (Exception e) { } wd.postDelayed(this::wdCheck, 9000); return; }
        if (wdTries == 2) {   // перезапуск процесса: через секунду открываем приложение заново
            try {
                Intent i = getPackageManager().getLaunchIntentForPackage(getPackageName());
                if (i != null) {
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                    PendingIntent pi = PendingIntent.getActivity(this, 77, i, PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                    AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
                    if (am != null) am.set(AlarmManager.RTC, System.currentTimeMillis() + 1000, pi);
                }
            } catch (Exception e) { }
            finishAffinity();
            android.os.Process.killProcess(android.os.Process.myPid());
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        SharePlugin.got(intent);
    }

    @Override
    public void onDestroy() {
        if (isFinishing()) { GpsService.appGone = true; GpsService.note("Приложение закрыто"); }
        super.onDestroy();
    }
}
