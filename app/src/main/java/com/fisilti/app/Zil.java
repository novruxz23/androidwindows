package com.fisilti.app;

import android.content.*;
import android.media.*;
import android.os.*;

/* Tek zil: alarm kanalından çalar (sessizde de duyulur), güçlü titretir. */
public class Zil extends BroadcastReceiver {
  private static MediaPlayer mp;
  private static Vibrator vib;
  private static int eskiSes = -1;
  static boolean web;
  private static final Handler h = new Handler(Looper.getMainLooper());
  private static Context app;
  private static final Runnable son = () -> dur(app);

  /* bildirimdeki "Sustur" ya da bildirimi kaydırıp atmak */
  @Override public void onReceive(Context c, Intent i) {
    dur(c);
    c.getSystemService(android.app.NotificationManager.class).cancel(4);
  }

  static synchronized boolean caliyor() { return mp != null || vib != null; }

  static synchronized void basla(Context c) {
    dur(c);
    app = c.getApplicationContext();
    AudioAttributes aa = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
    try {
      AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
      int hedef = am.getStreamMaxVolume(AudioManager.STREAM_ALARM) * 8 / 10, cur = am.getStreamVolume(AudioManager.STREAM_ALARM);
      if (cur < hedef) { am.setStreamVolume(AudioManager.STREAM_ALARM, hedef, 0); eskiSes = cur; }
    } catch (Exception e) {}
    try {
      mp = new MediaPlayer();
      mp.setAudioAttributes(aa);
      try (android.content.res.AssetFileDescriptor f = app.getResources().openRawResourceFd(R.raw.ring)) {
        mp.setDataSource(f.getFileDescriptor(), f.getStartOffset(), f.getLength());
      }
      mp.setWakeMode(app, PowerManager.PARTIAL_WAKE_LOCK);
      mp.setLooping(true); mp.prepare(); mp.start();
    } catch (Exception e) { if (mp != null) mp.release(); mp = null; }
    try {
      vib = (Vibrator) app.getSystemService(Context.VIBRATOR_SERVICE);
      long[] sure = {0, 1000, 250, 1000, 250, 1000, 600};
      int[] guc = {0, 255, 0, 255, 0, 255, 0};
      /* alarm özelliği verilmezse Android arka plandaki titreşimi yok sayar */
      if (Build.VERSION.SDK_INT >= 26) vib.vibrate(VibrationEffect.createWaveform(sure, guc, 0), aa);
      else vib.vibrate(sure, 0, aa);
    } catch (Exception e) {}
    h.postDelayed(son, 40000);
  }

  static synchronized void dur(Context c) {
    h.removeCallbacks(son);
    web = false;
    if (mp != null) { try { mp.stop(); } catch (Exception e) {} mp.release(); mp = null; }
    if (vib != null) { vib.cancel(); vib = null; }
    if (eskiSes >= 0) {
      try { ((AudioManager) c.getSystemService(Context.AUDIO_SERVICE)).setStreamVolume(AudioManager.STREAM_ALARM, eskiSes, 0); } catch (Exception e) {}
      eskiSes = -1;
    }
  }
}
