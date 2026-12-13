package com.markov.mtxdash;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import androidx.activity.result.ActivityResult;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

// Автокопии данных в общую папку телефона «Документы/800MTX-Dash». Эта папка остаётся, даже если приложение удалить.
// Пишем без всяких разрешений (MediaStore). После переустановки Android не даёт прочитать старые файлы без согласия,
// поэтому для восстановления пользователь один раз выбирает эту папку в системном окне (доступ к папке запоминается).
@CapacitorPlugin(name = "Backup")
public class BackupPlugin extends Plugin {
    static final String DIR = "800MTX-Dash";
    static final String REL = Environment.DIRECTORY_DOCUMENTS + "/" + DIR + "/";
    static final String PREFIX = "800MTX_backup_";
    static final int KEEP = 10;

    private SharedPreferences prefs() { return getContext().getSharedPreferences("backup", Context.MODE_PRIVATE); }

    private Uri tree() {
        String s = prefs().getString("tree", null);
        if (s == null) return null;
        Uri u = Uri.parse(s);
        // доступ мог пропасть (папку удалили или права отозваны)
        boolean ok = false;
        try {
            for (android.content.UriPermission p : getContext().getContentResolver().getPersistedUriPermissions())
                if (p.getUri().equals(u) && p.isReadPermission() && p.isWritePermission()) ok = true;
        } catch (Exception e) { }
        return ok ? u : null;
    }

    private static File legacyDir() { return new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), DIR); }

    private static boolean isOurs(String n) { return n != null && n.startsWith(PREFIX) && n.endsWith(".json"); }

    // ---------- состояние ----------
    @PluginMethod
    public void info(PluginCall call) {
        JSObject r = new JSObject();
        r.put("tree", tree() != null);
        boolean dir = false;
        try { dir = legacyDir().isDirectory(); } catch (Exception e) { }
        r.put("dirExists", dir);
        r.put("path", "Документы/" + DIR);
        call.resolve(r);
    }

    // ---------- запись ----------
    @PluginMethod
    public void write(PluginCall call) {
        final String name = call.getString("name");
        final String data = call.getString("data");
        if (!isOurs(name) || data == null) { call.reject("bad_args"); return; }
        new Thread(() -> {
            try {
                byte[] b = data.getBytes(StandardCharsets.UTF_8);
                String via;
                Uri t = tree();
                if (t != null) { treeWrite(t, name, b); treeRotate(t); via = "folder"; }
                else if (Build.VERSION.SDK_INT >= 29) { msWrite(name, b); msRotate(); via = "mediastore"; }
                else { legacyWrite(name, b); via = "file"; }
                JSObject r = new JSObject();
                r.put("path", "Документы/" + DIR + "/" + name);
                r.put("via", via);
                r.put("size", b.length);
                call.resolve(r);
            } catch (Exception e) {
                call.reject("write_failed: " + e.getMessage());
            }
        }).start();
    }

    private void msWrite(String name, byte[] b) throws Exception {
        ContentResolver cr = getContext().getContentResolver();
        Uri col = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        Uri uri = null;
        try (Cursor c = cr.query(col, new String[]{ MediaStore.MediaColumns._ID },
                MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                new String[]{ REL, name }, null)) {
            if (c != null && c.moveToFirst()) uri = ContentUris.withAppendedId(col, c.getLong(0));
        }
        if (uri == null) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, REL);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            uri = cr.insert(col, v);
            if (uri == null) throw new Exception("insert");
            try (OutputStream o = cr.openOutputStream(uri, "wt")) { o.write(b); }
            ContentValues d = new ContentValues(); d.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(uri, d, null, null);
        } else {
            try (OutputStream o = cr.openOutputStream(uri, "wt")) { o.write(b); }
        }
    }

    private void msRotate() {
        ContentResolver cr = getContext().getContentResolver();
        Uri col = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        List<Long> ids = new ArrayList<>();
        try (Cursor c = cr.query(col, new String[]{ MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME },
                MediaStore.MediaColumns.RELATIVE_PATH + "=?", new String[]{ REL },
                MediaStore.MediaColumns.DATE_MODIFIED + " DESC")) {
            while (c != null && c.moveToNext()) if (isOurs(c.getString(1))) ids.add(c.getLong(0));
        } catch (Exception e) { return; }
        for (int i = KEEP; i < ids.size(); i++) {
            try { cr.delete(ContentUris.withAppendedId(col, ids.get(i)), null, null); } catch (Exception e) { }
        }
    }

    private void legacyWrite(String name, byte[] b) throws Exception {
        File d = legacyDir();
        if (!d.isDirectory() && !d.mkdirs()) throw new Exception("mkdir");
        File tmp = new File(d, name + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(b); }
        File f = new File(d, name);
        if (f.exists()) f.delete();
        if (!tmp.renameTo(f)) throw new Exception("rename");
        File[] all = d.listFiles((dir, n) -> isOurs(n));
        if (all != null && all.length > KEEP) {
            java.util.Arrays.sort(all, (x, y) -> Long.compare(y.lastModified(), x.lastModified()));
            for (int i = KEEP; i < all.length; i++) all[i].delete();
        }
    }

    // ---------- папка, выбранная пользователем ----------
    static class Doc { String id, name; long mod; Doc(String i, String n, long m) { id = i; name = n; mod = m; } }

    private List<Doc> treeList(Uri t) {
        List<Doc> out = new ArrayList<>();
        ContentResolver cr = getContext().getContentResolver();
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(t, DocumentsContract.getTreeDocumentId(t));
        try (Cursor c = cr.query(kids, new String[]{ DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_LAST_MODIFIED }, null, null, null)) {
            while (c != null && c.moveToNext()) if (isOurs(c.getString(1))) out.add(new Doc(c.getString(0), c.getString(1), c.getLong(2)));
        } catch (Exception e) { }
        Collections.sort(out, (x, y) -> Long.compare(y.mod, x.mod));
        return out;
    }

    private void treeWrite(Uri t, String name, byte[] b) throws Exception {
        ContentResolver cr = getContext().getContentResolver();
        Uri doc = null;
        for (Doc d : treeList(t)) if (d.name.equals(name)) { doc = DocumentsContract.buildDocumentUriUsingTree(t, d.id); break; }
        if (doc == null) {
            Uri parent = DocumentsContract.buildDocumentUriUsingTree(t, DocumentsContract.getTreeDocumentId(t));
            doc = DocumentsContract.createDocument(cr, parent, "application/json", name);
            if (doc == null) throw new Exception("create");
        }
        try (OutputStream o = cr.openOutputStream(doc, "wt")) { o.write(b); }
    }

    private void treeRotate(Uri t) {
        List<Doc> l = treeList(t);
        for (int i = KEEP; i < l.size(); i++) {
            try { DocumentsContract.deleteDocument(getContext().getContentResolver(), DocumentsContract.buildDocumentUriUsingTree(t, l.get(i).id)); } catch (Exception e) { }
        }
    }

    // Системное окно выбора папки, сразу открытое на «Документы/800MTX-Dash»
    @PluginMethod
    public void pickFolder(PluginCall call) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        try {
            String id = "primary:" + Environment.DIRECTORY_DOCUMENTS + (legacyDir().isDirectory() ? "/" + DIR : "");
            i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", id));
        } catch (Exception e) { }
        try { startActivityForResult(call, i, "picked"); }
        catch (Exception e) { call.reject("no_picker"); }
    }

    @ActivityCallback
    private void picked(PluginCall call, ActivityResult res) {
        if (call == null) return;
        Intent d = res.getData();
        if (res.getResultCode() != Activity.RESULT_OK || d == null || d.getData() == null) { JSObject r = new JSObject(); r.put("ok", false); call.resolve(r); return; }
        Uri u = d.getData();
        try {
            getContext().getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception e) { }
        prefs().edit().putString("tree", u.toString()).apply();
        JSObject r = new JSObject();
        r.put("ok", true);
        String name = "";
        try { String id = DocumentsContract.getTreeDocumentId(u); name = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id; } catch (Exception e) { }
        r.put("folder", name);
        r.put("count", treeList(u).size());
        call.resolve(r);
    }

    // ---------- чтение ----------
    // Список копий (новые первыми) из выбранной папки, а на старых Android — прямо из «Документы/800MTX-Dash»
    @PluginMethod
    public void list(PluginCall call) {
        JSArray a = new JSArray();
        Uri t = tree();
        if (t != null) {
            for (Doc d : treeList(t)) { JSObject o = new JSObject(); o.put("name", d.name); o.put("t", d.mod); a.put(o); }
        } else {
            File[] all = null;
            try { all = legacyDir().listFiles((dir, n) -> isOurs(n)); } catch (Exception e) { }
            if (all != null) {
                java.util.Arrays.sort(all, (x, y) -> Long.compare(y.lastModified(), x.lastModified()));
                for (File f : all) { JSObject o = new JSObject(); o.put("name", f.getName()); o.put("t", f.lastModified()); a.put(o); }
            }
        }
        JSObject r = new JSObject(); r.put("files", a); r.put("tree", t != null); call.resolve(r);
    }

    @PluginMethod
    public void read(PluginCall call) {
        final String name = call.getString("name");
        if (!isOurs(name)) { call.reject("bad_name"); return; }
        new Thread(() -> {
            try {
                InputStream in = null;
                Uri t = tree();
                if (t != null) {
                    for (Doc d : treeList(t)) if (d.name.equals(name)) { in = getContext().getContentResolver().openInputStream(DocumentsContract.buildDocumentUriUsingTree(t, d.id)); break; }
                } else {
                    File f = new File(legacyDir(), name);
                    if (f.isFile()) in = new FileInputStream(f);
                }
                if (in == null) { call.reject("not_found"); return; }
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[65536]; int n;
                try (InputStream s = in) { while ((n = s.read(buf)) > 0) bo.write(buf, 0, n); }
                JSObject r = new JSObject(); r.put("data", new String(bo.toByteArray(), StandardCharsets.UTF_8)); call.resolve(r);
            } catch (Exception e) { call.reject("read_failed: " + e.getMessage()); }
        }).start();
    }
}
