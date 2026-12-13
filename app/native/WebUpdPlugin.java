package com.markov.mtxdash;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

// Обновление «по воздуху»: экран приложения (index.html и файлы) скачивается с GitHub без новой APK.
// Новая версия кладётся в папку приложения и включается при следующем запуске или кнопкой «Перезапустить».
// Адрес приложения (https://localhost) не меняется, поэтому журнал, ODO, заправки и настройки остаются.
// Если новая версия трижды подряд не запустилась, приложение само возвращается к прежней.
@CapacitorPlugin(name = "WebUpd")
public class WebUpdPlugin extends Plugin {
    static final String BASE = "https://github.com/markovnick666-a11y/800mtx-dash/releases/download/android/";
    static final String CAP_PREFS = "CapWebViewSettings", CAP_PATH = "serverBasePath";

    private SharedPreferences p() { return getContext().getSharedPreferences("webupd", Context.MODE_PRIVATE); }
    private SharedPreferences cap() { return getContext().getSharedPreferences(CAP_PREFS, Activity.MODE_PRIVATE); }

    private long apkBuild() {
        try {
            PackageInfo pi = getContext().getPackageManager().getPackageInfo(getContext().getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception e) { return 0; }
    }

    private String nativeRev() {
        try {
            int id = getContext().getResources().getIdentifier("native_rev", "string", getContext().getPackageName());
            return id == 0 ? "" : getContext().getString(id);
        } catch (Exception e) { return ""; }
    }

    // Какая версия экрана сейчас стоит. После установки новой APK — та, что внутри APK.
    private long webBuild() {
        SharedPreferences s = p();
        if (s.getLong("apk", -1) != apkBuild()) {
            s.edit().clear().putLong("apk", apkBuild()).putLong("web", apkBuild()).apply();
            deleteBundles(null);
        }
        return s.getLong("web", apkBuild());
    }

    private File root() { return new File(getContext().getFilesDir(), "web"); }

    @Override
    public void load() {
        webBuild();
        // Пробный запуск новой версии: если экран не подтвердил запуск три раза подряд — откат на прежнюю
        SharedPreferences s = p();
        long trial = s.getLong("trial", 0);
        if (trial > 0) {
            int boots = s.getInt("boots", 0) + 1;
            if (boots > 3) {
                String good = s.getString("goodPath", "");
                cap().edit().putString(CAP_PATH, good).apply();
                s.edit().putLong("web", s.getLong("goodWeb", apkBuild())).putLong("bad", trial).remove("trial").remove("boots").apply();
            } else s.edit().putInt("boots", boots).apply();
        }
    }

    private static byte[] fetch(String u, File to) throws Exception {
        HttpURLConnection con = null;
        for (int hop = 0; hop < 6; hop++) {
            con = (HttpURLConnection) new URL(u).openConnection();
            con.setInstanceFollowRedirects(false);
            con.setConnectTimeout(15000); con.setReadTimeout(30000);
            con.setUseCaches(false);
            con.setRequestProperty("User-Agent", "mtxdash-app");
            con.setRequestProperty("Cache-Control", "no-cache");
            int code = con.getResponseCode();
            if (code >= 300 && code < 400) { u = new URL(new URL(u), con.getHeaderField("Location")).toString(); con.disconnect(); continue; }
            if (code != 200) throw new Exception("http " + code);
            break;
        }
        byte[] buf = new byte[65536]; int n;
        if (to != null) {
            try (InputStream in = con.getInputStream(); FileOutputStream o = new FileOutputStream(to)) { while ((n = in.read(buf)) > 0) o.write(buf, 0, n); }
            return null;
        }
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (InputStream in = con.getInputStream()) { while ((n = in.read(buf)) > 0) bo.write(buf, 0, n); }
        return bo.toByteArray();
    }

    private static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[65536]; int n;
        try (InputStream in = new FileInputStream(f)) { while ((n = in.read(buf)) > 0) md.update(buf, 0, n); }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private void deleteBundles(String keep) {
        File[] all = root().listFiles();
        if (all == null) return;
        for (File f : all) if (keep == null || !f.getAbsolutePath().equals(keep)) rm(f);
    }
    private static void rm(File f) { File[] k = f.listFiles(); if (k != null) for (File x : k) rm(x); f.delete(); }

    // Что стоит сейчас и что есть на сервере. Ничего не скачивает, кроме маленького web.json.
    @PluginMethod
    public void check(PluginCall call) {
        new Thread(() -> {
            JSObject r = new JSObject();
            r.put("apk", apkBuild());
            r.put("web", webBuild());
            r.put("native", nativeRev());
            r.put("pending", p().getLong("pending", 0));
            try {
                JSONObject j = new JSONObject(new String(fetch(BASE + "web.json?t=" + System.currentTimeMillis(), null), StandardCharsets.UTF_8));
                long b = j.optLong("build", 0);
                String nr = j.optString("native", "");
                r.put("latest", b);
                r.put("latestVer", j.optString("ver", ""));
                r.put("size", j.optLong("size", 0));
                r.put("needApk", !nativeRev().isEmpty() && !nr.equals(nativeRev()) || nativeRev().isEmpty());
                r.put("bad", p().getLong("bad", 0) == b);
                call.resolve(r);
            } catch (Exception e) { call.reject("check_failed: " + e.getMessage()); }
        }).start();
    }

    // Скачать и распаковать новую версию экрана. После этого она включится при следующем запуске.
    @PluginMethod
    public void download(PluginCall call) {
        new Thread(() -> {
            try {
                JSONObject j = new JSONObject(new String(fetch(BASE + "web.json?t=" + System.currentTimeMillis(), null), StandardCharsets.UTF_8));
                long b = j.optLong("build", 0);
                if (nativeRev().isEmpty() || !nativeRev().equals(j.optString("native", ""))) { call.reject("need_apk"); return; }
                if (b <= webBuild()) { call.reject("up_to_date"); return; }
                if (p().getLong("bad", 0) == b) { call.reject("bad_build"); return; }
                File dir = root(); dir.mkdirs();
                File zip = new File(dir, "dl.zip");
                fetch(BASE + j.optString("zip", "web.zip"), zip);
                String want = j.optString("sha256", "");
                if (want.isEmpty() || !want.equalsIgnoreCase(sha256(zip))) { zip.delete(); call.reject("bad_file"); return; }
                File out = new File(dir, "b" + b), tmp = new File(dir, "tmp");
                rm(tmp); tmp.mkdirs();
                String base = tmp.getCanonicalPath() + File.separator;
                try (ZipInputStream z = new ZipInputStream(new FileInputStream(zip))) {
                    ZipEntry e; byte[] buf = new byte[65536]; int n;
                    while ((e = z.getNextEntry()) != null) {
                        File f = new File(tmp, e.getName());
                        if (!f.getCanonicalPath().startsWith(base)) throw new Exception("bad_entry");
                        if (e.isDirectory()) { f.mkdirs(); continue; }
                        f.getParentFile().mkdirs();
                        try (FileOutputStream o = new FileOutputStream(f)) { while ((n = z.read(buf)) > 0) o.write(buf, 0, n); }
                    }
                }
                zip.delete();
                if (!new File(tmp, "index.html").isFile()) { rm(tmp); call.reject("bad_bundle"); return; }
                rm(out);
                if (!tmp.renameTo(out)) throw new Exception("rename");
                // Включится при следующем запуске; прежняя версия запоминается для отката
                SharedPreferences s = p();
                s.edit().putString("goodPath", cap().getString(CAP_PATH, "")).putLong("goodWeb", webBuild())
                        .putLong("web", b).putLong("trial", b).putInt("boots", 0).putLong("pending", b).apply();
                cap().edit().putString(CAP_PATH, out.getAbsolutePath()).apply();
                // старые версии стираем, кроме новой и той, на которой работаем сейчас
                String now = getBridge().getServerBasePath();
                File[] all = root().listFiles();
                if (all != null) for (File f : all) {
                    String ap = f.getAbsolutePath();
                    if (!ap.equals(out.getAbsolutePath()) && !ap.equals(now) && !ap.equals(s.getString("goodPath", ""))) rm(f);
                }
                JSObject r = new JSObject(); r.put("build", b); r.put("ver", j.optString("ver", "")); call.resolve(r);
            } catch (Exception e) { call.reject("download_failed: " + e.getMessage()); }
        }).start();
    }

    // Включить скачанную версию прямо сейчас (экран перезагрузится)
    @PluginMethod
    public void restart(PluginCall call) {
        String path = cap().getString(CAP_PATH, "");
        call.resolve();
        if (path != null && !path.isEmpty() && new File(path, "index.html").isFile()) getBridge().setServerBasePath(path);
        else getBridge().reload();
    }

    // Экран запустился нормально — новая версия принята, откат больше не нужен
    @PluginMethod
    public void ok(PluginCall call) {
        SharedPreferences s = p();
        String now = getBridge().getServerBasePath();
        String cur = cap().getString(CAP_PATH, "");
        if (s.getLong("trial", 0) > 0 && now != null && now.equals(cur)) s.edit().remove("trial").remove("boots").remove("pending").apply();
        JSObject r = new JSObject(); r.put("web", webBuild()); r.put("apk", apkBuild()); call.resolve(r);
    }
}
