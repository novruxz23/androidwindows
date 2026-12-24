package com.fisilti.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.app.PictureInPictureParams;
import android.content.res.Configuration;
import android.os.Build;
import android.util.Rational;
import android.os.Bundle;
import android.provider.MediaStore;
import android.webkit.*;
import androidx.core.content.FileProvider;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.util.Base64;
import androidx.core.app.NotificationCompat;
import androidx.core.app.Person;
import androidx.core.graphics.drawable.IconCompat;
import androidx.webkit.WebViewAssetLoader;
import java.util.ArrayList;
import java.io.File;

public class MainActivity extends Activity {
  static MainActivity inst;
  static volatile boolean shown;
  private boolean askedBattery;
  @Override protected void onPause() { shown = false; super.onPause(); }
  /* izin pencereleri kapanınca pil kısıtlamasını kaldırmayı iste */
  @Override public void onWindowFocusChanged(boolean f) {
    super.onWindowFocusChanged(f);
    if (!f || askedBattery) return;
    askedBattery = true;
    android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
    if (!pm.isIgnoringBatteryOptimizations(getPackageName())) {
      try { startActivity(new Intent("android.settings.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", android.net.Uri.parse("package:" + getPackageName()))); } catch (Exception e) {}
    }
  }
  private WebView web;
  private ValueCallback<Uri[]> chooser;
  private PermissionRequest pending;
  private Uri camUri;
  private boolean inCall;
  /* uygulama kendi izin / dosya / ekran onayı penceresini açarken küçük pencereye geçilmez */
  private boolean pipHold;
  private int pipW = 3, pipH = 4;

  private PictureInPictureParams pipParams() {
    double r = Math.max(0.42, Math.min(2.38, (double) pipW / Math.max(1, pipH)));
    PictureInPictureParams.Builder b = new PictureInPictureParams.Builder().setAspectRatio(new Rational((int) Math.round(r * 1000), 1000));
    if (Build.VERSION.SDK_INT >= 31) { b.setAutoEnterEnabled(inCall && !pipHold); b.setSeamlessResizeEnabled(false); }
    return b.build();
  }
  private void applyPip() {
    if (Build.VERSION.SDK_INT >= 26) { try { setPictureInPictureParams(pipParams()); } catch (Exception e) {} }
  }
  private void holdPip(boolean v) { pipHold = v; applyPip(); }
  private void goPip() {
    if (Build.VERSION.SDK_INT >= 26 && inCall && !pipHold) {
      try { enterPictureInPictureMode(pipParams()); } catch (Exception e) {}
    }
  }
  /* Android 12+ kendisi geçer (setAutoEnterEnabled), eskilerde elle */
  @Override protected void onUserLeaveHint() { if (Build.VERSION.SDK_INT < 31) goPip(); }
  @Override public void onPictureInPictureModeChanged(boolean on, Configuration c) {
    super.onPictureInPictureModeChanged(on, c);
    web.evaluateJavascript("window.__pip&&__pip(" + on + ")", null);
  }

  static void frame(final String b64) {
    if (inst != null) inst.web.post(() -> inst.web.evaluateJavascript("window.__scrFrame&&__scrFrame('" + b64 + "')", null));
  }
  static void audio(final String b64) {
    if (inst != null) inst.web.post(() -> inst.web.evaluateJavascript("window.__scrAudio&&__scrAudio('" + b64 + "')", null));
  }
  /* KeepService her 7 sn'de bir sayfayı uyandırır: pil ve konum karşıya gider (uygulama arka planda olsa da). */
  static void tick() {
    if (inst != null && inst.web != null) inst.web.post(() -> inst.web.evaluateJavascript("window.__telTick&&__telTick()", null));
  }
  static void ended() {
    if (inst != null) inst.web.post(() -> inst.web.evaluateJavascript("window.__scrEnd&&__scrEnd()", null));
  }

  class Bridge {
    private java.io.OutputStream out;
    private Uri outUri;
    private File outFile;
    @JavascriptInterface public synchronized boolean saveBegin(String name, String mime) {
      try {
        String n = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").replaceAll("^\\.+", "");
        if (n.isEmpty()) n = "dosya";
        outUri = null; outFile = null;
        if (Build.VERSION.SDK_INT >= 29) {
          android.content.ContentValues v = new android.content.ContentValues();
          v.put(MediaStore.MediaColumns.DISPLAY_NAME, n);
          v.put(MediaStore.MediaColumns.MIME_TYPE, mime.split(";")[0]);
          v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/A3A");
          v.put(MediaStore.MediaColumns.IS_PENDING, 1);
          outUri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
          out = getContentResolver().openOutputStream(outUri);
        } else {
          if (!has(Manifest.permission.WRITE_EXTERNAL_STORAGE)) return false;
          File dir = new File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "A3A");
          dir.mkdirs();
          outFile = new File(dir, System.currentTimeMillis() + "-" + n);
          out = new java.io.FileOutputStream(outFile);
        }
        return out != null;
      } catch (Exception e) { return false; }
    }
    @JavascriptInterface public synchronized boolean saveChunk(String b64) {
      try { out.write(Base64.decode(b64, Base64.DEFAULT)); return true; } catch (Exception e) { return false; }
    }
    @JavascriptInterface public synchronized boolean saveEnd(boolean ok) {
      try { out.close(); } catch (Exception e) { ok = false; }
      try {
        if (outUri != null) {
          if (ok) {
            android.content.ContentValues v = new android.content.ContentValues();
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            getContentResolver().update(outUri, v, null, null);
          } else getContentResolver().delete(outUri, null, null);
        } else if (!ok && outFile != null) outFile.delete();
      } catch (Exception e) { ok = false; }
      return ok;
    }
    @JavascriptInterface public boolean galOk() { return has(galPerm()) && (Build.VERSION.SDK_INT < 33 || has("android.permission.READ_MEDIA_VIDEO")); }
    @JavascriptInterface public void galAsk() { runOnUiThread(() -> { holdPip(true); requestPermissions(Build.VERSION.SDK_INT >= 33 ? new String[]{galPerm(), "android.permission.READ_MEDIA_VIDEO"} : new String[]{galPerm()}, 4); }); }
    @JavascriptInterface public String galList() {
      org.json.JSONArray out = new org.json.JSONArray();
      if (!has(galPerm())) return out.toString();
      addMedia(out, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, 0);
      addMedia(out, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, 1);
      return out.toString();
    }
    private void addMedia(org.json.JSONArray out, Uri uri, int video) {
      String[] cols = {"_id", "bucket_display_name", "_display_name", "date_added", "mime_type"};
      try (android.database.Cursor c = getContentResolver().query(uri, cols, null, null, "date_added DESC")) {
        while (c != null && c.moveToNext())
          out.put(new org.json.JSONObject().put("i", c.getLong(0)).put("a", c.getString(1) == null ? "Diğer" : c.getString(1)).put("n", c.getString(2) == null ? "" : c.getString(2))
              .put("d", c.getLong(3) * 1000).put("m", c.getString(4)).put("v", video));
      } catch (Exception e) {}
    }
    @JavascriptInterface public void start() {
      runOnUiThread(() -> {
        MediaProjectionManager m = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        holdPip(true);
        startActivityForResult(m.createScreenCaptureIntent(), 8);
      });
    }
    @JavascriptInterface public void stop() { ScreenService.stopNow(); }
    @JavascriptInterface public boolean canAudio() { return Build.VERSION.SDK_INT >= 29 && has(Manifest.permission.RECORD_AUDIO); }
    @JavascriptInterface public void callState(boolean v) {
      runOnUiThread(() -> {
        inCall = v; applyPip();
        if (!v && Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode()) moveTaskToBack(false);
      });
    }
    @JavascriptInterface public void pipShape(int w, int h) { runOnUiThread(() -> { pipW = w; pipH = h; applyPip(); }); }
    @JavascriptInterface public void setRoom(String url) { getSharedPreferences("a3a", 0).edit().putString("url", url).commit(); Sunucu.kaydet(MainActivity.this); }
    @JavascriptInterface public void setWho(String who) { getSharedPreferences("a3a", 0).edit().putString("who", who).apply(); }
    @JavascriptInterface public void ara() { Sunucu.ara(MainActivity.this); }
    @JavascriptInterface public String karsi() {
      Sunucu.bilgiAl(MainActivity.this);
      return Sunucu.sp(MainActivity.this).getString("karsi", "");
    }
    @JavascriptInterface public String info() { return KeepService.info(MainActivity.this); }
    @JavascriptInterface public void openMap(final double lat, final double lon, final String label) {
        runOnUiThread(new Runnable() { public void run() {
            try {
                String q = Uri.encode(lat + "," + lon + "(" + (label == null ? "Konum" : label) + ")");
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("geo:" + lat + "," + lon + "?q=" + q));
                i.setPackage("com.google.android.apps.maps");
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Exception e) {
                try {
                    Intent w = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/search/?api=1&query=" + lat + "," + lon));
                    w.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(w);
                } catch (Exception ignored) {}
            }
        } });
    }
    @JavascriptInterface public void ringStart(final String b64) { runOnUiThread(() -> startRinger(b64)); }
    @JavascriptInterface public void ringStop() { runOnUiThread(() -> stopRinger()); }
    @JavascriptInterface public void push(final String who, final String text, final String photo) { runOnUiThread(() -> showNote(who, text, photo)); }
  }

  /* Gelen arama zili: alarm kanalından çalar, telefon sessizde/titreşimde olsa bile duyulur. */
  private android.media.MediaPlayer ringer;
  private android.os.Vibrator vib;
  private int oldAlarmVol = -1;
  private void startRinger(String b64) {
    stopRinger();
    try {
      android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
      int max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_ALARM), cur = am.getStreamVolume(android.media.AudioManager.STREAM_ALARM);
      if (cur < max * 6 / 10) { oldAlarmVol = cur; am.setStreamVolume(android.media.AudioManager.STREAM_ALARM, max * 6 / 10, 0); }
    } catch (Exception e) { oldAlarmVol = -1; }
    try {
      File f = new File(getCacheDir(), "ring.mp3");
      java.io.FileOutputStream o = new java.io.FileOutputStream(f);
      o.write(Base64.decode(b64, Base64.DEFAULT)); o.close();
      ringer = new android.media.MediaPlayer();
      ringer.setAudioAttributes(new android.media.AudioAttributes.Builder()
          .setUsage(android.media.AudioAttributes.USAGE_ALARM)
          .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
      ringer.setDataSource(f.getAbsolutePath());
      ringer.setLooping(true); ringer.prepare(); ringer.start();
    } catch (Exception e) { if (ringer != null) { try { ringer.release(); } catch (Exception x) {} } ringer = null; }
    try {
      vib = (android.os.Vibrator) getSystemService(VIBRATOR_SERVICE);
      long[] pat = {0, 300, 150, 300, 1850};
      if (Build.VERSION.SDK_INT >= 26) vib.vibrate(android.os.VibrationEffect.createWaveform(pat, 0)); else vib.vibrate(pat, 0);
    } catch (Exception e) {}
  }
  private void stopRinger() {
    if (ringer != null) { try { ringer.stop(); } catch (Exception e) {} try { ringer.release(); } catch (Exception e) {} ringer = null; }
    if (vib != null) { try { vib.cancel(); } catch (Exception e) {} vib = null; }
    if (oldAlarmVol >= 0) {
      try { ((android.media.AudioManager) getSystemService(AUDIO_SERVICE)).setStreamVolume(android.media.AudioManager.STREAM_ALARM, oldAlarmVol, 0); } catch (Exception e) {}
      oldAlarmVol = -1;
    }
  }
  @Override protected void onDestroy() {
    stopRinger();
    if (inst == this) inst = null;
    if (web != null) web.destroy();
    super.onDestroy();
  }

  private final ArrayList<String[]> hist = new ArrayList<>();
  private Bitmap round(Bitmap s) {
    int d = Math.min(s.getWidth(), s.getHeight());
    Bitmap o = Bitmap.createBitmap(d, d, Bitmap.Config.ARGB_8888);
    Canvas c = new Canvas(o); Paint pt = new Paint(Paint.ANTI_ALIAS_FLAG);
    c.drawCircle(d / 2f, d / 2f, d / 2f, pt);
    pt.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_IN));
    c.drawBitmap(s, (d - s.getWidth()) / 2f, (d - s.getHeight()) / 2f, pt);
    return o;
  }
  private void showNote(String who, String text, String photo) {
    if (!has("android.permission.POST_NOTIFICATIONS") && Build.VERSION.SDK_INT >= 33) return;
    NotificationManager nm = getSystemService(NotificationManager.class);
    Uri tone = Uri.parse("android.resource://" + getPackageName() + "/" + R.raw.msg_tone);
    if (Build.VERSION.SDK_INT >= 26) {
      // Eski "msg" kanalının sesi sonradan değiştirilemez; kendi sesli yeni kanal açılır.
      nm.deleteNotificationChannel("msg");
      NotificationChannel ch = new NotificationChannel("msg2", "Mesajlar", NotificationManager.IMPORTANCE_HIGH);
      ch.setSound(tone, new android.media.AudioAttributes.Builder()
          .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_INSTANT)
          .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
      ch.enableVibration(true);
      nm.createNotificationChannel(ch);
    }
    Bitmap av = null;
    try { if (photo != null && photo.contains(",")) { byte[] b = Base64.decode(photo.substring(photo.indexOf(',') + 1), Base64.DEFAULT); av = round(BitmapFactory.decodeByteArray(b, 0, b.length)); } } catch (Exception e) {}
    hist.add(new String[]{who, text, String.valueOf(System.currentTimeMillis())});
    while (hist.size() > 6) hist.remove(0);
    NotificationCompat.MessagingStyle st = new NotificationCompat.MessagingStyle(new Person.Builder().setName("Sen").build());
    for (String[] h : hist) {
      Person.Builder pb = new Person.Builder().setName(h[0]);
      if (av != null) pb.setIcon(IconCompat.createWithBitmap(av));
      st.addMessage(h[1], Long.parseLong(h[2]), pb.build());
    }
    Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
    NotificationCompat.Builder nb = new NotificationCompat.Builder(this, "msg2")
        .setSmallIcon(android.R.drawable.stat_notify_chat).setStyle(st).setAutoCancel(true)
        .setCategory(NotificationCompat.CATEGORY_MESSAGE).setPriority(NotificationCompat.PRIORITY_HIGH)
        .setSound(tone).setDefaults(NotificationCompat.DEFAULT_VIBRATE)
        .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
    if (av != null) nb.setLargeIcon(av);
    nm.notify(2, nb.build());
  }

  private void kilitUstu(Intent i) {
    boolean ara = i != null && i.getBooleanExtra("ara", false);
    if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(ara); setTurnScreenOn(ara); }
    if (ara) getSystemService(NotificationManager.class).cancel(4);
  }
  @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); kilitUstu(i); }
  @Override protected void onStop() { super.onStop(); if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(false); }

  /* tam ekran arama izni: Android 14+'ta kurulduktan sonra bir kez istenir */
  private void tamEkranIzniSor() {
    if (Build.VERSION.SDK_INT >= 34 && !getSystemService(NotificationManager.class).canUseFullScreenIntent()) {
      try { startActivity(new Intent("android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT", Uri.parse("package:" + getPackageName()))); } catch (Exception e) {}
    }
  }

  @Override protected void onResume() {
    super.onResume();
    getSystemService(NotificationManager.class).cancel(4);
    shown = true;
    holdPip(false);
    hist.clear();
    getSystemService(NotificationManager.class).cancel(2);
  }

  private String galPerm() { return Build.VERSION.SDK_INT >= 33 ? "android.permission.READ_MEDIA_IMAGES" : "android.permission.READ_EXTERNAL_STORAGE"; }

  /* /gal/t/<id> küçük resim, /gal/f/<id> büyük görünüm */
  private WebResourceResponse gallery(String path) {
    try {
      if (path.startsWith("v/") || path.startsWith("vt/")) return video(path);
      boolean full = path.startsWith("f/");
      long id = Long.parseLong(path.substring(2));
      Bitmap b;
      if (Build.VERSION.SDK_INT >= 29) {
        int px = full ? 1600 : 320;
        b = getContentResolver().loadThumbnail(android.content.ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id), new android.util.Size(px, px), null);
      } else if (full) {
        return new WebResourceResponse("image/jpeg", null, getContentResolver().openInputStream(android.content.ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)));
      } else {
        b = MediaStore.Images.Thumbnails.getThumbnail(getContentResolver(), id, MediaStore.Images.Thumbnails.MINI_KIND, null);
      }
      java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
      b.compress(Bitmap.CompressFormat.JPEG, 85, o);
      return new WebResourceResponse("image/jpeg", null, new java.io.ByteArrayInputStream(o.toByteArray()));
    } catch (Exception e) { return null; }
  }

  /* /gal/v/<id> video (telefondaki dosyadan okunur, kopyalanmaz), /gal/vt/<id> küçük resmi */
  private WebResourceResponse video(String path) throws Exception {
    long id = Long.parseLong(path.substring(path.indexOf('/') + 1));
    Uri u = android.content.ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id);
    if (path.startsWith("v/")) return new WebResourceResponse(getContentResolver().getType(u), null, getContentResolver().openInputStream(u));
    Bitmap b = Build.VERSION.SDK_INT >= 29 ? getContentResolver().loadThumbnail(u, new android.util.Size(640, 640), null)
        : MediaStore.Video.Thumbnails.getThumbnail(getContentResolver(), id, MediaStore.Video.Thumbnails.MINI_KIND, null);
    java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
    b.compress(Bitmap.CompressFormat.JPEG, 85, o);
    return new WebResourceResponse("image/jpeg", null, new java.io.ByteArrayInputStream(o.toByteArray()));
  }

  private boolean has(String p) { return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    inst = this;
    requestPermissions(new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, "android.permission.POST_NOTIFICATIONS", Manifest.permission.WRITE_EXTERNAL_STORAGE,
        Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, "android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO"}, 1);
    try {
      Intent ks = new Intent(this, KeepService.class);
      if (Build.VERSION.SDK_INT >= 26) startForegroundService(ks); else startService(ks);
    } catch (Exception e) {}
    web = new WebView(this);
    setContentView(web);
    WebSettings s = web.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setMediaPlaybackRequiresUserGesture(false);
    s.setGeolocationEnabled(true);
    s.setAllowFileAccess(false);
    web.addJavascriptInterface(new Bridge(), "AndroidScreen");
    final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
        .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
        .addPathHandler("/gal/", this::gallery).build();
    web.setWebViewClient(new WebViewClient() {
      @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
        return loader.shouldInterceptRequest(r.getUrl());
      }
    });
    web.setWebChromeClient(new WebChromeClient() {
      @Override public void onPermissionRequest(final PermissionRequest r) {
        runOnUiThread(() -> {
          // Sadece istenen kaynağın iznini sor: sesli aramada kamera izni gerekmez.
          ArrayList<String> need = new ArrayList<>();
          for (String res : r.getResources()) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res) && !has(Manifest.permission.CAMERA)) need.add(Manifest.permission.CAMERA);
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res) && !has(Manifest.permission.RECORD_AUDIO)) need.add(Manifest.permission.RECORD_AUDIO);
          }
          if (need.isEmpty()) { answer(r); return; }
          if (pending != null) pending.deny();
          pending = r;
          holdPip(true);
          requestPermissions(need.toArray(new String[0]), 2);
        });
      }
      @Override public void onPermissionRequestCanceled(PermissionRequest r) { if (pending == r) pending = null; }
      @Override public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
        cb.invoke(origin, has(Manifest.permission.ACCESS_FINE_LOCATION) || has(Manifest.permission.ACCESS_COARSE_LOCATION), false);
      }
      @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
        if (chooser != null) chooser.onReceiveValue(null);
        chooser = cb; camUri = null;
        String[] t = p.getAcceptTypes();
        String acc = t == null ? "" : android.text.TextUtils.join(",", t);
        boolean vid = acc.contains("video") && !acc.contains("image");
        boolean img = acc.contains("image") && !acc.contains("video");
        Intent go = null;
        if ((vid || img) && has(Manifest.permission.CAMERA)) {
          try {
            File f = File.createTempFile(vid ? "video" : "foto", vid ? ".mp4" : ".jpg", getCacheDir());
            camUri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".fp", f);
            Intent cam = new Intent(vid ? MediaStore.ACTION_VIDEO_CAPTURE : MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, camUri);
            if (p.isCaptureEnabled()) go = cam;
            else { go = Intent.createChooser(p.createIntent(), "Seç"); go.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{cam}); }
          } catch (Exception e) { camUri = null; go = null; }
        }
        if (go == null) go = Intent.createChooser(p.createIntent(), "Seç");
        holdPip(true);
        try { startActivityForResult(go, 7); } catch (Exception e) { holdPip(false); chooser = null; return false; }
        return true;
      }
    });
    web.loadUrl("https://appassets.androidplatform.net/assets/index.html");
    kilitUstu(getIntent());
    tamEkranIzniSor();
  }

  // Web sayfasına yalnızca gerçekten izin verilen kaynakları ver; reddedileni verme (eskiden hepsi körlemesine veriliyordu).
  private void answer(PermissionRequest r) {
    ArrayList<String> ok = new ArrayList<>();
    for (String res : r.getResources()) {
      if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res) && has(Manifest.permission.CAMERA)) ok.add(res);
      else if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res) && has(Manifest.permission.RECORD_AUDIO)) ok.add(res);
    }
    if (ok.isEmpty()) r.deny(); else r.grant(ok.toArray(new String[0]));
  }

  @Override public void onRequestPermissionsResult(int req, String[] p, int[] g) {
    if (req == 2 && pending != null) { PermissionRequest r = pending; pending = null; answer(r); }
    if (req == 4) web.evaluateJavascript("window.__galDone&&__galDone()", null);
    if (req == 1 || req == 3) {
      // Konum izni geldi: servisi konum türüyle yeniden başlat.
      try {
        Intent ks = new Intent(this, KeepService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(ks); else startService(ks);
      } catch (Exception e) {}
      // Android 10+: uygulama kapalıyken de konum için "her zaman izin ver" ayrıca istenir.
      if (req == 1 && Build.VERSION.SDK_INT >= 29 && has(Manifest.permission.ACCESS_FINE_LOCATION) && !has("android.permission.ACCESS_BACKGROUND_LOCATION"))
        requestPermissions(new String[]{"android.permission.ACCESS_BACKGROUND_LOCATION"}, 3);
    }
  }

  @Override protected void onActivityResult(int req, int res, Intent data) {
    if (req == 7 && chooser != null) {
      Uri[] out;
      if (res == RESULT_OK && (data == null || (data.getData() == null && data.getClipData() == null)) && camUri != null) out = new Uri[]{camUri};
      else out = WebChromeClient.FileChooserParams.parseResult(res, data);
      chooser.onReceiveValue(out);
      chooser = null;
    } else if (req == 8) {
      if (res == RESULT_OK) {
        Intent s = new Intent(this, ScreenService.class).putExtra("c", res).putExtra("d", data);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(s); else startService(s);
      } else ended();
    }
  }

  @Override public void onBackPressed() {
    if (inCall && Build.VERSION.SDK_INT >= 26) { goPip(); return; }
    moveTaskToBack(true);
  }
}
