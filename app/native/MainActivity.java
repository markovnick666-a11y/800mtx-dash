package com.markov.mtxdash;

import android.content.Intent;
import android.os.Bundle;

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
