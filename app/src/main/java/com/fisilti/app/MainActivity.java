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
  private WebView web;
  private ValueCallback<Uri[]> chooser;
  private PermissionRequest pending;
  private Uri camUri;
  private boolean inVideoCall;

  private void goPip() {
    if (Build.VERSION.SDK_INT >= 26 && inVideoCall) {
      try { enterPictureInPictureMode(new PictureInPictureParams.Builder().setAspectRatio(new Rational(4, 3)).build()); } catch (Exception e) {}
    }
  }
  @Override protected void onUserLeaveHint() { goPip(); }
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
  static void ended() {
    if (inst != null) inst.web.post(() -> inst.web.evaluateJavascript("window.__scrEnd&&__scrEnd()", null));
  }

  static volatile boolean onScreen;
  @Override protected void onStart() { super.onStart(); onScreen = true; }
  @Override protected void onStop() { onScreen = false; super.onStop(); }

  class Bridge {
    @JavascriptInterface public void setup(String url, String pid, String me) {
      android.content.SharedPreferences sp = getSharedPreferences("box", MODE_PRIVATE);
      if (!pid.equals(sp.getString("pid", ""))) sp.edit().putLong("since", System.currentTimeMillis()).apply();
      sp.edit().putString("url", url).putString("pid", pid).putString("me", me).apply();
    }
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
    @JavascriptInterface public void start() {
      runOnUiThread(() -> {
        MediaProjectionManager m = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(m.createScreenCaptureIntent(), 8);
      });
    }
    @JavascriptInterface public void stop() { ScreenService.stopNow(); }
    @JavascriptInterface public boolean canAudio() { return Build.VERSION.SDK_INT >= 29 && has(Manifest.permission.RECORD_AUDIO); }
    @JavascriptInterface public void callState(boolean v) { inVideoCall = v; }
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
  @Override protected void onDestroy() { stopRinger(); super.onDestroy(); }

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
    if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(new NotificationChannel("msg", "Mesajlar", NotificationManager.IMPORTANCE_HIGH));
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
    NotificationCompat.Builder nb = new NotificationCompat.Builder(this, "msg")
        .setSmallIcon(android.R.drawable.stat_notify_chat).setStyle(st).setAutoCancel(true)
        .setCategory(NotificationCompat.CATEGORY_MESSAGE).setPriority(NotificationCompat.PRIORITY_HIGH)
        .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
    if (av != null) nb.setLargeIcon(av);
    nm.notify(2, nb.build());
  }

  @Override protected void onResume() {
    super.onResume();
    hist.clear();
    getSystemService(NotificationManager.class).cancel(2);
  }

  private boolean has(String p) { return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    inst = this;
    requestPermissions(new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, "android.permission.POST_NOTIFICATIONS", Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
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
    s.setAllowFileAccess(false);
    web.addJavascriptInterface(new Bridge(), "AndroidScreen");
    final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
        .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this)).build();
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
          requestPermissions(need.toArray(new String[0]), 2);
        });
      }
      @Override public void onPermissionRequestCanceled(PermissionRequest r) { if (pending == r) pending = null; }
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
        try { startActivityForResult(go, 7); } catch (Exception e) { chooser = null; return false; }
        return true;
      }
    });
    web.loadUrl("https://appassets.androidplatform.net/assets/index.html");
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
    if (inVideoCall && Build.VERSION.SDK_INT >= 26) { goPip(); return; }
    moveTaskToBack(true);
  }
}
