package dev.sahilkashid.crashguard.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactsCodecTest {
    @Test
    fun roundTrips() {
        val list = listOf(EmergencyContact("Mum", "+91 98765 43210"), EmergencyContact("Dad, home", "022-1234"))
        assertEquals(list, ContactsCodec.decode(ContactsCodec.encode(list)))
    }

    @Test
    fun emptyAndBrokenInputDecodeSafely() {
        assertTrue(ContactsCodec.decode(null).isEmpty())
        assertTrue(ContactsCodec.decode("").isEmpty())
        assertTrue(ContactsCodec.decode("garbage").isEmpty())
    }

    @Test
    fun addSkipsDuplicateNumbers() {
        val one = listOf(EmergencyContact("Mum", "+91 98765-43210"))
        assertEquals(one, ContactsCodec.add(one, EmergencyContact("Mother", "+919876543210")))
        assertEquals(2, ContactsCodec.add(one, EmergencyContact("Dad", "+91 99999 00000")).size)
        assertEquals(one, ContactsCodec.add(one, EmergencyContact("Blank", "  ")))
    }

    @Test
    fun defaultsComeFromTheModel() {
        val s = Settings()
        assertEquals("112", s.callNumber)
        assertEquals(30, s.countdownSeconds)
        assertEquals(false, s.autoStart)
        assertEquals(3, s.callRounds)
        assertEquals(true, s.finalCall)
    }

    @Test
    fun moveReordersForCallPriority() {
        val a = EmergencyContact("A", "1"); val b = EmergencyContact("B", "2"); val c = EmergencyContact("C", "3")
        assertEquals(listOf(b, a, c), ContactsCodec.move(listOf(a, b, c), 1, 0))
        assertEquals(listOf(b, c, a), ContactsCodec.move(listOf(a, b, c), 0, 9))
        assertEquals(listOf(a, b, c), ContactsCodec.move(listOf(a, b, c), 5, 0))
    }
}
