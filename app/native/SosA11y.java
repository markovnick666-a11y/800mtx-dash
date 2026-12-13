package com.markov.mtxdash;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;

// Служба для SOS: нажимает «Отправить» в WhatsApp только сразу после SOS (20 с) и только если в поле сообщения текст SOS.
// В остальное время ничего не делает.
public class SosA11y extends AccessibilityService {
    static volatile long armUntil = 0, sentAt = 0;

    static boolean isOn(Context c) {
        String s = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return s != null && s.contains(c.getPackageName() + "/") && s.contains("SosA11y");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (System.currentTimeMillis() > armUntil) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        String pkg = String.valueOf(root.getPackageName());
        if (!pkg.startsWith("com.whatsapp")) return;
        List<AccessibilityNodeInfo> en = root.findAccessibilityNodeInfosByViewId(pkg + ":id/entry");
        if (!en.isEmpty()) { CharSequence t = en.get(0).getText(); if (t == null || !t.toString().contains("SOS")) return; }
        AccessibilityNodeInfo btn = null;
        for (AccessibilityNodeInfo n : root.findAccessibilityNodeInfosByViewId(pkg + ":id/send")) if (n.isVisibleToUser()) { btn = n; break; }
        if (btn == null) for (String d : new String[] { "Send", "Отправить" }) {
            for (AccessibilityNodeInfo n : root.findAccessibilityNodeInfosByText(d)) {
                CharSequence cd = n.getContentDescription();
                if (cd != null && d.contentEquals(cd) && n.isVisibleToUser()) { btn = n; break; }
            }
            if (btn != null) break;
        }
        if (btn == null) return;
        AccessibilityNodeInfo c = btn;
        while (c != null && !c.isClickable()) c = c.getParent();
        if (c == null) return;
        if (c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            armUntil = 0; sentAt = System.currentTimeMillis();
            new Handler(Looper.getMainLooper()).postDelayed(() -> {   // возвращаем в приборку
                Intent i = getPackageManager().getLaunchIntentForPackage(getPackageName());
                if (i != null) { i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT); startActivity(i); }
            }, 1500);
        }
    }

    @Override
    public void onInterrupt() {}
}
