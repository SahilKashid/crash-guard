package dev.sahilkashid.crashguard.alert

/** One-line plan shown under the countdown ring. */
fun alertPlanCaption(contactCount: Int, rounds: Int, finalCall: Boolean, callNumber: String): String {
    fun people(n: Int) = if (n == 1) "1 contact" else "$n contacts"
    return when {
        contactCount > 0 -> "Then: SMS ${people(contactCount)} · call ${people(contactCount)} ×$rounds"
        finalCall && callNumber.isNotBlank() -> "Then: call $callNumber"
        else -> "Then: no contacts to alert"
    }
}
