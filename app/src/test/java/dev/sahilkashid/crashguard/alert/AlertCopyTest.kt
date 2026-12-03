package dev.sahilkashid.crashguard.alert

import org.junit.Assert.assertEquals
import org.junit.Test

class AlertCopyTest {
    @Test
    fun oneContact() {
        assertEquals("Then: SMS 1 contact · call 1 contact ×3", alertPlanCaption(1, 3, true, "112"))
    }

    @Test
    fun severalContacts() {
        assertEquals("Then: SMS 2 contacts · call 2 contacts ×5", alertPlanCaption(2, 5, true, "112"))
    }

    @Test
    fun noContactsUsesFinalNumber() {
        assertEquals("Then: call 112", alertPlanCaption(0, 3, true, "112"))
    }

    @Test
    fun noContactsAndNoFinalCall() {
        assertEquals("Then: no contacts to alert", alertPlanCaption(0, 3, false, "112"))
    }
}
