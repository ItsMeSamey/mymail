package app.smallthings.email.legacy.ui.compose

import android.content.DialogInterface.BUTTON_NEGATIVE
import android.content.DialogInterface.BUTTON_NEUTRAL
import android.content.DialogInterface.BUTTON_POSITIVE
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.compose.ComposerDraftDialog.Decision
import app.smallthings.email.legacy.ui.compose.ComposerDraftDialog.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComposerDraftDialogTest {
    @Test
    fun toolbarOriginsUseTopAndSystemBackKeepsBottom() {
        val top = app.smallthings.email.core.ui.dialog.NativeSheetEdge.TOP
        val bottom = app.smallthings.email.core.ui.dialog.NativeSheetEdge.BOTTOM
        Kind.values().forEach { assertEquals(top, it.entryEdge(true)) }
        assertEquals(top, Kind.CONFIRM_DISCARD.entryEdge(false))
        assertEquals(bottom, Kind.SAVE_OR_DISCARD.entryEdge(false))
        assertEquals(bottom, Kind.DISCARD_WITHOUT_DRAFT_FOLDER.entryEdge(false))
    }

    @Test
    fun discardChangesOnAnExistingDraftPreservesTheSavedMessage() {
        val kind = Kind.SAVE_OR_DISCARD
        assertEquals(R.string.save_or_discard_draft_message_changes, kind.message(41L))
        assertEquals(Decision.KEEP_SAVED_DRAFT, kind.decision(BUTTON_NEGATIVE, 41L))
        assertEquals(Decision.SAVE, kind.decision(BUTTON_POSITIVE, 41L))
        assertNull(kind.decision(BUTTON_NEUTRAL, 41L))
    }

    @Test
    fun newDraftOffersExplicitSaveAndDiscard() {
        val kind = Kind.SAVE_OR_DISCARD
        assertEquals(R.string.save_or_discard_draft_message_instructions_fmt, kind.message(null))
        assertEquals(Decision.DISCARD, kind.decision(BUTTON_NEGATIVE, null))
        assertEquals(Decision.SAVE, kind.decision(BUTTON_POSITIVE, null))
    }

    @Test
    fun cancellationNeverDiscardsInEitherConfirmation() {
        assertNull(Kind.CONFIRM_DISCARD.decision(BUTTON_NEGATIVE, 41L))
        assertNull(Kind.DISCARD_WITHOUT_DRAFT_FOLDER.decision(BUTTON_NEGATIVE, null))
        assertEquals(Decision.DISCARD, Kind.CONFIRM_DISCARD.decision(BUTTON_POSITIVE, 41L))
        assertEquals(Decision.DISCARD_WITH_NOTICE, Kind.DISCARD_WITHOUT_DRAFT_FOLDER.decision(BUTTON_POSITIVE, null))
    }
}
