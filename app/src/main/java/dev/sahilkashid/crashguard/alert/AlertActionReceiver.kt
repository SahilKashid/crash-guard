package dev.sahilkashid.crashguard.alert

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AlertActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_IM_OK) AlertController.cancel(context)
    }

    companion object {
        const val ACTION_IM_OK = "dev.sahilkashid.crashguard.IM_OK"
    }
}
