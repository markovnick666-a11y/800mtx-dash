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
        r.put("active", am().isMusicActive());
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
}
