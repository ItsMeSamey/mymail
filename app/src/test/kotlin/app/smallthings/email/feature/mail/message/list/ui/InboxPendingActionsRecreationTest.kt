package app.smallthings.email.legacy.ui.messagelist

import android.os.Bundle
import android.os.Parcel
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.account.AccountIdFactory
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class InboxPendingActionsRecreationTest {
    private val row = MessageReference(AccountIdFactory.create(), 1L shl 45, "opaque-uid")
    private val ids = longArrayOf(1L shl 50)
    private val epochs = longArrayOf(7L)
    private val kind = InboxPendingActions.Kind.DELETE
    private val confirm = InboxPendingActions.Channel.Positive

    @Test
    fun restoredConfirmationConsumesOnlyMatchingRequestWithOriginalRowAndEpoch() {
        val prior = InboxPendingActions()
        val targets = InboxPendingActions.Targets(listOf(row), true, InboxPendingActions.DeleteRows(ids, epochs))
        val old = prior.issue(kind, targets)
        val current = prior.issue(kind, targets)
        val restored = InboxPendingActions().also { it.restore(parcelCopy(Bundle().also(prior::save))) }

        assertNull(restored.consume(kind, old, confirm))
        val result = checkNotNull(restored.consume(kind, current, confirm))
        assertEquals(InboxPendingActions.Outcome.Delete, result.outcome)
        val admitted = result.request.targets
        assertEquals(listOf(row), admitted.messages)
        assertEquals(true, admitted.threaded)
        assertContentEquals(ids, admitted.deleteRows?.ids)
        assertContentEquals(epochs, admitted.deleteRows?.epochs)
        assertNull(restored.consume(kind, current, confirm))
    }

    @Test
    fun tokenlessLegacyDeleteCannotBeRestoredButExplicitOldPickerCanBeCanceled() {
        val targets = Bundle().apply {
            putStringArray("activeMessages", arrayOf(row.toIdentityString()))
            putLongArray("deleteRowIds", ids)
            putLongArray("deleteUidValidities", epochs)
        }
        val restored = InboxPendingActions()
        restored.restore(parcelCopy(targets))
        assertNull(restored.currentRequest())

        targets.putString("activeFolderOperation", "MOVE")
        targets.putString("activeFolderRequestId", "original-picker")
        restored.restore(parcelCopy(targets))
        assertNull(restored.consume(kind, "original-picker", confirm))
        val move = InboxPendingActions.Kind.MOVE
        val picker = InboxPendingActions.Channel.Picker
        assertEquals(InboxPendingActions.Outcome.Consume, restored.consume(move, "original-picker", picker)?.outcome)
        assertNull(restored.consume(move, "original-picker", picker, 5L))
    }

    private fun parcelCopy(bundle: Bundle): Bundle {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeBundle(bundle)
            parcel.setDataPosition(0)
            checkNotNull(parcel.readBundle(javaClass.classLoader))
        } finally {
            parcel.recycle()
        }
    }
}
