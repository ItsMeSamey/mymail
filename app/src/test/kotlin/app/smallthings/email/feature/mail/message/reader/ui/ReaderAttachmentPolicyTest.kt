package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.feature.mail.message.reader.api.ui.attachment.AttachmentUiItem.Kind
import app.smallthings.email.feature.mail.message.reader.ui.NativeMessageCapability
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderAttachmentPolicyTest : RobolectricTest() {
    @Test
    fun everyCardSourceAndSheetCombination() {
        for (index in 0..15) {
            val unavailable = index and 1 != 0
            val image = index and 2 != 0
            val downloaded = index and 4 != 0
            val inline = index and 8 != 0
            val source = NativeMessageCapability.card(unavailable, image, downloaded, inline)
            val kind = when {
                unavailable -> Kind.Unavailable
                image && downloaded -> Kind.Image
                image && inline -> Kind.InlineImage
                inline -> Kind.InlineFile
                else -> Kind.File
            }
            assertEquals(kind, Kind.entries[source])

            val hasUri = image
            val locked = downloaded
            val sheet = NativeMessageCapability.sheetRow(unavailable, hasUri, locked, inline)
            assertEquals(!unavailable && hasUri, sheet.canAct)
            assertEquals(!unavailable && hasUri && locked, sheet.unlock)
            assertEquals(!unavailable && hasUri && !locked && !inline, sheet.directory)
            val card = NativeMessageCapability.cardRow(unavailable, locked)
            assertEquals(!unavailable, card.canAct)
            assertEquals(!unavailable && locked, card.unlock)
            assertEquals(false, card.directory)
        }
    }

    @Test
    fun rawExportDoesNotWaitForMetadataAndBulkNeverAcquiresANewSelection() {
        for (index in 0..7) {
            val failed = index and 1 != 0
            val manifest = index and 2 != 0
            val ready = index and 4 != 0
            fun resolve(kind: Int) = NativeMessageCapability.picker(kind, failed, manifest, ready)
            assertEquals(2, resolve(0))
            assertEquals(if (failed) 0 else if (!ready) 1 else 3, resolve(1))
            assertEquals(if (failed || !manifest) 0 else if (!ready) 1 else 4, resolve(2))
        }
    }
}
