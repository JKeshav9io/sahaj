package com.sahaj.mobile

import com.sahaj.mobile.assistance.AssistanceContract
import com.sahaj.mobile.assistance.AssistanceReply
import com.sahaj.mobile.assistance.AssistanceSession
import java.util.Properties
import org.junit.Assert.*
import org.junit.Test

class AssistanceSessionTest {
    private val fixtures = Properties().apply {
        checkNotNull(this@AssistanceSessionTest.javaClass.classLoader?.getResourceAsStream("assistance-v2.properties")).use(::load)
    }

    @Test fun rejectsMalformedProposals() {
        for (name in listOf("duplicate", "wrong_type", "extra", "missing", "bad_target")) {
            assertNull(name, AssistanceContract.decode(fixtures.getProperty(name)))
        }
    }

    @Test fun visualReattachmentCommitsSilentlyButNewTurnAndFactsSpeak() {
        val flow = AssistanceSession("17")
        val open = (AssistanceContract.decode(fixtures.getProperty("proposal")) as AssistanceReply.Step).proposal
        val font = (AssistanceContract.decode(fixtures.getProperty("step")) as AssistanceReply.Step).proposal
        fun accept(step: com.sahaj.mobile.assistance.Proposal, inSettings: Boolean, speaks: Boolean) {
            assertTrue(flow.receive(step, inSettings))
            assertEquals(step, flow.commit())
            assertEquals(speaks, flow.shouldSpeak(step))
            if (speaks) flow.recordSpeech(step)
        }
        accept(open.copy(binding = flow.request(1)), false, true)
        accept(font.copy(binding = flow.screen(true)), true, true)
        flow.retire()
        accept(font.copy(binding = flow.screen(true)), true, false)
        assertEquals("font", flow.goal)
        accept(font.copy(binding = flow.screen(true, "decreased"), template = "decreased"), true, true)
        accept(font.copy(binding = flow.screen(true, "display_changed"), template = "display_changed"), true, true)
        accept(font.copy(binding = flow.request(2)), true, true) // explicit Repeat
        accept(font.copy(binding = flow.request(3), language = "hi"), true, true)
        accept(font.copy(binding = flow.screen(true), language = "hi"), true, true)
        flow.retire()
        accept(font.copy(binding = flow.screen(true), language = "hi"), true, false)
    }

    @Test fun staleCompletionCannotCommitAcrossShadeRetirement() {
        val session = AssistanceSession("17")
        val open = (AssistanceContract.decode(fixtures.getProperty("proposal")) as AssistanceReply.Step).proposal
        session.request(turn = 1)
        assertTrue(session.receive(open, false))
        session.commit()
        val update = session.screen(false)
        val done = open.copy(binding = update, goal = "none", revision = 2, template = "increased")
        assertFalse(session.receive(done, true, verifiedIncrease = false))
        val pending = done.copy(binding = session.screen(false))
        session.retire()
        assertFalse(session.receive(pending, true, verifiedIncrease = true))
        assertNull(session.commit())
    }

    @Test fun commitsOnceAndRejectsRetiredTarget() {
        val session = AssistanceSession("17")
        val open = (AssistanceContract.decode(fixtures.getProperty("proposal")) as AssistanceReply.Step).proposal
        assertEquals(open.binding, session.request(turn = 1))
        assertTrue(session.receive(open, false))
        assertFalse(session.receive(open, false))
        assertEquals("none", session.goal)
        assertEquals(open, session.commit())
        assertNull(session.commit())
        val step = (AssistanceContract.decode(fixtures.getProperty("step")) as AssistanceReply.Step).proposal
        val screen = session.screen(true)
        assertTrue(session.receive(step.copy(binding = screen), true))
        session.retire()
        assertNull(session.commit())
        assertFalse(session.receive(step.copy(binding = screen), true))
    }
}
