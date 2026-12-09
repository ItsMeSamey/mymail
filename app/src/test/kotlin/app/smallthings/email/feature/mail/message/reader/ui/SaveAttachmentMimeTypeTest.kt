package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.legacy.helper.MimeTypeUtil.getAttachmentType
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.test.Test
import app.smallthings.email.core.android.testing.RobolectricTest

class SaveAttachmentMimeTypeTest : RobolectricTest() {
    @Test
    fun `non-default MIME type should be kept`() {
        val result = getAttachmentType("document.pdf", "application/pdf")

        assertThat(result).isEqualTo("application/pdf")
    }

    @Test
    fun `non-default MIME type should be kept even if it does not match the file extension`() {
        val result = getAttachmentType("image.png", "application/pdf")

        assertThat(result).isEqualTo("application/pdf")
    }

    @Test
    fun `default MIME type should be replaced with MIME type inferred from file extension`() {
        val result = getAttachmentType("receipt.pdf", "application/octet-stream")

        assertThat(result).isEqualTo("application/pdf")
    }

    @Test
    fun `default MIME type should be matched case-insensitively`() {
        val result = getAttachmentType("Receipt.PDF", "Application/Octet-Stream")

        assertThat(result).isEqualTo("application/pdf")
    }

    @Test
    fun `default MIME type should be kept for unknown file extension`() {
        val result = getAttachmentType("data.unknownext", "application/octet-stream")

        assertThat(result).isEqualTo("application/octet-stream")
    }

    @Test
    fun `default MIME type should be kept for file name without extension`() {
        val result = getAttachmentType("README", "application/octet-stream")

        assertThat(result).isEqualTo("application/octet-stream")
    }

    @Test
    fun `default MIME type should be kept when display name is missing`() {
        val result = getAttachmentType(null, "application/octet-stream")

        assertThat(result).isEqualTo("application/octet-stream")
    }

    @Test
    fun `absent declared image type stays unknown even with a recognized extension`() {
        assertThat(getAttachmentType("image.png", null)).isEqualTo(null)
    }
}
