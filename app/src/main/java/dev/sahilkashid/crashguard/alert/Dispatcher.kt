package dev.sahilkashid.crashguard.alert

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import dev.sahilkashid.crashguard.data.EmergencyContact
import dev.sahilkashid.crashguard.data.Settings
import java.time.ZoneId

data class SmsOutcome(val contact: EmergencyContact, val ok: Boolean, val note: String)

data class DispatchReport(
    val dryRun: Boolean,
    val message: String,
    val sms: List<SmsOutcome>,
    val callNumber: String,
    val callOk: Boolean,
    val callNote: String,
)

/** Sends the SMS and places the call, or, in a dry run, only says what it would do. */
object Dispatcher {
    fun dispatch(context: Context, settings: Settings, dryRun: Boolean): DispatchReport {
        val message = EmergencyMessage.build(LocationCache.best(context), System.currentTimeMillis(), ZoneId.systemDefault(), dryRun)
        val sms = settings.contacts.map { contact ->
            if (dryRun) SmsOutcome(contact, true, "would text") else sendSms(context, contact, message)
        }
        val number = settings.callNumber.trim()
        val emergency = EmergencyNumbers.isLikelyEmergency(number)
        val (callOk, callNote) = when {
            number.isEmpty() -> false to "no call number set"
            dryRun -> true to if (emergency) "would open the dialer with $number (Android blocks auto-calling emergency numbers)" else "would call on speaker"
            else -> placeCall(context, number, emergency)
        }
        return DispatchReport(dryRun, message, sms, number, callOk, callNote)
    }

    private fun sendSms(context: Context, contact: EmergencyContact, message: String): SmsOutcome {
        if (!granted(context, Manifest.permission.SEND_SMS)) return SmsOutcome(contact, false, "SMS permission missing")
        return try {
            val base = if (Build.VERSION.SDK_INT >= 31) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
            val subId = SmsManager.getDefaultSmsSubscriptionId()
            val sms = if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID && Build.VERSION.SDK_INT >= 31) {
                base.createForSubscriptionId(subId)
            } else {
                base
            }
            val parts = sms.divideMessage(message)
            sms.sendMultipartTextMessage(contact.number, null, parts, null, null)
            SmsOutcome(contact, true, "sent")
        } catch (e: Exception) {
            SmsOutcome(contact, false, e.message ?: e.javaClass.simpleName)
        }
    }

    @SuppressLint("MissingPermission") // checked on the first line
    private fun placeCall(context: Context, number: String, emergency: Boolean): Pair<Boolean, String> {
        if (!granted(context, Manifest.permission.CALL_PHONE)) return false to "Phone permission missing"
        val uri = Uri.fromParts("tel", number, null)
        val extras = Bundle().apply { putBoolean(TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, true) }
        val note = if (emergency) "dialer opened with $number, tap call" else "calling on speaker"
        return try {
            context.getSystemService(TelecomManager::class.java).placeCall(uri, extras)
            true to note
        } catch (_: Exception) {
            try {
                context.startActivity(
                    Intent(Intent.ACTION_CALL, uri)
                        .putExtra(TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                true to note
            } catch (e: Exception) {
                false to (e.message ?: "call failed")
            }
        }
    }

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
