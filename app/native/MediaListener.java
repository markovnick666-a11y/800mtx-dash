package com.markov.mtxdash;

import android.app.Notification;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;

// Доступ к уведомлениям: Android показывает приложению, какая музыка играет,
// а ещё так видим уведомления CFMOTO Ride (вибрация на стоянке, геозона, ошибки T-Box)
public class MediaListener extends NotificationListenerService {
    static final ArrayList<JSONObject> cfNotes = new ArrayList<>();

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            if (sbn == null || sbn.getPackageName() == null || !sbn.getPackageName().startsWith("com.cfmoto")) return;
            Bundle x = sbn.getNotification().extras;
            String title = x == null ? "" : String.valueOf(x.getCharSequence(Notification.EXTRA_TITLE, ""));
            CharSequence big = x == null ? null : x.getCharSequence(Notification.EXTRA_BIG_TEXT);
            String text = x == null ? "" : String.valueOf(big != null ? big : x.getCharSequence(Notification.EXTRA_TEXT, ""));
            if (title.isEmpty() && text.isEmpty()) return;
            JSONObject o = new JSONObject();
            o.put("t", sbn.getPostTime() > 0 ? sbn.getPostTime() : System.currentTimeMillis());
            o.put("title", title); o.put("text", text);
            synchronized (cfNotes) {
                for (JSONObject n : cfNotes) if (n.optString("title").equals(title) && n.optString("text").equals(text) && Math.abs(n.optLong("t") - o.optLong("t")) < 5000) return;
                cfNotes.add(o); while (cfNotes.size() > 40) cfNotes.remove(0);
            }
        } catch (Exception e) { }
    }

    static String notesJson(long since) {
        JSONArray a = new JSONArray();
        synchronized (cfNotes) { for (JSONObject n : cfNotes) if (n.optLong("t") > since) a.put(n); }
        return a.toString();
    }
}
