package com.sahaj.mobile.assistance.adapters

import com.sahaj.mobile.ScreenControl

internal enum class WhatsAppPage { CHAT, ATTACHMENTS, GALLERY, PRIVATE_PICKER, PREVIEW, UNCLASSIFIED }
internal enum class AttachmentMode { UNRESOLVED, DOCUMENT, CONVERT }
internal enum class RecipientMatch { VERIFIED, WRONG, AMBIGUOUS, UNKNOWN }

internal data class RecipientProof(
    val match: RecipientMatch, val goalRevision: Long, val screenRevision: Long, val window: Int,
)

/** Typed, volatile facts from an independently classified window. No contacts or filenames. */
internal data class WhatsAppEvidence(
    val page: WhatsAppPage, val window: Int, val revision: Long, val eligible: Boolean,
    val recipient: RecipientProof? = null, val controls: Set<ScreenControl> = emptySet(),
    val staging: DocumentStagingProof? = null,
)

/** Must come from independently verified preview evidence, never from detecting the activity alone. */
internal data class DocumentStagingProof(val goalRevision: Long, val screenRevision: Long, val window: Int)

internal enum class WhatsAppStep {
    WAIT, PAUSE, ASK_MODE, CHECK_CHAT, WRONG_CHAT, GALLERY_BACK, ATTACH, DOCUMENT, REVIEW, HANDOFF,
}

/** Local policy for controlled fixtures. Live observer admission remains disabled until device proof. */
internal class WhatsAppAdapter {
    private var goalRevision = 0L
    private var mode = AttachmentMode.UNRESOLVED
    private var latestRevision = 0L
    private var pendingDocument: WhatsAppEvidence? = null
    private var pause: PickerPause? = null
    private var returnedFromDocument = false

    private data class PickerPause(val revision: Long, val documentRoute: Boolean)

    fun setGoal(revision: Long, mode: AttachmentMode) {
        require(revision > goalRevision)
        goalRevision = revision
        this.mode = mode
        pendingDocument = null
        returnedFromDocument = false
        // A goal correction cannot restore picker access.
        pause = pause?.copy(documentRoute = false)
    }

    fun next(evidence: WhatsAppEvidence): WhatsAppStep {
        if (!current(evidence)) return WhatsAppStep.WAIT
        if (evidence.page == WhatsAppPage.PRIVATE_PICKER) {
            // Only an independently observed Document route can later authorize staging.
            pause = pause ?: PickerPause(evidence.revision, false)
            pendingDocument = null
            returnedFromDocument = false
            return WhatsAppStep.PAUSE
        }
        if (pause != null) return WhatsAppStep.PAUSE
        pendingDocument = null
        if (!evidence.eligible || evidence.page == WhatsAppPage.UNCLASSIFIED) {
            returnedFromDocument = false
            return WhatsAppStep.PAUSE
        }
        if (evidence.page == WhatsAppPage.GALLERY) {
            returnedFromDocument = false
            return WhatsAppStep.GALLERY_BACK
        }
        if (mode == AttachmentMode.UNRESOLVED) return WhatsAppStep.ASK_MODE
        if (mode != AttachmentMode.DOCUMENT) return WhatsAppStep.HANDOFF
        when (recipient(evidence)) {
            RecipientMatch.VERIFIED -> Unit
            RecipientMatch.WRONG -> {
                returnedFromDocument = false
                return WhatsAppStep.WRONG_CHAT
            }
            else -> {
                returnedFromDocument = false
                return WhatsAppStep.CHECK_CHAT
            }
        }
        return when (evidence.page) {
            WhatsAppPage.CHAT -> {
                returnedFromDocument = false
                if (evidence.controls == setOf(ScreenControl.ATTACH)) WhatsAppStep.ATTACH
                else WhatsAppStep.WAIT
            }
            WhatsAppPage.ATTACHMENTS -> {
                returnedFromDocument = false
                if (evidence.controls == setOf(ScreenControl.DOCUMENT_OPTION)) {
                    pendingDocument = evidence
                    WhatsAppStep.DOCUMENT
                } else WhatsAppStep.WAIT
            }
            WhatsAppPage.PREVIEW -> {
                if (returnedFromDocument && evidence.staging ==
                    DocumentStagingProof(goalRevision, evidence.revision, evidence.window)
                ) WhatsAppStep.REVIEW else WhatsAppStep.HANDOFF
            }
            else -> WhatsAppStep.PAUSE
        }
    }

    /** The route fact must be verified by native evidence before entering the private surface. */
    fun enterDocumentPicker(source: WhatsAppEvidence, pickerRevision: Long, routeVerified: Boolean): Boolean {
        if (pause != null || !routeVerified || source != pendingDocument ||
            source.revision != latestRevision || pickerRevision <= latestRevision) return false
        latestRevision = pickerRevision
        pause = PickerPause(pickerRevision, true)
        pendingDocument = null
        returnedFromDocument = false
        return true
    }

    /** The caller supplies fresh foreground evidence only after the user's explicit resume. */
    fun resume(evidence: WhatsAppEvidence): Boolean {
        val paused = pause ?: return false
        if (evidence.revision <= paused.revision || !current(evidence) || !evidence.eligible ||
            evidence.page !in setOf(WhatsAppPage.CHAT, WhatsAppPage.ATTACHMENTS, WhatsAppPage.PREVIEW) ||
            recipient(evidence) != RecipientMatch.VERIFIED
        ) return false
        pause = null
        returnedFromDocument = paused.documentRoute && evidence.page == WhatsAppPage.PREVIEW
        return true
    }

    private fun current(evidence: WhatsAppEvidence): Boolean {
        if (goalRevision == 0L || evidence.revision <= 0 || evidence.revision < latestRevision) return false
        latestRevision = evidence.revision
        return true
    }

    private fun recipient(evidence: WhatsAppEvidence): RecipientMatch =
        evidence.recipient?.takeIf {
            it.goalRevision == goalRevision && it.window == evidence.window &&
                it.screenRevision == evidence.revision && evidence.window >= 0
        }?.match ?: RecipientMatch.UNKNOWN
}
