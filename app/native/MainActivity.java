package com.markov.mtxdash;

import android.os.Bundle;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(MediaCtlPlugin.class);
        registerPlugin(SosPlugin.class);
        super.onCreate(savedInstanceState);
    }
}
