package dev.sahilkashid.crashguard.alert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class EmergencyMessageTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    private val noon = ZonedDateTime.of(2026, 12, 3, 11, 42, 0, 0, ist).toInstant().toEpochMilli()

    @Test
    fun includesMapsLinkAndLocalTime() {
        val msg = EmergencyMessage.build(Fix(18.520430, 73.856743, 12f, 5_000), noon, ist)
        assertTrue(msg, msg.contains("https://maps.google.com/?q=18.520430,73.856743"))
        assertTrue(msg, msg.contains("3 Dec 2026, 11:42 AM IST"))
        assertTrue(msg, msg.contains("±12 m"))
        assertFalse(msg.contains("min old"))
        assertFalse(msg.contains("TEST"))
    }

    @Test
    fun saysHowOldAStaleFixIs() {
        val msg = EmergencyMessage.build(Fix(1.0, 2.0, null, 4 * 60_000L), noon, ist)
        assertTrue(msg, msg.contains("(4 min old)"))
    }

    @Test
    fun tellsContactsToExpectACall() {
        assertTrue(EmergencyMessage.build(null, noon, ist).contains("calling my contacts now"))
    }

    @Test
    fun handlesNoLocation() {
        val msg = EmergencyMessage.build(null, noon, ist)
        assertTrue(msg.contains("Location unavailable."))
    }

    @Test
    fun dryRunIsMarked() {
        assertTrue(EmergencyMessage.build(null, noon, ist, dryRun = true).startsWith("[TEST, not real]"))
    }

    @Test
    fun mapsLinkUsesDotDecimalsAndSixPlaces() {
        assertEquals("https://maps.google.com/?q=-33.900000,151.200000", EmergencyMessage.mapsLink(Fix(-33.9, 151.2, null, 0)))
    }

    @Test
    fun recognisesEmergencyNumbers() {
        assertTrue(EmergencyNumbers.isLikelyEmergency("112"))
        assertTrue(EmergencyNumbers.isLikelyEmergency(" 1 1 2 "))
        assertTrue(EmergencyNumbers.isLikelyEmergency("108"))
        assertFalse(EmergencyNumbers.isLikelyEmergency("+91 98765 43210"))
    }
}
