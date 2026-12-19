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
        assertEquals(Reply(true, "4821"), GuardianReply.parse("YES 4821"))
        assertEquals(Reply(false, "4821"), GuardianReply.parse("no 4821"))
        assertEquals(Reply(true, "4821"), GuardianReply.parse("yes, 4821"))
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

    @Test fun yesWithoutCodeAnswersWaitingRequest() =
        assertEquals(Outcome.Answer(true), GuardianReply.evaluate(Reply(true, ""), waiting = true, expectedCode = "4821"))

    @Test fun noWithMatchingCodeAnswersWaitingRequest() =
        assertEquals(Outcome.Answer(false), GuardianReply.evaluate(Reply(false, "4821"), waiting = true, expectedCode = "4821"))

    @Test fun wrongCodeIsStale() =
        assertEquals(Outcome.StaleCode, GuardianReply.evaluate(Reply(true, "1111"), waiting = true, expectedCode = "4821"))

    @Test fun replyWithNothingWaitingIsIgnored() {
        assertEquals(Outcome.NothingWaiting, GuardianReply.evaluate(Reply(true, ""), waiting = false, expectedCode = ""))
        // Even a matching code cannot approve once the request has expired or been answered.
        assertEquals(Outcome.NothingWaiting, GuardianReply.evaluate(Reply(true, "4821"), waiting = false, expectedCode = "4821"))
    }

    @Test fun approvalRequestSmsRoundTrips() {
        // The guardian receives the request, reads the code from it, and replies with that code.
        val request = SmsText.build("Ravi", "9876543210", "APPROVE_REQ", mins = 34, app = "PhonePe", code = "4821")
        assertEquals("APPROVE_REQ", AlertType.of(request))
        val code = AlertType.code(request)
        assertEquals("4821", code)
        val reply = GuardianReply.parse("YES $code")!!
        assertEquals(Outcome.Answer(true), GuardianReply.evaluate(reply, waiting = true, expectedCode = "4821"))
    }

    // ---- only saved guardian numbers may reply: numbers are compared by their last 10 digits ----

    @Test fun phoneNumbersNormaliseToLastTenDigits() {
        assertEquals("9876543210", Phone.norm("+91 98765 43210"))
        assertEquals("9876543210", Phone.norm("09876543210"))
        assertEquals("9876543210", Phone.norm("98765-43210"))
        assertEquals("12345", Phone.norm("12345"))
    }
}
