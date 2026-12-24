package com.fisilti.app;

import android.Manifest;
import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import java.util.Locale;

/* Uygulama arka plandayken de açık kalır; pil ve konumu toplar, 7 sn'de bir sayfayı uyandırıp karşıya yollatır. */
public class KeepService extends Service {
  static volatile double lat, lon;
  static volatile float acc;
  static volatile long fixAt;
  static volatile boolean hasFix;

  private int sayac;
  private LocationManager lm;
  private LocationListener ll;
  private final Handler h = new Handler(Looper.getMainLooper());
  private final Runnable tick = new Runnable() {
    @Override public void run() { MainActivity.tick();
      if (++sayac % 3 == 0) Sunucu.bilgiGonder(KeepService.this);
      if (sayac % 30 == 1) Sunucu.kaydet(KeepService.this);
      h.postDelayed(this, 7000); }
  };

  /* uygulama kapalıyken 15 sn'de bir sunucuya yeni mesaj var mı diye sorar */
  private final Runnable poll = new Runnable() {
    @Override public void run() { new Thread(KeepService.this::check).start(); h.postDelayed(this, 3000); }
  };

  private void check() {
    try {
      android.content.SharedPreferences sp = getSharedPreferences("a3a", 0);
      String url = sp.getString("url", null);
      if (url == null) return;
      java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
      c.setConnectTimeout(8000);
      c.setReadTimeout(8000);
      org.json.JSONObject o;
      try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(c.getInputStream()))) {
        o = new org.json.JSONObject(r.readLine());
      }
      long ara = o.optLong("ara");
      if (ara > 0 && yeniAra(this, ara) && !MainActivity.shown) {
        String kim = sp.getString("who", "Sevgilim 🤍");
        h.post(() -> PushService.arama(this, kim));
      }
      long n = o.getLong("n");
      if (!yeni(this, n)) return;
      if (!MainActivity.shown) notifyMsg(this, sp.getString("who", "Sevgilim 🤍"), o.optString("text"));
    } catch (Exception e) {}
  }

  static synchronized boolean yeni(Context c, long n) {
    android.content.SharedPreferences sp = c.getSharedPreferences("a3a", 0);
    if (n <= sp.getLong("seen", 0)) return false;
    sp.edit().putLong("seen", n).commit();
    return true;
  }

  /* aynı arama hem Firebase'den hem sorgudan gelirse bir kez çalsın */
  static synchronized boolean yeniAra(Context c, long n) {
    android.content.SharedPreferences sp = c.getSharedPreferences("a3a", 0);
    if (n <= sp.getLong("aran", 0)) return false;
    sp.edit().putLong("aran", n).commit();
    return true;
  }

  static void notifyMsg(Context c, String who, String text) {
    NotificationManager nm = (NotificationManager) c.getSystemService(NOTIFICATION_SERVICE);
    android.net.Uri tone = android.net.Uri.parse("android.resource://" + c.getPackageName() + "/" + R.raw.msg_tone);
    Notification.Builder b;
    if (Build.VERSION.SDK_INT >= 26) {
      NotificationChannel ch = new NotificationChannel("msg2", "Mesajlar", NotificationManager.IMPORTANCE_HIGH);
      ch.setSound(tone, new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION).build());
      ch.enableVibration(true);
      nm.createNotificationChannel(ch);
      b = new Notification.Builder(c, "msg2");
    } else {
      b = new Notification.Builder(c).setSound(tone).setPriority(Notification.PRIORITY_HIGH);
    }
    nm.notify(2, b.setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle(who).setContentText(text).setAutoCancel(true)
        .setContentIntent(PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE)).build());
  }

  @Override public IBinder onBind(Intent i) { return null; }

  private boolean hasLoc() {
    return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
  }

  /* Sayfanın kullandığı JSON: pil yüzdesi, şarj durumu, son konum ve konumun kaç ms eski olduğu. */
  static String info(Context c) {
    int b = -1, ch = 0;
    try {
      Intent i = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
      if (i != null) {
        int lv = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        if (lv >= 0 && sc > 0) b = Math.round(lv * 100f / sc);
        int st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        ch = (st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL) ? 1 : 0;
      }
    } catch (Exception e) {}
    StringBuilder sb = new StringBuilder("{");
    if (b >= 0) sb.append("\"b\":").append(b).append(",\"c\":").append(ch);
    if (hasFix) {
      if (sb.length() > 1) sb.append(',');
      sb.append(String.format(Locale.US, "\"lat\":%.6f,\"lon\":%.6f,\"acc\":%d,\"la\":%d", lat, lon, Math.round(acc), Math.max(0, System.currentTimeMillis() - fixAt)));
    }
    return sb.append('}').toString();
  }

  private void startLocation() {
    if (ll != null || !hasLoc()) return;
    try {
      lm = (LocationManager) getSystemService(LOCATION_SERVICE);
      ll = new LocationListener() {
        @Override public void onLocationChanged(Location l) {
          lat = l.getLatitude(); lon = l.getLongitude(); acc = l.getAccuracy(); fixAt = System.currentTimeMillis(); hasFix = true;
        }
        @Override public void onStatusChanged(String p, int s, Bundle e) {}
        @Override public void onProviderEnabled(String p) {}
        @Override public void onProviderDisabled(String p) {}
      };
      for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
        try {
          if (!lm.isProviderEnabled(p)) continue;
          Location last = lm.getLastKnownLocation(p);
          if (last != null && (!hasFix || last.getTime() > fixAt)) {
            lat = last.getLatitude(); lon = last.getLongitude(); acc = last.getAccuracy(); fixAt = last.getTime(); hasFix = true;
          }
          lm.requestLocationUpdates(p, 5000, 0, ll, Looper.getMainLooper());
        } catch (SecurityException e) {} catch (Exception e) {}
      }
    } catch (Exception e) { ll = null; }
  }

  @Override public int onStartCommand(Intent in, int f, int id) {
    if (Build.VERSION.SDK_INT >= 26)
      getSystemService(NotificationManager.class).createNotificationChannel(
          new NotificationChannel("keep2", "A<3A açık", NotificationManager.IMPORTANCE_LOW));
    boolean loc = hasLoc();
    Notification n = (Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "keep2") : new Notification.Builder(this))
        .setContentTitle("A<3A").setContentText(loc ? "Mesajlar ve konum için açık" : "Mesajlar için açık").setSmallIcon(android.R.drawable.stat_notify_chat)
        .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE)).build();
    boolean ok = false;
    try {
      if (Build.VERSION.SDK_INT >= 34) startForeground(3, n, 0x200 | (loc ? 0x8 : 0));
      else if (Build.VERSION.SDK_INT >= 29) startForeground(3, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC | (loc ? ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : 0));
      else startForeground(3, n);
      ok = true;
    } catch (Exception e) {}
    if (!ok && loc) {
      // Konum türü reddedilirse eskisi gibi, konumsuz başla.
      try {
        if (Build.VERSION.SDK_INT >= 34) startForeground(3, n, 0x200);
        else if (Build.VERSION.SDK_INT >= 29) startForeground(3, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(3, n);
        ok = true; loc = false;
      } catch (Exception e) {}
    }
    if (!ok) { stopSelf(); return START_NOT_STICKY; }
    if (loc) startLocation();
    h.removeCallbacks(tick);
    h.postDelayed(tick, 3000);
    h.removeCallbacks(poll);
    h.postDelayed(poll, 3000);
    return START_STICKY;
  }

  @Override public void onDestroy() {
    h.removeCallbacks(tick);
    h.removeCallbacks(poll);
    try { if (lm != null && ll != null) lm.removeUpdates(ll); } catch (Exception e) {}
    ll = null;
    super.onDestroy();
  }
}
