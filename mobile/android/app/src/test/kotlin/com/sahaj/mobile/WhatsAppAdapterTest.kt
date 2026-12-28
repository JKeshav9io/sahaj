package com.sahaj.mobile

import com.sahaj.mobile.assistance.adapters.*
import org.junit.Assert.*
import org.junit.Test

class WhatsAppAdapterTest {
    private val adapter = WhatsAppAdapter().apply { setGoal(1, AttachmentMode.DOCUMENT) }

    private fun screen(
        page: WhatsAppPage, rev: Long, recipient: RecipientMatch = RecipientMatch.VERIFIED,
        control: ScreenControl? = null, goal: Long = 1,
    ) = WhatsAppEvidence(page, 10, rev, true, RecipientProof(recipient, goal, rev, 10), setOfNotNull(control))

    @Test fun protectsRecipientRouteAndStaleProofFromTwoStarts() {
        val chat = screen(WhatsAppPage.CHAT, 1, control = ScreenControl.ATTACH)
        assertEquals(WhatsAppStep.CHECK_CHAT, adapter.next(chat.copy(recipient = null)))
        assertEquals(WhatsAppStep.ATTACH, adapter.next(chat))
        val menu = screen(WhatsAppPage.ATTACHMENTS, 2, control = ScreenControl.DOCUMENT_OPTION)
        assertEquals(WhatsAppStep.WRONG_CHAT,
            adapter.next(menu.copy(recipient = menu.recipient?.copy(match = RecipientMatch.WRONG))))
        assertEquals(WhatsAppStep.CHECK_CHAT,
            adapter.next(menu.copy(recipient = menu.recipient?.copy(match = RecipientMatch.AMBIGUOUS))))
        assertEquals(WhatsAppStep.CHECK_CHAT, adapter.next(menu.copy(recipient = chat.recipient)))
        assertEquals(WhatsAppStep.WAIT, adapter.next(menu.copy(controls = setOf(ScreenControl.GALLERY_OPTION))))
        assertEquals(WhatsAppStep.DOCUMENT, adapter.next(menu))
        assertEquals(WhatsAppStep.GALLERY_BACK, adapter.next(screen(WhatsAppPage.GALLERY, 3)))
        assertFalse(adapter.enterDocumentPicker(menu, 4, true))
        adapter.setGoal(2, AttachmentMode.DOCUMENT)
        assertEquals(WhatsAppStep.CHECK_CHAT, adapter.next(menu.copy(revision = 4)))
    }

    @Test fun documentPickerRequiresExplicitResumeAndIndependentStaging() {
        val menu = screen(WhatsAppPage.ATTACHMENTS, 1, control = ScreenControl.DOCUMENT_OPTION)
        assertEquals(WhatsAppStep.DOCUMENT, adapter.next(menu))
        assertFalse(adapter.enterDocumentPicker(menu, 2, false))
        assertTrue(adapter.enterDocumentPicker(menu, 2, true))
        assertEquals(WhatsAppStep.PAUSE, adapter.next(screen(WhatsAppPage.PRIVATE_PICKER, 2)))
        val preview = screen(WhatsAppPage.PREVIEW, 3)
        assertEquals(WhatsAppStep.PAUSE, adapter.next(preview))
        assertFalse(adapter.resume(preview.copy(recipient = null)))
        assertTrue(adapter.resume(preview))
        assertEquals(WhatsAppStep.HANDOFF, adapter.next(preview))
        assertEquals(WhatsAppStep.HANDOFF, adapter.next(preview.copy(staging = DocumentStagingProof(1, 2, 10))))
        assertEquals(WhatsAppStep.REVIEW, adapter.next(preview.copy(staging = DocumentStagingProof(1, 3, 10))))
    }

    @Test fun cancellingOrCorrectingDuringPickerDoesNotProveStaging() {
        val menu = screen(WhatsAppPage.ATTACHMENTS, 1, control = ScreenControl.DOCUMENT_OPTION)
        adapter.next(menu)
        assertTrue(adapter.enterDocumentPicker(menu, 2, true))
        adapter.setGoal(2, AttachmentMode.DOCUMENT)
        val preview = screen(WhatsAppPage.PREVIEW, 3, goal = 2)
        assertEquals(WhatsAppStep.PAUSE, adapter.next(preview))
        assertTrue(adapter.resume(preview))
        assertEquals(WhatsAppStep.HANDOFF, adapter.next(preview.copy(staging = DocumentStagingProof(2, 3, 10))))
        val chat = screen(WhatsAppPage.CHAT, 4, control = ScreenControl.ATTACH, goal = 2)
        assertEquals(WhatsAppStep.ATTACH, adapter.next(chat))
        assertEquals(WhatsAppStep.WAIT, adapter.next(preview))
    }

    @Test fun blockedScreenOrUnclearModeCannotOfferTarget() {
        val menu = screen(WhatsAppPage.ATTACHMENTS, 1, control = ScreenControl.DOCUMENT_OPTION)
        assertEquals(WhatsAppStep.PAUSE, adapter.next(menu.copy(eligible = false)))
        adapter.setGoal(2, AttachmentMode.UNRESOLVED)
        assertEquals(WhatsAppStep.ASK_MODE, adapter.next(menu.copy(revision = 2)))
        adapter.setGoal(3, AttachmentMode.CONVERT)
        assertEquals(WhatsAppStep.HANDOFF, adapter.next(menu.copy(revision = 3)))
    }
}
