package com.tvguard.box.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.tvguard.box.data.GuardPrefs
import com.tvguard.box.service.GuardForegroundService

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == "android.intent.action.QUICKBOOT_POWERON"
        ) {
            val prefs = GuardPrefs(context)
            if (prefs.serviceEnabled) {
                val isUpdate = action == Intent.ACTION_MY_PACKAGE_REPLACED
                GuardForegroundService.start(context, fromBoot = !isUpdate, fromUpdate = isUpdate)
            }
        }
    }
}
