package com.kavachcircle.app

import com.kavachcircle.app.GuardianReply.Outcome
import com.kavachcircle.app.GuardianReply.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuardianReplyTest {

    // ---- parsing ----

    @Test fun plainYesAndNo() {
        assertEquals(Reply(true, ""), GuardianReply.parse("YES"))
        assertEquals(Reply(false, ""), GuardianReply.parse("NO"))
    }

    @Test fun caseAndSurroundingSpaceDoNotMatter() {
        assertEquals(Reply(true, ""), GuardianReply.parse("  yes "))
        assertEquals(Reply(false, ""), GuardianReply.parse("No."))
        assertEquals(Reply(true, ""), GuardianReply.parse("Yes!"))
    }

    @Test fun replyWithCode() {
        assertEquals(Reply(true, "482193"), GuardianReply.parse("YES 482193"))
        assertEquals(Reply(false, "482193"), GuardianReply.parse("no 482193"))
        assertEquals(Reply(true, "482193"), GuardianReply.parse("yes, 482193"))
        assertEquals(Reply(true, "048219"), GuardianReply.parse("haan 048219"))
    }

    @Test fun hindiAndShortReplies() {
        for (w in listOf("haan", "han", "ha", "ok", "OK", "y")) assertEquals(w, true, GuardianReply.parse(w)?.yes)
        for (w in listOf("nahi", "nahin", "na", "n")) assertEquals(w, false, GuardianReply.parse(w)?.yes)
    }

    @Test fun replyWordFollowedByMoreText() {
        assertEquals(Reply(true, ""), GuardianReply.parse("yes go ahead"))
        assertEquals(Reply(false, ""), GuardianReply.parse("no don't pay"))
    }

    @Test fun wordsThatOnlyStartLikeAReplyAreNotReplies() {
        assertNull(GuardianReply.parse("Yesterday was fine"))
        assertNull(GuardianReply.parse("Not sure, calling you"))
        assertNull(GuardianReply.parse("Nah"))
        assertNull(GuardianReply.parse("Okay"))
    }

    @Test fun ordinaryMessagesAreNotReplies() {
        assertNull(GuardianReply.parse("Call me when you are free"))
        assertNull(GuardianReply.parse(""))
        assertNull(GuardianReply.parse("I said yes"))
    }

    // ---- matching against the waiting request ----

    @Test fun yesWithoutCodeIsRefused() =
        assertEquals(Outcome.MissingCode, GuardianReply.evaluate(Reply(true, ""), waiting = true, expectedCode = "482193"))

    @Test fun noWithoutCodeIsAlsoRefused() =
        assertEquals(Outcome.MissingCode, GuardianReply.evaluate(Reply(false, ""), waiting = true, expectedCode = "482193"))

    @Test fun noWithMatchingCodeAnswersWaitingRequest() =
        assertEquals(Outcome.Answer(false), GuardianReply.evaluate(Reply(false, "482193"), waiting = true, expectedCode = "482193"))

    @Test fun wrongCodeIsStale() =
        assertEquals(Outcome.StaleCode, GuardianReply.evaluate(Reply(true, "111111"), waiting = true, expectedCode = "482193"))

    @Test fun oldFourDigitCodeIsStale() =
        assertEquals(Outcome.StaleCode, GuardianReply.evaluate(Reply(true, "4821"), waiting = true, expectedCode = "482193"))

    @Test fun anotherGuardiansCodeIsStale() {
        // Rahul's code read off Rahul's SMS does not work from Priya's number: Priya's expected code differs.
        val codes = mapOf("9000000001" to "482193", "9000000002" to "730515")
        assertEquals(Outcome.StaleCode, GuardianReply.evaluate(Reply(true, codes.getValue("9000000001")), true, codes.getValue("9000000002")))
    }

    @Test fun replyWithNothingWaitingIsIgnored() {
        assertEquals(Outcome.NothingWaiting, GuardianReply.evaluate(Reply(true, ""), waiting = false, expectedCode = ""))
        // Even a matching code cannot approve once the request has expired or been answered.
        assertEquals(Outcome.NothingWaiting, GuardianReply.evaluate(Reply(true, "482193"), waiting = false, expectedCode = "482193"))
        // A guardian who was not sent a code for this request cannot answer it.
        assertEquals(Outcome.NothingWaiting, GuardianReply.evaluate(Reply(true, "482193"), waiting = true, expectedCode = ""))
    }

    @Test fun approvalRequestSmsRoundTrips() {
        // The guardian receives the request, reads the code from it, and replies with that code.
        val request = SmsText.build("Ravi", "9876543210", "APPROVE_REQ", mins = 34, app = "PhonePe", code = "482193")
        assertEquals("APPROVE_REQ", AlertType.of(request))
        val code = AlertType.code(request)
        assertEquals("482193", code)
        val reply = GuardianReply.parse("YES $code")!!
        assertEquals(Outcome.Answer(true), GuardianReply.evaluate(reply, waiting = true, expectedCode = "482193"))
    }

    // ---- only saved guardian numbers may reply: numbers are compared by their last 10 digits ----

    @Test fun phoneNumbersNormaliseToLastTenDigits() {
        assertEquals("9876543210", Phone.norm("+91 98765 43210"))
        assertEquals("9876543210", Phone.norm("09876543210"))
        assertEquals("9876543210", Phone.norm("98765-43210"))
        assertEquals("12345", Phone.norm("12345"))
    }
}
