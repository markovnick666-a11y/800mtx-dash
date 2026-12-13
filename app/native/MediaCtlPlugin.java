package com.markov.mtxdash;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import android.media.AudioPlaybackConfiguration;
import android.media.AudioAttributes;
import android.os.Build;
import com.getcapacitor.JSArray;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import android.graphics.Bitmap;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.util.List;

// Мини-плеер: управление музыкой из любого приложения (Spotify, YouTube Music и т.д.).
// Кнопки работают через медиа-клавиши без разрешений; название трека видно, если дать доступ к уведомлениям.
@CapacitorPlugin(name = "MediaCtl")
public class MediaCtlPlugin extends Plugin {
    private boolean access = false;

    private AudioManager am() { return (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE); }

    private MediaController top() {
        try {
            MediaSessionManager m = (MediaSessionManager) getContext().getSystemService(Context.MEDIA_SESSION_SERVICE);
            List<MediaController> l = m.getActiveSessions(new ComponentName(getContext(), MediaListener.class));
            access = true;
            String own = getContext().getPackageName();
            MediaController first = null;
            for (MediaController c : l) {
                if (own.equals(c.getPackageName())) continue;
                if (first == null) first = c;
                PlaybackState s = c.getPlaybackState();
                if (s != null && s.getState() == PlaybackState.STATE_PLAYING) return c;
            }
            return first;
        } catch (SecurityException e) {
            access = false;
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    @PluginMethod
    public void key(PluginCall call) {
        String cmd = call.getString("cmd", "toggle");
        MediaController mc = top();
        // Если играет что-то, чьей сессии мы не видим (например, Apple Music без доступа или вне списка), а найденная сессия стоит — шлём медиа-клавишу системе: она попадёт в то, что играет сейчас
        if (mc != null) {
            PlaybackState ps = mc.getPlaybackState();
            boolean mcPlaying = ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
            if (!mcPlaying && playingNow()) mc = null;
        }
        if (mc != null) {
            MediaController.TransportControls t = mc.getTransportControls();
            if ("next".equals(cmd)) t.skipToNext();
            else if ("prev".equals(cmd)) t.skipToPrevious();
            else {
                PlaybackState s = mc.getPlaybackState();
                if (s != null && s.getState() == PlaybackState.STATE_PLAYING) t.pause(); else t.play();
            }
        } else {
            int code = "next".equals(cmd) ? KeyEvent.KEYCODE_MEDIA_NEXT : "prev".equals(cmd) ? KeyEvent.KEYCODE_MEDIA_PREVIOUS : KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
            long now = SystemClock.uptimeMillis();
            am().dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0));
            am().dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0));
        }
        call.resolve();
    }

    @PluginMethod
    public void state(PluginCall call) {
        JSObject r = new JSObject();
        r.put("active", playingNow());
        MediaController c = top();
        r.put("access", access);
        if (c != null) {
            PlaybackState s = c.getPlaybackState();
            r.put("playing", s != null && s.getState() == PlaybackState.STATE_PLAYING);
            MediaMetadata md = c.getMetadata();
            if (md != null) {
                r.put("title", md.getString(MediaMetadata.METADATA_KEY_TITLE));
                r.put("artist", md.getString(MediaMetadata.METADATA_KEY_ARTIST));
            }
            try {
                PackageManager pm = getContext().getPackageManager();
                r.put("app", pm.getApplicationLabel(pm.getApplicationInfo(c.getPackageName(), 0)).toString());
            } catch (Exception e) {
                r.put("app", c.getPackageName());
            }
        }
        call.resolve(r);
    }

    @PluginMethod
    public void openAccess(PluginCall call) {
        Intent i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getContext().startActivity(i);
        call.resolve();
    }

    // Играет ли что-то сейчас: isMusicActive на части прошивок молчит для Apple Music, поэтому смотрим и активные аудиопотоки
    private boolean playingNow() {
        try { if (am().isMusicActive()) return true; } catch (Exception e) { }
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                for (AudioPlaybackConfiguration c : am().getActivePlaybackConfigurations()) {
                    int u = c.getAudioAttributes().getUsage();
                    if (u == AudioAttributes.USAGE_MEDIA || u == AudioAttributes.USAGE_GAME || u == AudioAttributes.USAGE_UNKNOWN) return true;
                }
            } catch (Exception e) { }
        }
        return false;
    }

    private List<MediaController> all() {
        try {
            MediaSessionManager m = (MediaSessionManager) getContext().getSystemService(Context.MEDIA_SESSION_SERVICE);
            List<MediaController> l = m.getActiveSessions(new ComponentName(getContext(), MediaListener.class));
            access = true; return l;
        } catch (SecurityException e) { access = false; return null; } catch (Exception e) { return null; }
    }

    @PluginMethod
    public void sessions(PluginCall call) {
        JSObject r = new JSObject(); JSArray a = new JSArray();
        List<MediaController> l = all();
        if (l != null) for (MediaController c : l) {
            JSObject o = new JSObject(); o.put("pkg", c.getPackageName());
            PlaybackState s = c.getPlaybackState(); o.put("state", s == null ? -1 : s.getState());
            MediaMetadata md = c.getMetadata(); if (md != null) o.put("title", md.getString(MediaMetadata.METADATA_KEY_TITLE));
            a.put(o);
        }
        r.put("access", access); r.put("active", playingNow()); r.put("list", a);
        call.resolve(r);
    }

    private MediaController ytc() {
        List<MediaController> l = all(); if (l == null) return null;
        for (MediaController c : l) if ("com.google.android.youtube".equals(c.getPackageName()) || "app.revanced.android.youtube".equals(c.getPackageName())) return c;
        return null;
    }

    // Что сейчас в приложении YouTube: название, канал, длительность и секунда воспроизведения
    @PluginMethod
    public void yt(PluginCall call) {
        JSObject r = new JSObject();
        MediaController c = ytc();
        r.put("access", access);
        if (c == null) { r.put("found", false); call.resolve(r); return; }
        r.put("found", true);
        MediaMetadata md = c.getMetadata();
        if (md != null) {
            r.put("title", md.getString(MediaMetadata.METADATA_KEY_TITLE));
            r.put("artist", md.getString(MediaMetadata.METADATA_KEY_ARTIST));
            r.put("dur", md.getLong(MediaMetadata.METADATA_KEY_DURATION));
            r.put("mid", md.getString(MediaMetadata.METADATA_KEY_MEDIA_ID));
        }
        PlaybackState s = c.getPlaybackState();
        if (s != null) {
            long pos = s.getPosition();
            boolean pl = s.getState() == PlaybackState.STATE_PLAYING;
            if (pl && s.getLastPositionUpdateTime() > 0) pos += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
            r.put("pos", pos); r.put("playing", pl); r.put("state", s.getState());
        }
        call.resolve(r);
    }

    @PluginMethod
    public void ytPause(PluginCall call) {
        MediaController c = ytc(); if (c != null) try { c.getTransportControls().pause(); } catch (Exception e) { }
        call.resolve();
    }

    // Поиск видео по названию: первые результаты со страницы поиска YouTube (id, название, длительность)
    @PluginMethod
    public void ytFind(PluginCall call) {
        final String q = call.getString("q", "");
        new Thread(() -> {
            try {
                HttpURLConnection h = (HttpURLConnection) new URL("https://www.youtube.com/results?hl=en&search_query=" + URLEncoder.encode(q, "UTF-8")).openConnection();
                h.setConnectTimeout(8000); h.setReadTimeout(10000);
                h.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36");
                h.setInstanceFollowRedirects(true);
                h.setRequestProperty("Accept-Language", "en");
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(h.getInputStream(), "UTF-8"))) { String line; while ((line = br.readLine()) != null && sb.length() < 3000000) sb.append(line); }
                String html = sb.toString();
                int code = h.getResponseCode(); String fin = h.getURL().getHost();
                JSArray a = new JSArray();
                Matcher m = Pattern.compile("\\x22videoRenderer\\x22:\\{\\x22videoId\\x22:\\x22([\\w-]{11})\\x22").matcher(html);
                int n = 0;
                while (m.find() && n < 6) {
                    String chunk = html.substring(m.end(), Math.min(html.length(), m.end() + 6000));
                    JSObject o = new JSObject(); o.put("id", m.group(1));
                    Matcher t = Pattern.compile("\\x22title\\x22:\\{\\x22runs\\x22:\\[\\{\\x22text\\x22:\\x22((?:[^\\x22\\\\]|\\\\.)*)\\x22").matcher(chunk);
                    if (t.find()) o.put("title", t.group(1));
                    Matcher d = Pattern.compile("\\x22lengthText\\x22:.{0,300}?\\x22simpleText\\x22:\\x22([\\d:]+)\\x22").matcher(chunk);
                    if (d.find()) o.put("len", d.group(1));
                    Matcher ch = Pattern.compile("\\x22ownerText\\x22:\\{\\x22runs\\x22:\\[\\{\\x22text\\x22:\\x22((?:[^\\x22\\\\]|\\\\.)*)\\x22").matcher(chunk);
                    if (ch.find()) o.put("ch", ch.group(1));
                    a.put(o); n++;
                }
                if (n == 0) {   // другой формат страницы: берём просто id видео по порядку
                    Matcher g = Pattern.compile("\\x22videoId\\x22:\\x22([\\w-]{11})\\x22").matcher(html);
                    java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
                    while (g.find() && ids.size() < 6) ids.add(g.group(1));
                    for (String id : ids) { JSObject o = new JSObject(); o.put("id", id); a.put(o); }
                }
                JSObject r = new JSObject(); r.put("items", a); r.put("code", code); r.put("host", fin); r.put("bytes", html.length()); call.resolve(r);
            } catch (Exception e) { call.reject("search_failed: " + e.getClass().getSimpleName()); }
        }).start();
    }

    // Обложка трека для мини-плеера (маленькая картинка JPEG)
    @PluginMethod
    public void art(PluginCall call) {
        JSObject r = new JSObject();
        try {
            MediaController c = top();
            MediaMetadata md = c == null ? null : c.getMetadata();
            Bitmap b = null;
            if (md != null) {
                b = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
                if (b == null) b = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
                if (b == null) b = md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            }
            if (b != null && b.getWidth() > 0 && b.getHeight() > 0) {
                int w = 160, h = Math.max(1, 160 * b.getHeight() / b.getWidth());
                Bitmap sc = Bitmap.createScaledBitmap(b, w, h, true);
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                sc.compress(Bitmap.CompressFormat.JPEG, 80, o);
                r.put("art", "data:image/jpeg;base64," + Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP));
            }
        } catch (Exception e) { }
        call.resolve(r);
    }
}
