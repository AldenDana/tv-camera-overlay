package com.alden.campip

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Opens the control port after a reboot so Home Assistant can pop the camera up. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && Prefs(context).startOnBoot) {
            OverlayService.send(context, null)
        }
    }
}
