package com.fisilti.app;

import android.app.*;
import android.content.Context;
import android.content.Intent;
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
    if ("iptal".equals(d.get("tur"))) {
      if (!MainActivity.shown) { Zil.dur(this); getSystemService(NotificationManager.class).cancel(4); }
      return;
    }
    if (MainActivity.shown) return;
    String who = Sunucu.sp(this).getString("who", "Sevgilim 🤍");
    if ("ara".equals(d.get("tur"))) {
      String n = d.get("n");
      if (n == null || KeepService.yeniAra(this, Long.parseLong(n))) arama(this, who);
    }
    else if ("msg".equals(d.get("tur"))) {
      long n = Long.parseLong(d.get("n"));
      if (KeepService.yeni(this, n)) KeepService.notifyMsg(this, who, d.get("text"));
    }
  }

  static void arama(Context c, String who) {
    NotificationManager nm = c.getSystemService(NotificationManager.class);
    Notification.Builder b;
    if (Build.VERSION.SDK_INT >= 26) {
      /* sesi ve titreşimi Zil yapar, kanal sessiz */
      nm.deleteNotificationChannel("ara");
      NotificationChannel ch = new NotificationChannel("ara2", "Gelen aramalar", NotificationManager.IMPORTANCE_HIGH);
      ch.setSound(null, null);
      ch.enableVibration(false);
      nm.createNotificationChannel(ch);
      b = new Notification.Builder(c, "ara2").setTimeoutAfter(40000);
    } else {
      b = new Notification.Builder(c).setPriority(Notification.PRIORITY_MAX);
    }
    PendingIntent ac = PendingIntent.getActivity(c, 5, new Intent(c, MainActivity.class).putExtra("ara", true),
        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    PendingIntent sus = PendingIntent.getBroadcast(c, 6, new Intent(c, Zil.class),
        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    nm.notify(4, b.setSmallIcon(android.R.drawable.sym_call_incoming).setContentTitle(who).setContentText("📞 Seni arıyor, açmak için dokun")
        .setCategory(Notification.CATEGORY_CALL).setContentIntent(ac).setFullScreenIntent(ac, true).setAutoCancel(true)
        .setDeleteIntent(sus).addAction(new Notification.Action.Builder(null, "Sustur", sus).build()).build());
    Zil.basla(c);
  }
}
