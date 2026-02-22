package com.notifsense.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.notifsense.service.NotifSenseForegroundService

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return

        val prefs = context.getSharedPreferences(
            NotifSenseForegroundService.PREF_NAME,
            Context.MODE_PRIVATE
        )
        val runOnBoot = prefs.getBoolean(NotifSenseForegroundService.KEY_RUN_ON_BOOT, false)
        if (runOnBoot) {
            NotifSenseForegroundService.start(context)
        }
    }
}
