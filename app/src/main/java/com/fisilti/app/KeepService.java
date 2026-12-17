package com.fisilti.app;

import android.app.*;
import android.content.Intent;
import android.content.SharedPreferences;
import android.Manifest;
import android.content.pm.PackageManager;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONArray;
import org.json.JSONObject;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

public class KeepService extends Service {
  @Override public IBinder onBind(Intent i) { return null; }

  private volatile boolean run;
  private Thread poller;

  private void startPolling() {
    if (poller != null) return;
    run = true;
    poller = new Thread(() -> {
      while (run) {
        try { check(); } catch (Exception e) {}
        try { Thread.sleep(15000); } catch (InterruptedException e) { return; }
      }
    });
    poller.start();
  }

  private void check() throws Exception {
    if (MainActivity.onScreen) return;
    SharedPreferences sp = getSharedPreferences("box", MODE_PRIVATE);
    String url = sp.getString("url", null);
    if (url == null) return;
    long since = sp.getLong("since", 0);
    HttpURLConnection c = (HttpURLConnection) new URL(url + "/inbox?room=" + sp.getString("pid", "")
        + "&me=" + sp.getString("me", "") + "&since=" + since).openConnection();
    c.setConnectTimeout(10000);
    c.setReadTimeout(10000);
    try (java.util.Scanner in = new java.util.Scanner(c.getInputStream(), "UTF-8")) {
      JSONArray a = new JSONArray(in.useDelimiter("\\A").next());
      String text = null;
      for (int i = 0; i < a.length(); i++) {
        JSONObject m = a.getJSONObject(i);
        since = Math.max(since, m.getLong("ts"));
        if (!m.getString("text").isEmpty()) text = m.getString("text");
      }
      sp.edit().putLong("since", since).apply();
      if (text != null) notifyMessage(text);
    } finally { c.disconnect(); }
  }

  private void notifyMessage(String text) {
    if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
    NotificationManager nm = getSystemService(NotificationManager.class);
    if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(new NotificationChannel("msg", "Mesajlar", NotificationManager.IMPORTANCE_HIGH));
    Notification n = (Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "msg") : new Notification.Builder(this).setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL))
        .setContentTitle("A<3A").setContentText(text).setSmallIcon(android.R.drawable.stat_notify_chat).setAutoCancel(true)
        .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE)).build();
    nm.notify(2, n);
  }

  @Override public void onDestroy() { run = false; if (poller != null) poller.interrupt(); super.onDestroy(); }

  @Override public int onStartCommand(Intent in, int f, int id) {
    if (Build.VERSION.SDK_INT >= 26)
      getSystemService(NotificationManager.class).createNotificationChannel(
          new NotificationChannel("keep", "A<3A açık", NotificationManager.IMPORTANCE_MIN));
    Notification n = (Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "keep") : new Notification.Builder(this))
        .setContentTitle("A<3A").setContentText("Mesajlar için açık").setSmallIcon(android.R.drawable.stat_notify_chat)
        .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE)).build();
    try {
      if (Build.VERSION.SDK_INT >= 34) startForeground(3, n, 0x200);
      else if (Build.VERSION.SDK_INT >= 29) startForeground(3, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
      else startForeground(3, n);
    } catch (Exception e) { stopSelf(); }
    startPolling();
    return START_STICKY;
  }
}
