package dev.sahilkashid.crashguard.alert

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.CallLog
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
    val plan: List<Pair<CallTarget, Int>>,
)

enum class DialResult { STARTED, DIALER, FAILED }

/** SMS (the written record) and the dial primitive the call chain uses. */
object Dispatcher {
    fun buildChain(settings: Settings): CallChain {
        val contacts = settings.contacts.map { CallTarget(it.name, it.number, EmergencyNumbers.isLikelyEmergency(it.number)) }
        val number = settings.callNumber.trim()
        val final = if (settings.finalCall && number.isNotEmpty()) {
            CallTarget(if (EmergencyNumbers.isLikelyEmergency(number)) "Emergency $number" else number, number, EmergencyNumbers.isLikelyEmergency(number))
        } else {
            null
        }
        return CallChain(contacts, final, ChainConfig(rounds = ChainConfig.clampRounds(settings.callRounds)))
    }

    fun sendSms(context: Context, settings: Settings, dryRun: Boolean): DispatchReport {
        val message = EmergencyMessage.build(LocationCache.best(context), System.currentTimeMillis(), ZoneId.systemDefault(), dryRun)
        val sms = settings.contacts.map { contact ->
            if (dryRun) SmsOutcome(contact, true, "would text") else sendOne(context, contact, message)
        }
        return DispatchReport(dryRun, message, sms, buildChain(settings).plan())
    }

    private fun sendOne(context: Context, contact: EmergencyContact, message: String): SmsOutcome {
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
            sms.sendMultipartTextMessage(contact.number, null, sms.divideMessage(message), null, null)
            SmsOutcome(contact, true, "sent")
        } catch (e: Exception) {
            SmsOutcome(contact, false, e.message ?: e.javaClass.simpleName)
        }
    }

    /** Places one speakerphone call. Emergency numbers only open the dialer. */
    @SuppressLint("MissingPermission") // checked on the first line
    fun dial(context: Context, target: CallTarget): DialResult {
        if (!granted(context, Manifest.permission.CALL_PHONE)) return DialResult.FAILED
        val uri = Uri.fromParts("tel", target.number, null)
        val extras = Bundle().apply { putBoolean(TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, true) }
        val ok = try {
            context.getSystemService(TelecomManager::class.java).placeCall(uri, extras)
            true
        } catch (_: Exception) {
            try {
                context.startActivity(
                    Intent(Intent.ACTION_CALL, uri)
                        .putExtra(TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                true
            } catch (_: Exception) {
                false
            }
        }
        return when {
            !ok -> DialResult.FAILED
            target.emergency -> DialResult.DIALER
            else -> DialResult.STARTED
        }
    }

    /** Best effort: some phones honour this for the system call too. */
    fun nudgeSpeaker(context: Context) {
        try {
            @Suppress("DEPRECATION")
            context.getSystemService(AudioManager::class.java)?.isSpeakerphoneOn = true
        } catch (_: Exception) {}
    }

    /**
     * Talk time in seconds of the newest outgoing call to [number] since [sinceMs],
     * from the call log. Null when the log can't be read.
     */
    fun connectedSeconds(context: Context, number: String, sinceMs: Long): Int? {
        if (!granted(context, Manifest.permission.READ_CALL_LOG)) return null
        val key = number.filter { it.isDigit() }.takeLast(8)
        return try {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DURATION),
                "${CallLog.Calls.TYPE} = ? AND ${CallLog.Calls.DATE} >= ?",
                arrayOf(CallLog.Calls.OUTGOING_TYPE.toString(), (sinceMs - 5_000).toString()),
                "${CallLog.Calls.DATE} DESC",
            )?.use { c ->
                while (c.moveToNext()) {
                    val n = (c.getString(0) ?: "").filter { it.isDigit() }.takeLast(8)
                    if (n == key) return@use c.getInt(1)
                }
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
