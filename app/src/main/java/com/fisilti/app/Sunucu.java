package com.fisilti.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import com.google.firebase.messaging.FirebaseMessaging;
import java.io.*;
import java.net.*;
import java.util.UUID;
import org.json.JSONObject;

/* Cloudflare sunucusuyla konuşan yerel kod: sayfa kapalıyken de çalışır. */
final class Sunucu {
  static SharedPreferences sp(Context c) { return c.getSharedPreferences("a3a", 0); }

  static synchronized String anahtar(Context c) {
    String a = sp(c).getString("anahtar", null);
    if (a == null) { a = UUID.randomUUID().toString(); sp(c).edit().putString("anahtar", a).commit(); }
    return a;
  }

  /* Oda ve kimlik, sayfanın setRoom ile verdiği adresten okunur. */
  private static String istek(Context c, String yol, JSONObject govde) throws Exception {
    String url = sp(c).getString("url", null);
    if (url == null) return null;
    Uri u = Uri.parse(url);
    String adres = u.getScheme() + "://" + u.getAuthority() + yol;
    govde.put("oda", u.getQueryParameter("oda")).put("id", u.getQueryParameter("id")).put("k", anahtar(c));
    HttpURLConnection h = (HttpURLConnection) new URL(adres).openConnection();
    h.setConnectTimeout(8000);
    h.setReadTimeout(8000);
    h.setRequestMethod("POST");
    h.setDoOutput(true);
    try (OutputStream o = h.getOutputStream()) { o.write(govde.toString().getBytes("UTF-8")); }
    if (h.getResponseCode() != 200) return null;
    try (BufferedReader r = new BufferedReader(new InputStreamReader(h.getInputStream(), "UTF-8"))) { return r.readLine(); }
  }

  static void arka(Runnable r) {
    new Thread(() -> { try { r.run(); } catch (Exception e) {} }).start();
  }

  static void kaydet(Context c) {
    FirebaseMessaging.getInstance().getToken().addOnSuccessListener(t -> arka(() -> {
      try { istek(c, "/kayit", new JSONObject().put("token", t)); } catch (Exception e) {}
    }));
  }

  /* kendi pil ve konumum; paylaşım kapalıysa sunucudaki kayıt silinir */
  static void bilgiGonder(Context c) {
    arka(() -> {
      try { istek(c, "/bilgi", new JSONObject().put("tel", new JSONObject(KeepService.info(c)))); } catch (Exception e) {}
    });
  }

  static void bilgiAl(Context c) {
    arka(() -> {
      try {
        String s = istek(c, "/karsi", new JSONObject());
        if (s == null) return;
        JSONObject o = new JSONObject(s);
        if (o.has("yas")) {
          long t = System.currentTimeMillis() - o.getLong("yas");
          o.put("srv", t).put("ts", o.getLong("n"));
          sp(c).edit().putString("karsi", o.toString()).apply();
        } else sp(c).edit().remove("karsi").apply();
      } catch (Exception e) {}
    });
  }

  static void ara(Context c) {
    arka(() -> {
      for (int i = 0; i < 4; i++) {
        try { if (istek(c, "/ara", new JSONObject()) != null) return; } catch (Exception e) {}
        try { Thread.sleep(1500); } catch (InterruptedException e) { return; }
      }
    });
  }

  static void araIptal(Context c) {
    arka(() -> { try { istek(c, "/ara", new JSONObject().put("iptal", true)); } catch (Exception e) {} });
  }
}
