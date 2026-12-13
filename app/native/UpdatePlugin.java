package com.markov.mtxdash;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// «Обновить приложение»: смотрим номер сборки в релизе android на GitHub, скачиваем 800mtx-dash.apk
// и открываем системную установку поверх текущей версии (данные остаются).
@CapacitorPlugin(name = "Updater")
public class UpdatePlugin extends Plugin {
    static final String API = "https://api.github.com/repos/markovnick666-a11y/800mtx-dash/releases/tags/android";
    static final String APK = "https://github.com/markovnick666-a11y/800mtx-dash/releases/download/android/800mtx-dash.apk";

    private long curBuild() {
        try {
            PackageInfo pi = getContext().getPackageManager().getPackageInfo(getContext().getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception e) { return 0; }
    }

    private static String get(String u) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(15000); c.setReadTimeout(20000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "mtxdash-app");
        int code = c.getResponseCode();
        if (code != 200) throw new Exception("http " + code);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384]; int n;
        try (InputStream in = c.getInputStream()) { while ((n = in.read(buf)) > 0) bo.write(buf, 0, n); }
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }

    @PluginMethod
    public void check(PluginCall call) {
        new Thread(() -> {
            JSObject r = new JSObject();
            r.put("cur", curBuild());
            try {
                JSONObject j = new JSONObject(get(API));
                String body = j.optString("body", "");
                Matcher m = Pattern.compile("Сборка\\s+(\\d+)").matcher(body);
                long latest = m.find() ? Long.parseLong(m.group(1)) : 0;
                long size = 0;
                JSONArray as = j.optJSONArray("assets");
                if (as != null) for (int i = 0; i < as.length(); i++) {
                    JSONObject a = as.getJSONObject(i);
                    if ("800mtx-dash.apk".equals(a.optString("name"))) size = a.optLong("size", 0);
                }
                r.put("latest", latest);
                r.put("size", size);
                r.put("notes", body);
                call.resolve(r);
            } catch (Exception e) { call.reject("check_failed: " + e.getMessage()); }
        }).start();
    }

    @PluginMethod
    public void canInstall(PluginCall call) {
        JSObject r = new JSObject();
        r.put("ok", Build.VERSION.SDK_INT < 26 || getContext().getPackageManager().canRequestPackageInstalls());
        call.resolve(r);
    }

    // Экран «Разрешить установку из этого источника» для нашего приложения
    @PluginMethod
    public void allowInstall(PluginCall call) {
        Context c = getContext();
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            call.resolve();
        } catch (Exception e) { call.reject("open_failed"); }
    }

    @PluginMethod
    public void download(PluginCall call) {
        new Thread(() -> {
            Context c = getContext();
            try {
                File dir = new File(c.getCacheDir(), "upd");
                dir.mkdirs();
                File f = new File(dir, "800mtx-dash.apk");
                if (f.exists()) f.delete();
                // GitHub отдаёт файл через переадресацию на другой адрес; идём по ней сами
                String u = APK; HttpURLConnection con = null;
                for (int hop = 0; hop < 6; hop++) {
                    con = (HttpURLConnection) new URL(u).openConnection();
                    con.setInstanceFollowRedirects(false);
                    con.setConnectTimeout(15000); con.setReadTimeout(30000);
                    con.setRequestProperty("User-Agent", "mtxdash-app");
                    int code = con.getResponseCode();
                    if (code >= 300 && code < 400) { u = new URL(new URL(u), con.getHeaderField("Location")).toString(); con.disconnect(); continue; }
                    if (code != 200) throw new Exception("http " + code);
                    break;
                }
                long total = con.getContentLengthLong(), got = 0, lastP = -1;
                byte[] buf = new byte[65536]; int n;
                try (InputStream in = con.getInputStream(); FileOutputStream o = new FileOutputStream(f)) {
                    while ((n = in.read(buf)) > 0) {
                        o.write(buf, 0, n); got += n;
                        long p = total > 0 ? got * 100 / total : -1;
                        if (p != lastP) { lastP = p; JSObject e = new JSObject(); e.put("p", p); e.put("got", got); notifyListeners("progress", e); }
                    }
                }
                // Проверяем, что это наше приложение и сборка не старее установленной
                PackageInfo pi = c.getPackageManager().getPackageArchiveInfo(f.getAbsolutePath(), 0);
                if (pi == null || !c.getPackageName().equals(pi.packageName)) { f.delete(); throw new Exception("bad_apk"); }
                long vc = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
                if (vc < curBuild()) { f.delete(); throw new Exception("older"); }
                JSObject r = new JSObject(); r.put("build", vc); r.put("size", got);
                call.resolve(r);
            } catch (Exception e) { call.reject("download_failed: " + e.getMessage()); }
        }).start();
    }

    @PluginMethod
    public void install(PluginCall call) {
        Context c = getContext();
        File f = new File(new File(c.getCacheDir(), "upd"), "800mtx-dash.apk");
        if (!f.isFile()) { call.reject("no_file"); return; }
        try {
            Uri u = FileProvider.getUriForFile(c, c.getPackageName() + ".fileprovider", f);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(u, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            call.resolve();
        } catch (Exception e) { call.reject("install_failed: " + e.getMessage()); }
    }
}
