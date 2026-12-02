package com.mola.starweave;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import org.apache.cordova.CallbackContext;
import org.apache.cordova.CordovaPlugin;
import org.apache.cordova.PluginResult;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public final class StarweaveTaskNotifications extends CordovaPlugin {
    private static final String CHANNEL = "starweave-task-confirmation";
    private static final String OPEN_TASK = "com.mola.starweave.OPEN_TASK_NOTIFICATION";
    private static final int PERMISSION_REQUEST = 3041;
    private static final int MAX_RECENT_EVENTS = 512;
    private final Map<String, Boolean> recentEvents = new LinkedHashMap<>();
    private CallbackContext listener;
    private CallbackContext permissionCallback;
    private Intent pendingIntent;

    @Override public boolean execute(String action, JSONArray args, CallbackContext callback)
            throws JSONException {
        switch (action) {
            case "listen":
                cordova.getActivity().runOnUiThread(() -> {
                    listener = callback;
                    Intent initial = pendingIntent != null ? pendingIntent : cordova.getActivity().getIntent();
                    pendingIntent = null;
                    deliverTap(initial);
                });
                return true;
            case "status":
                callback.success(permissionState());
                return true;
            case "enable":
                cordova.getActivity().runOnUiThread(() -> requestPermission(callback));
                return true;
            case "show":
                JSONObject event = args.getJSONObject(0);
                String server = args.getString(1);
                cordova.getActivity().runOnUiThread(() -> {
                    show(event, server);
                    callback.success();
                });
                return true;
            default:
                return false;
        }
    }

    private NotificationManager manager() {
        return cordova.getActivity().getSystemService(NotificationManager.class);
    }

    private String permissionState() {
        if (manager().areNotificationsEnabled()) {
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel channel = manager().getNotificationChannel(CHANNEL);
                if (channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE)
                    return "denied";
            }
            return "granted";
        }
        if (Build.VERSION.SDK_INT >= 33 && !preferences().getBoolean("requested", false))
            return "default";
        return "denied";
    }

    private SharedPreferences preferences() {
        return cordova.getActivity().getSharedPreferences(CHANNEL, Activity.MODE_PRIVATE);
    }

    private void requestPermission(CallbackContext callback) {
        if (!"default".equals(permissionState()) || permissionCallback != null) {
            callback.success(permissionState());
            return;
        }
        permissionCallback = callback;
        preferences().edit().putBoolean("requested", true).apply();
        cordova.requestPermission(this, PERMISSION_REQUEST, Manifest.permission.POST_NOTIFICATIONS);
    }

    @Override public void onRequestPermissionResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode != PERMISSION_REQUEST || permissionCallback == null) return;
        CallbackContext callback = permissionCallback;
        permissionCallback = null;
        callback.success(permissionState());
    }

    private void show(JSONObject event, String server) {
        if (!"granted".equals(permissionState())) return;
        String eventId = event.optString("eventId"), task = event.optString("taskId");
        String environment = event.optString("instanceId");
        if (!isUuid(eventId) || !isUuid(task) || environment.isEmpty() || environment.length() > 200
                || server.isEmpty() || server.length() > 2048 || recentEvents.containsKey(eventId)) return;

        Activity activity = cordova.getActivity();
        if (Build.VERSION.SDK_INT >= 26)
            manager().createNotificationChannel(new NotificationChannel(CHANNEL, "待办确认",
                    NotificationManager.IMPORTANCE_DEFAULT));
        Intent open = new Intent(activity, activity.getClass()).setAction(OPEN_TASK)
                .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .setData(Uri.parse("starweave://task-notification/" + eventId))
                .putExtra("environment", environment).putExtra("task", task).putExtra("server", server);
        PendingIntent tap = PendingIntent.getActivity(activity, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(activity, CHANNEL) : new Notification.Builder(activity);
        manager().notify(eventId, 0, builder.setSmallIcon(android.R.drawable.ic_menu_agenda)
                .setContentTitle("有待办需要确认").setContentText("点击查看我的待办")
                .setContentIntent(tap).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setAutoCancel(true).setOnlyAlertOnce(true).build());

        recentEvents.put(eventId, Boolean.TRUE);
        if (recentEvents.size() > MAX_RECENT_EVENTS)
            recentEvents.remove(recentEvents.keySet().iterator().next());
    }

    @Override public void onNewIntent(Intent intent) {
        if (listener == null) pendingIntent = intent;
        else deliverTap(intent);
    }

    private void deliverTap(Intent intent) {
        if (intent == null || !OPEN_TASK.equals(intent.getAction())) return;
        String instance = intent.getStringExtra("environment"), task = intent.getStringExtra("task");
        String server = intent.getStringExtra("server");
        intent.setAction(null);
        if (!isUuid(task) || instance == null || instance.isEmpty() || instance.length() > 200
                || server == null || server.length() > 2048) return;
        JSONObject result = new JSONObject();
        try {
            result.put("instanceId", instance);
            result.put("taskId", task);
            result.put("server", server);
        } catch (JSONException impossible) {
            return;
        }
        PluginResult update = new PluginResult(PluginResult.Status.OK, result);
        update.setKeepCallback(true);
        listener.sendPluginResult(update);
    }

    private static boolean isUuid(String value) {
        if (value == null || value.length() != 36) return false;
        try {
            return UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}
