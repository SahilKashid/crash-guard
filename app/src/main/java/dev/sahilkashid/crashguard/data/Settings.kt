package dev.sahilkashid.crashguard.data

import dev.sahilkashid.crashguard.detection.AlertDefaults
import dev.sahilkashid.crashguard.detection.Sensitivity

data class EmergencyContact(val name: String, val number: String)

/** One source of truth for defaults: fresh installs and Reset both use these. */
data class Settings(
    val contacts: List<EmergencyContact> = emptyList(),
    val callNumber: String = AlertDefaults.CALL_NUMBER,
    val countdownSeconds: Int = AlertDefaults.COUNTDOWN_DEFAULT_S,
    val sensitivity: Sensitivity = Sensitivity.NORMAL,
    /** Rounds through the contact list in the call chain. */
    val callRounds: Int = 3,
    /** Finish the chain by calling [callNumber] (e.g. 112). */
    val finalCall: Boolean = true,
    /** Mic loudness cue. Off by default: an open mic keeps the CPU awake and costs battery. */
    val soundDetection: Boolean = false,
    /** Auto trip detection: starts and stops Driving mode. Stored under the old auto-start key. */
    val autoStart: Boolean = false,
    /** Keeps a tiny "Watching for trips" foreground service while auto trip detection is on, so the phone doesn't kill the app. */
    val tripWatcher: Boolean = true,
    /** Optional car Bluetooth device whose connection starts (and disconnection ends) a trip. */
    val carBtAddress: String = "",
    val carBtName: String = "",
)

/** Stores contacts in one string. Unit/record separators never appear in names or numbers. */
object ContactsCodec {
    private const val FIELD = '\u001F'
    private const val RECORD = '\u001E'

    fun encode(contacts: List<EmergencyContact>): String =
        contacts.joinToString(RECORD.toString()) { "${clean(it.name)}$FIELD${clean(it.number)}" }

    fun decode(raw: String?): List<EmergencyContact> {
        if (raw.isNullOrEmpty()) return emptyList()
        return raw.split(RECORD).mapNotNull { record ->
            val parts = record.split(FIELD)
            if (parts.size != 2 || parts[1].isBlank()) null else EmergencyContact(parts[0], parts[1])
        }
    }

    /** Adds unless the same number (ignoring spaces and dashes) is already there. */
    fun add(contacts: List<EmergencyContact>, contact: EmergencyContact): List<EmergencyContact> {
        val key = normalize(contact.number)
        if (key.isEmpty() || contacts.any { normalize(it.number) == key }) return contacts
        return contacts + contact
    }

    /** Moves the contact at [from] to [to], clamped to the list. */
    fun move(contacts: List<EmergencyContact>, from: Int, to: Int): List<EmergencyContact> {
        if (from !in contacts.indices) return contacts
        val target = to.coerceIn(0, contacts.size - 1)
        if (target == from) return contacts
        return contacts.toMutableList().apply { add(target, removeAt(from)) }
    }

    fun normalize(number: String): String = number.filter { it.isDigit() || it == '+' }

    private fun clean(s: String) = s.replace(FIELD, ' ').replace(RECORD, ' ').trim()
}
