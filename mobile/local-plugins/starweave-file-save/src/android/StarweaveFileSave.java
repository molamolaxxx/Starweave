package com.mola.starweave;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.util.Base64;
import org.apache.cordova.CallbackContext;
import org.apache.cordova.CordovaPlugin;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.OutputStream;

/** Uses the system document picker: no storage permission or authentication transfer. */
public class StarweaveFileSave extends CordovaPlugin {
    private static final int MAX_BYTES = 20 * 1024 * 1024;
    private static final int SAVE_DOCUMENT = 7124;
    private CallbackContext pending;
    private byte[] content;

    @Override public boolean execute(String action, JSONArray args, CallbackContext callback) throws JSONException {
        if (!"save".equals(action)) return false;
        synchronized (this) {
            if (pending != null) { callback.error("已有文件正在保存"); return true; }
            String encoded = args.getString(2);
            if (encoded.length() > ((MAX_BYTES + 2) / 3) * 4) { callback.error("文件超过 20 MiB"); return true; }
            try { content = Base64.decode(encoded, Base64.NO_WRAP); }
            catch (IllegalArgumentException e) { callback.error("文件数据无效"); return true; }
            if (content.length > MAX_BYTES) { content = null; callback.error("文件超过 20 MiB"); return true; }
            pending = callback;
        }
        final String name = args.getString(0).replaceAll("[\\\\/\\p{Cntrl}]", "_");
        final String mime = args.optString(1, "application/octet-stream");
        cordova.getActivity().runOnUiThread(() -> {
            try {
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType(mime.matches("[\\w.+-]+/[\\w.+-]+") ? mime : "application/octet-stream");
                intent.putExtra(Intent.EXTRA_TITLE, name.isEmpty() ? "download" : name);
                cordova.startActivityForResult(this, intent, SAVE_DOCUMENT);
            } catch (Exception e) { fail("无法打开系统保存窗口"); }
        });
        return true;
    }

    @Override public void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != SAVE_DOCUMENT) return;
        final CallbackContext callback;
        final byte[] bytes;
        synchronized (this) { callback = pending; bytes = content; }
        if (callback == null) return;
        if (resultCode != Activity.RESULT_OK) {
            clear();
            try { callback.success(new JSONObject().put("cancelled", true)); }
            catch (JSONException e) { callback.error("保存已取消"); }
            return;
        }
        final Uri uri = data == null ? null : data.getData();
        if (uri == null) { fail("未选择保存位置"); return; }
        cordova.getThreadPool().execute(() -> {
            try (OutputStream output = cordova.getActivity().getContentResolver().openOutputStream(uri, "wt")) {
                if (output == null) throw new java.io.IOException("No output stream");
                output.write(bytes); output.flush();
            } catch (Exception e) { fail("保存文件失败"); return; }
            clear(); callback.success();
        });
    }
    private synchronized void clear() { pending = null; content = null; }
    private synchronized void fail(String message) { CallbackContext callback = pending; clear(); if (callback != null) callback.error(message); }
    @Override public void onReset() { fail("页面已关闭，保存已中止"); }
    @Override public void onDestroy() { fail("应用已关闭，保存已中止"); }
}
