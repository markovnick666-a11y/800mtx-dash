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
import java.util.LinkedHashMap;
import org.json.JSONObject;

// Служба для SOS: нажимает «Отправить» в WhatsApp только сразу после SOS (20 с) и только если в поле сообщения текст SOS.
// В остальное время ничего не делает.
public class SosA11y extends AccessibilityService {
    static volatile long armUntil = 0, sentAt = 0;
    // CFMOTO Ride: пока его экран открыт, запоминаем все подписи и цифры (топливо, пробег и т.д.) — только чтение
    static volatile long cfAt = 0, cfScanUntil = 0, cfLastRead = 0;
    static volatile int cfScrolls = 0;
    static final LinkedHashMap<String, String> cf = new LinkedHashMap<>();
    static synchronized String cfJson() { try { JSONObject o = new JSONObject(); for (java.util.Map.Entry<String, String> x : cf.entrySet()) o.put(x.getKey(), x.getValue()); return o.toString(); } catch (Exception ex) { return "{}"; } }
    private void cfWalk(AccessibilityNodeInfo n, int depth, String lastLbl[]) {
        if (n == null || depth > 40) return;
        CharSequence t = n.getText();
        String id = n.getViewIdResourceName();
        if (t != null && t.length() > 0 && t.length() < 60) {
            String key = id != null ? id.substring(id.lastIndexOf('/') + 1) : "";
            String val = t.toString().trim();
            synchronized (SosA11y.class) {
                if (!key.isEmpty()) cf.put(key, val);
                if (lastLbl[0] != null && val.matches(".*\\d.*") && !lastLbl[0].matches(".*\\d.*")) cf.put("lbl:" + lastLbl[0], val);
            }
            lastLbl[0] = val;
        }
        for (int i = 0; i < n.getChildCount(); i++) cfWalk(n.getChild(i), depth + 1, lastLbl);
    }
    private void cfSeq(AccessibilityNodeInfo n, int depth, java.util.List<String> out) {
        if (n == null || depth > 40) return;
        CharSequence t = n.getText();
        if (t != null && t.length() > 0 && t.length() < 60) out.add(t.toString().replace('|', '/').trim());
        for (int i = 0; i < n.getChildCount(); i++) cfSeq(n.getChild(i), depth + 1, out);
    }
    private void cfRead(AccessibilityNodeInfo root) {
        long now = System.currentTimeMillis();
        if (now - cfLastRead < 700) return; cfLastRead = now;
        java.util.ArrayList<String> seq = new java.util.ArrayList<>();
        cfSeq(root, 0, seq);
        synchronized (SosA11y.class) { if (seq.size() > 3) cf.put("_seq", String.join(" | ", seq.subList(0, Math.min(seq.size(), 80)))); }
        cfWalk(root, 0, new String[1]); cfAt = now;
        if (now < cfScanUntil && cfScrolls < 3) {   // авто-сбор: листаем экран вниз, чтобы прочитать всё
            List<AccessibilityNodeInfo> sc = root.findAccessibilityNodeInfosByViewId(root.getPackageName() + ":id/pageScroll");
            if (!sc.isEmpty() && sc.get(0).performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) cfScrolls++;
        }
    }

    static boolean isOn(Context c) {
        String s = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return s != null && s.contains(c.getPackageName() + "/") && s.contains("SosA11y");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        CharSequence ep = e.getPackageName();
        if (ep != null && ep.toString().startsWith("com.cfmoto")) { AccessibilityNodeInfo r = getRootInActiveWindow(); if (r != null && String.valueOf(r.getPackageName()).startsWith("com.cfmoto")) cfRead(r); return; }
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
