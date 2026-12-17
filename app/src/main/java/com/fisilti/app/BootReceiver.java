package com.fisilti.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

// Telefon yeniden açılınca ya da uygulama güncellenince servisi başlatır
public class BootReceiver extends BroadcastReceiver {
  @Override public void onReceive(Context c, Intent i) {
    try {
      Intent s = new Intent(c, KeepService.class);
      if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(s); else c.startService(s);
    } catch (Exception e) {}
  }
}
