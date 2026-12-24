package com.fisilti.app;

import android.app.*;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.os.Build;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;
import java.util.Map;

/* Firebase telefonu uyandırınca çalışır: mesaj bildirimi ya da gelen arama ekranı. */
public class PushService extends FirebaseMessagingService {
  @Override public void onNewToken(String t) { Sunucu.kaydet(this); }

  @Override public void onMessageReceived(RemoteMessage m) {
    Map<String, String> d = m.getData();
    BootReceiver.baslat(this);
    Sunucu.bilgiGonder(this);
    if (MainActivity.shown) return;
    String who = Sunucu.sp(this).getString("who", "Sevgilim 🤍");
    if ("ara".equals(d.get("tur"))) arama(who);
    else if ("msg".equals(d.get("tur"))) {
      long n = Long.parseLong(d.get("n"));
      if (KeepService.yeni(this, n)) KeepService.notifyMsg(this, who, d.get("text"));
    }
  }

  private void arama(String who) {
    NotificationManager nm = getSystemService(NotificationManager.class);
    android.net.Uri zil = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
    Notification.Builder b;
    if (Build.VERSION.SDK_INT >= 26) {
      NotificationChannel ch = new NotificationChannel("ara", "Aramalar", NotificationManager.IMPORTANCE_HIGH);
      ch.setSound(zil, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build());
      ch.enableVibration(true);
      ch.setVibrationPattern(new long[]{0, 500, 500, 500});
      nm.createNotificationChannel(ch);
      b = new Notification.Builder(this, "ara").setTimeoutAfter(35000);
    } else {
      b = new Notification.Builder(this).setSound(zil).setPriority(Notification.PRIORITY_MAX);
    }
    PendingIntent ac = PendingIntent.getActivity(this, 5, new Intent(this, MainActivity.class).putExtra("ara", true),
        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    Notification n = b.setSmallIcon(android.R.drawable.sym_call_incoming).setContentTitle(who).setContentText("📞 Seni arıyor, açmak için dokun")
        .setCategory(Notification.CATEGORY_CALL).setContentIntent(ac).setFullScreenIntent(ac, true).setAutoCancel(true).build();
    n.flags |= Notification.FLAG_INSISTENT;
    nm.notify(4, n);
  }
}
