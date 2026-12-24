package com.fisilti.app;

import android.content.*;
import android.os.Build;

/* Telefon yeniden açılınca ya da uygulama güncellenince servis tekrar başlar. */
public class BootReceiver extends BroadcastReceiver {
  @Override public void onReceive(Context c, Intent i) { baslat(c); }
  static void baslat(Context c) {
    try {
      Intent s = new Intent(c, KeepService.class);
      if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(s); else c.startService(s);
    } catch (Exception e) {}
  }
}
