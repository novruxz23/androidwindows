package com.fisilti.app;

import android.app.*;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.Manifest;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioAttributes;
import android.media.AudioRecord;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.*;
import android.util.Base64;
import android.util.DisplayMetrics;
import java.io.ByteArrayOutputStream;

public class ScreenService extends Service {
  static ScreenService inst;
  MediaProjection mp; VirtualDisplay vd; ImageReader ir; HandlerThread ht; long last;
  AudioRecord ar; volatile boolean audioRun; Thread audioTh;

  @Override public IBinder onBind(Intent i) { return null; }

  static void stopNow() { if (inst != null) inst.end(false); }

  @Override public int onStartCommand(Intent in, int f, int id) {
    inst = this;
    if (Build.VERSION.SDK_INT >= 26)
      getSystemService(NotificationManager.class).createNotificationChannel(
          new NotificationChannel("scr", "Ekran paylaşımı", NotificationManager.IMPORTANCE_LOW));
    Notification n = (Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "scr") : new Notification.Builder(this))
        .setContentTitle("Ekranın paylaşılıyor").setSmallIcon(android.R.drawable.ic_menu_camera).build();
    if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
    else startForeground(1, n);
    MediaProjectionManager m = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
    mp = m.getMediaProjection(in.getIntExtra("c", 0), (Intent) in.getParcelableExtra("d"));
    mp.registerCallback(new MediaProjection.Callback() { @Override public void onStop() { end(true); } }, null);
    DisplayMetrics dm = getResources().getDisplayMetrics();
    float sc = Math.min(1f, 540f / Math.min(dm.widthPixels, dm.heightPixels));
    final int w = ((int) (dm.widthPixels * sc)) & ~1, h = ((int) (dm.heightPixels * sc)) & ~1;
    ir = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
    ht = new HandlerThread("scr"); ht.start();
    Handler hd = new Handler(ht.getLooper());
    vd = mp.createVirtualDisplay("fisilti", w, h, dm.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, ir.getSurface(), null, hd);
    ir.setOnImageAvailableListener(r -> {
      Image im = r.acquireLatestImage();
      if (im == null) return;
      try {
        long t = System.currentTimeMillis();
        if (t - last < 125) return;
        last = t;
        Image.Plane p = im.getPlanes()[0];
        Bitmap b = Bitmap.createBitmap(p.getRowStride() / p.getPixelStride(), h, Bitmap.Config.ARGB_8888);
        b.copyPixelsFromBuffer(p.getBuffer());
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        Bitmap c = Bitmap.createBitmap(b, 0, 0, w, h);
        c.compress(Bitmap.CompressFormat.JPEG, 45, o);
        b.recycle(); c.recycle();
        MainActivity.frame(Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP));
      } finally { im.close(); }
    }, hd);
    startAudio();
    return START_NOT_STICKY;
  }

  /* Ekranın sesi (Android 10+): başka uygulamaların çaldığı ses yakalanır; kendi uygulamamızın sesi (karşıdakinin sesi) hariç tutulur */
  void startAudio() {
    if (Build.VERSION.SDK_INT < 29 || checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return;
    try {
      AudioPlaybackCaptureConfiguration cfg;
      try {
        cfg = new AudioPlaybackCaptureConfiguration.Builder(mp)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).excludeUid(android.os.Process.myUid()).build();
      } catch (Exception e) {
        cfg = new AudioPlaybackCaptureConfiguration.Builder(mp)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build();
      }
      final int sr = 48000;
      int min = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
      ar = new AudioRecord.Builder().setAudioPlaybackCaptureConfig(cfg)
          .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
          .setBufferSizeInBytes(Math.max(min, 38400)).build();
      ar.startRecording();
      audioRun = true;
      final AudioRecord rec = ar;
      audioTh = new Thread(() -> {
        byte[] buf = new byte[9600]; /* 100 ms */
        while (audioRun) {
          int n = rec.read(buf, 0, buf.length);
          if (n > 0) MainActivity.audio(Base64.encodeToString(buf, 0, n, Base64.NO_WRAP));
          else if (n < 0) break;
        }
      }, "scrAudio");
      audioTh.start();
    } catch (Exception e) { audioRun = false; try { if (ar != null) ar.release(); } catch (Exception x) {} ar = null; }
  }

  void end(boolean notify) {
    if (inst != this) return;
    inst = null;
    audioRun = false;
    try { if (ar != null) { ar.stop(); ar.release(); } } catch (Exception e) {}
    ar = null;
    try { if (vd != null) vd.release(); } catch (Exception e) {}
    try { if (ir != null) ir.close(); } catch (Exception e) {}
    try { if (mp != null) mp.stop(); } catch (Exception e) {}
    if (ht != null) ht.quitSafely();
    stopForeground(true); stopSelf();
    if (notify) MainActivity.ended();
  }

  @Override public void onDestroy() { end(false); }
}
