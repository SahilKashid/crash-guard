package dev.sahilkashid.crashguard.data

import dev.sahilkashid.crashguard.detection.CrashThresholds

data class EmergencyContact(val name: String, val number: String)

/** One source of truth for defaults: fresh installs and Reset both use these. */
data class Settings(
    val contacts: List<EmergencyContact> = emptyList(),
    val callNumber: String = CrashThresholds.DEFAULT_CALL_NUMBER,
    val countdownSeconds: Int = CrashThresholds.COUNTDOWN_DEFAULT_S,
    val impactG: Double = CrashThresholds.IMPACT_G,
    val soundDetection: Boolean = false,
    val autoStart: Boolean = false,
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

    fun normalize(number: String): String = number.filter { it.isDigit() || it == '+' }

    private fun clean(s: String) = s.replace(FIELD, ' ').replace(RECORD, ' ').trim()
}
