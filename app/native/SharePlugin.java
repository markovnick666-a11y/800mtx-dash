package com.markov.mtxdash;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

// «Поделиться → 800MT-X Dash» из YouTube: ссылка приходит сюда и открывается на месте Trip A.
@CapacitorPlugin(name = "ShareIn")
public class SharePlugin extends Plugin {
    static String pending = null;
    static SharePlugin inst = null;

    @Override
    public void load() { inst = this; }

    static void got(Intent i) {
        if (i == null || !Intent.ACTION_SEND.equals(i.getAction())) return;
        String t = i.getStringExtra(Intent.EXTRA_TEXT);
        if (t == null) return;
        pending = t;
        if (inst != null) { JSObject o = new JSObject(); o.put("text", t); inst.notifyListeners("shared", o); }
    }

    @PluginMethod
    public void take(PluginCall call) { JSObject o = new JSObject(); o.put("text", pending); pending = null; call.resolve(o); }

    @PluginMethod
    public void clip(PluginCall call) {
        JSObject o = new JSObject();
        try {
            ClipboardManager cm = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData d = cm.getPrimaryClip();
            if (d != null && d.getItemCount() > 0) { CharSequence t = d.getItemAt(0).coerceToText(getContext()); if (t != null) o.put("text", t.toString()); }
        } catch (Exception e) {}
        call.resolve(o);
    }
}
