package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Voice timers (#13) and continued conversation (#14): the parts with no Android in them. */
class TimerLogicTest {
    /** VoiceAssistantTimerEventResponse as Home Assistant sends it (aioesphomeapi api.proto, message 115). */
    private fun wire(event: Int, id: String, name: String, total: Int, left: Int, active: Boolean): ByteArray =
        EspProto.Writer().uint(1, event).string(2, id).string(3, name).uint(4, total).uint(5, left).bool(6, active).bytes()

    @Test fun `the mirror offers timers to Home Assistant`() {
        assertEquals(8, EspProto.VA_TIMERS)
        assertEquals(EspProto.VA_TIMERS, EspProto.VA_FLAGS and EspProto.VA_TIMERS)
        assertEquals(115, EspProto.VOICE_ASSISTANT_TIMER_EVENT)
    }

    @Test fun `a timer event is read field by field`() {
        val (type, t) = TimerLogic.parse(wire(TimerLogic.STARTED, "abc", "pasta", 300, 299, true), 1_000)
        assertEquals(TimerLogic.STARTED, type)
        assertEquals(TimerLogic.Timer("abc", "pasta", 300, 299, true, 1_000), t)
        // the first event type is 0, which protobuf leaves off the wire: it still reads as "started"
        assertEquals(TimerLogic.STARTED, TimerLogic.parse(wire(0, "x", "", 60, 60, true), 0).first)
    }

    @Test fun `a running timer counts down on the mirror and a paused one does not`() {
        val running = TimerLogic.Timer("a", "", 60, 60, true, 0)
        assertEquals(50, running.leftAt(10_000))
        assertEquals(0, running.leftAt(120_000))
        assertEquals(60, running.copy(active = false).leftAt(10_000))
    }

    @Test fun `a finished timer rings until someone stops it`() {
        val b = TimerLogic.Board()
        val t = TimerLogic.Timer("a", "eggs", 300, 300, true, 0)
        assertEquals(TimerLogic.Ring.NONE, b.apply(TimerLogic.STARTED, t, 0))
        assertEquals(1, b.all().size)
        assertEquals(TimerLogic.Ring.START, b.apply(TimerLogic.FINISHED, t.copy(secondsLeft = 0), 300_000))
        assertTrue(b.all().isEmpty())
        assertTrue(b.keepRinging(301_000))
        assertTrue(b.dismiss())
        assertFalse(b.keepRinging(302_000))
        assertFalse(b.dismiss())
    }

    @Test fun `nobody stops it, so it gives up after the longest ring`() {
        val b = TimerLogic.Board()
        b.apply(TimerLogic.FINISHED, TimerLogic.Timer("a", "", 1, 0, false, 0), 0)
        assertTrue(b.keepRinging(TimerLogic.RING_MAX_MS - 1))
        assertFalse(b.keepRinging(TimerLogic.RING_MAX_MS))
        assertNull(b.ringing)
    }

    @Test fun `cancelling the ringing timer stops the ring, cancelling another does not`() {
        val b = TimerLogic.Board()
        val a = TimerLogic.Timer("a", "", 60, 60, true, 0)
        val other = TimerLogic.Timer("b", "", 60, 60, true, 0)
        b.apply(TimerLogic.STARTED, a, 0); b.apply(TimerLogic.STARTED, other, 0)
        assertEquals(TimerLogic.Ring.START, b.apply(TimerLogic.FINISHED, a, 60_000))
        assertEquals(TimerLogic.Ring.NONE, b.apply(TimerLogic.CANCELLED, other, 61_000))
        assertTrue(b.keepRinging(61_000))
        b.apply(TimerLogic.FINISHED, other, 62_000)
        assertEquals(TimerLogic.Ring.STOP, b.apply(TimerLogic.CANCELLED, other, 63_000))
    }

    @Test fun `updates replace the copy and the status shows names and seconds only`() {
        val b = TimerLogic.Board()
        b.apply(TimerLogic.STARTED, TimerLogic.Timer("a", "tea \"green\"", 120, 120, true, 0), 0)
        b.apply(TimerLogic.UPDATED, TimerLogic.Timer("a", "tea \"green\"", 180, 150, false, 5_000), 5_000)
        assertEquals("{\"ringing\":false,\"timers\":[{\"name\":\"tea \\\"green\\\"\",\"total_s\":180,\"left_s\":150,\"running\":false}]}", b.json(9_000))
        assertFalse("the timer id is not shown", b.json(9_000).contains("\"a\""))
    }

    @Test fun `a follow-up turn is wanted only when Home Assistant says so`() {
        assertEquals("01JABC", FollowUp.fromIntentEnd(mapOf("conversation_id" to "01JABC", "continue_conversation" to "1", "speech" to "Which room?")))
        assertNull(FollowUp.fromIntentEnd(mapOf("conversation_id" to "01JABC", "continue_conversation" to "0")))
        assertNull(FollowUp.fromIntentEnd(emptyMap()))
        assertEquals("", FollowUp.fromIntentEnd(mapOf("continue_conversation" to "1")))
    }

    @Test fun `the next turn carries the conversation id in field 2`() {
        val f = EspProto.parse(EspProto.voiceAssistantRequest(true, conversationId = "01JABC", wakeWordPhrase = "Hey Jarvis"))
        assertTrue(f.bool(1))
        assertEquals("01JABC", f.string(2))
        assertEquals("Hey Jarvis", f.string(5))
    }

    @Test fun `intent end is event 6`() = assertEquals(6, EspProto.EV_INTENT_END)
}
