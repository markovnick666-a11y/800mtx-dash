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
        String joined = String.join(" | ", seq.subList(0, Math.min(seq.size(), 80)));
        boolean veh = joined.contains("VIN") || joined.contains("Всего поездки") || joined.contains("Total mileage");
        boolean main = joined.contains("Моя поездка") || joined.contains("Топливо") || joined.contains("Расстояние") || joined.contains("My ride") || joined.contains("Fuel");
        synchronized (SosA11y.class) { if (seq.size() > 3 && (veh || main)) cf.put(veh ? "_veh" : "_seq", joined); }
        if (main && !veh) cfWalk(root, 0, new String[1]);
        cfAt = now;
        if (now >= cfScanUntil) return;
        if (cfStep == 0 && !main) { if (now - cfStepAt > 1200 && cfClick(root, "Автомобиль", "Vehicle", "Car")) cfStepAt = now; return; }   // сначала — на главную вкладку
        if (cfStep == 0 && cfScrolls < 3) {   // авто-сбор: листаем главный экран вниз, чтобы прочитать всё
            List<AccessibilityNodeInfo> sc = root.findAccessibilityNodeInfosByViewId(root.getPackageName() + ":id/pageScroll");
            if (!sc.isEmpty() && sc.get(0).performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) { cfScrolls++; return; }
            cfScrolls = 3;
        }
        // затем: вкладка «Мое» → «Мой автомобиль» (там пробег, напряжение, сигнал) → назад на «Автомобиль»
        if (now - cfStepAt < 1200) return;
        if (cfStep == 0 && cfScrolls >= 3) { if (cfClick(root, "Мое", "Me", "Mine")) { cfStep = 1; cfStepAt = now; } }
        else if (cfStep == 1) { if (cfClick(root, "Мой автомобиль", "My vehicle", "My Vehicle", "My Car")) { cfStep = 2; cfStepAt = now; } }
        else if (cfStep == 2 && veh) { performGlobalAction(GLOBAL_ACTION_BACK); cfStep = 3; cfStepAt = now; }
        else if (cfStep == 3) { if (cfClick(root, "Автомобиль", "Vehicle", "Car")) { cfStep = 4; cfStepAt = now; } }
    }
    static volatile int cfStep = 0; static volatile long cfStepAt = 0;
    static volatile SosA11y inst = null;
    @Override protected void onServiceConnected() { super.onServiceConnected(); inst = this; }
    @Override public void onDestroy() { if (inst == this) inst = null; super.onDestroy(); }
    // во время авто-сбора экран может стоять без событий — подталкиваем чтение сами
    static void scanTick() {
        SosA11y s = inst; if (s == null) return;
        try { AccessibilityNodeInfo r = s.getRootInActiveWindow(); if (r != null && String.valueOf(r.getPackageName()).startsWith("com.cfmoto")) { cfLastRead = 0; s.cfRead(r); } } catch (Exception e) { }
    }
    private boolean cfClick(AccessibilityNodeInfo root, String... texts) {
        for (String t : texts) {
            for (AccessibilityNodeInfo n : root.findAccessibilityNodeInfosByText(t)) {
                CharSequence tx = n.getText(); if (tx == null || !tx.toString().trim().equalsIgnoreCase(t)) continue;
                AccessibilityNodeInfo c = n; while (c != null && !c.isClickable()) c = c.getParent();
                if (c != null && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
            }
        }
        return false;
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
