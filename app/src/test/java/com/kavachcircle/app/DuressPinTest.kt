package com.kavachcircle.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DuressPinTest {
    private val salt = "a1b2c3d4e5f60718"
    private val realHash = Pins.hash(salt, "1234")
    private val duressHash = Pins.hash(salt, "9876")

    @Test fun realPinUnlocks() = assertEquals(Pins.REAL, Pins.check(salt, "1234", realHash, duressHash))

    @Test fun duressPinIsRecognised() = assertEquals(Pins.DURESS, Pins.check(salt, "9876", realHash, duressHash))

    @Test fun otherPinsAreWrong() {
        for (pin in listOf("0000", "1235", "4321", "", "12345")) {
            assertEquals(pin, Pins.WRONG, Pins.check(salt, pin, realHash, duressHash))
        }
    }

    @Test fun guardianAccountHasNoDuressPin() {
        // Guardians store an empty duress hash, so nothing they type can trigger duress mode.
        assertEquals(Pins.REAL, Pins.check(salt, "1234", realHash, ""))
        assertEquals(Pins.WRONG, Pins.check(salt, "9876", realHash, ""))
        assertEquals(Pins.WRONG, Pins.check(salt, "", realHash, ""))
    }

    @Test fun noPinsSetMeansEverythingIsWrong() =
        assertEquals(Pins.WRONG, Pins.check(salt, "1234", null, null))

    @Test fun hashDependsOnSalt() {
        assertNotEquals(Pins.hash("salt-one", "1234"), Pins.hash("salt-two", "1234"))
        assertEquals(Pins.WRONG, Pins.check("other-salt", "1234", realHash, duressHash))
    }

    @Test fun pinsAreNotStoredInPlainText() {
        assertNotEquals("1234", realHash)
        assertEquals(64, realHash.length)
    }

    // ---- choosing PINs at setup ----

    @Test fun protectedPersonNeedsTwoDifferentPins() {
        assertNull(Pins.setupProblem("1234", "9876", victim = true))
        assertEquals("The duress PIN must be different", Pins.setupProblem("1234", "1234", victim = true))
    }

    @Test fun guardianTypesTheSamePinTwice() {
        assertNull(Pins.setupProblem("1234", "1234", victim = false))
        assertEquals("The two PINs do not match", Pins.setupProblem("1234", "1243", victim = false))
    }

    @Test fun pinsMustBeFourDigits() {
        assertEquals("Both must be 4 digits", Pins.setupProblem("123", "9876", victim = true))
        assertEquals("Both must be 4 digits", Pins.setupProblem("1234", "98765", victim = true))
        assertEquals("Both must be 4 digits", Pins.setupProblem("", "", victim = false))
    }

    // ---- what the guardians are told ----

    @Test fun duressSmsShowsAsDuressAlertOnGuardianPhone() {
        val sms = SmsText.build("Ravi", "9876543210", "DURESS")
        assertEquals("S.P.D URGENT: Ravi entered the duress PIN. Someone may be forcing them to switch off protection. Call 9876543210 now.", sms)
        assertEquals("DURESS", AlertType.of(sms))
    }

    @Test fun ordinaryTurnOffIsNotAnUrgentAlert() {
        val sms = SmsText.build("Ravi", "9876543210", "DISABLED")
        assertEquals("INFO", AlertType.of(sms))
    }

    @Test fun eachAlertSmsMapsToTheRightGuardianScreen() {
        fun type(t: String) = AlertType.of(SmsText.build("Ravi", "9876543210", t, 34, "PhonePe", "482193"))
        assertEquals("ALERT", type("ALERT"))
        assertEquals("ALERT", type("REMOTE"))
        assertEquals("ALERT", type("SHARE"))
        assertEquals("HELP", type("HELP"))
        assertEquals("HELP", type("SOS"))
        assertEquals("APPROVE_REQ", type("APPROVE_REQ"))
        assertEquals("TAMPER", type("TAMPER"))
    }
}
