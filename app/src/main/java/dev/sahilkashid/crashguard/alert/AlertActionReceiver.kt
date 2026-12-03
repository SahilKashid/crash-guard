package dev.sahilkashid.crashguard.alert

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AlertActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_IM_OK -> AlertController.cancel(context)
            ACTION_STOP_CALLS -> AlertController.stopCalls()
        }
    }

    companion object {
        const val ACTION_IM_OK = "dev.sahilkashid.crashguard.IM_OK"
        const val ACTION_STOP_CALLS = "dev.sahilkashid.crashguard.STOP_CALLS"
    }
}
