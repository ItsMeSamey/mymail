package app.smallthings.email.feature.mail.message.reader.impl.ui

import app.cash.turbine.test
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.internet.MimeBodyPart
import app.smallthings.email.legacy.mailstore.DefaultAttachmentViewInfoMapper
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertNotSame
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.test.runTest
import app.smallthings.email.feature.mail.message.reader.api.domain.MessageReaderAction
import app.smallthings.email.feature.mail.message.reader.api.domain.mapper.AttachmentViewInfoMapper
import app.smallthings.email.feature.mail.message.reader.api.domain.mapper.AttachmentViewInfoMapper.AttachmentMetadata
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract
import app.smallthings.email.feature.mail.message.reader.api.ui.attachment.AttachmentUiItem
import app.smallthings.email.feature.mail.message.reader.api.ui.attachment.AttachmentUri

class MessageReaderViewModelTest {

    @Test
    fun `state should start with empty attachments`() = runTest {
        // Arrange
        val testSubject = createTestSubject()

        // Act
        testSubject.state.test {
            val state = awaitItem()
            // Assert
            assertThat(state.attachments).isEmpty()
        }
    }

    @Test
    fun `event UpdateAttachments should map non-inline attachments to ui items preserving order`() = runTest {
        // Arrange
        val testSubject = createTestSubject()
        val first = fakeAttachment(uri = "uri-1", filename = "first.pdf", size = 10L, mimeType = "application/pdf")
        val second = fakeAttachment(uri = "uri-2", filename = "second.txt", size = 20L, mimeType = "text/plain")

        // Act
        testSubject.event(
            MessageReaderViewContract.Event.UpdateAttachments(
                nonInlineAttachments = listOf(first, second),
                extraNonInlineAttachments = emptyList(),
            ),
        )

        // Assert
        testSubject.state.test {
            val state = awaitItem()
            assertThat(state.attachments).containsExactly(
                expectedUiItem(uri = "uri-1", filename = "first.pdf", size = 10L, mimeType = "application/pdf"),
                expectedUiItem(uri = "uri-2", filename = "second.txt", size = 20L, mimeType = "text/plain"),
            )
        }
    }

    @Test
    fun `event UpdateAttachments should filter out inline attachments`() = runTest {
        // Arrange
        val testSubject = createTestSubject()
        val regular = fakeAttachment(uri = "uri-1", filename = "regular.pdf")
        val inline = fakeAttachment(uri = "uri-2", filename = "inline.png", inline = true)

        // Act
        testSubject.event(
            MessageReaderViewContract.Event.UpdateAttachments(
                nonInlineAttachments = listOf(regular, inline),
                extraNonInlineAttachments = emptyList(),
            ),
        )

        // Assert
        testSubject.state.test {
            val state = awaitItem()
            assertThat(state.attachments).containsExactly(
                expectedUiItem(uri = "uri-1", filename = "regular.pdf"),
            )
        }
    }

    @Test
    fun `event UpdateAttachments should not map inline attachments`() = runTest {
        // Arrange
        val mapper = FakeAttachmentViewInfoMapper()
        val testSubject = MessageReaderViewModel(attachmentViewInfoMapper = mapper)
        val regular = fakeAttachment(uri = "uri-1", filename = "regular.pdf")
        val inline = fakeAttachment(uri = "uri-2", filename = "inline.png", inline = true)

        // Act
        testSubject.event(
            MessageReaderViewContract.Event.UpdateAttachments(
                nonInlineAttachments = listOf(regular, inline),
                extraNonInlineAttachments = emptyList(),
            ),
        )

        // Assert
        assertThat(mapper.mappedFilenames).containsExactly("regular.pdf")
    }

    @Test
    fun `event UpdateAttachments with only inline attachments should result in empty state`() = runTest {
        // Arrange
        val testSubject = createTestSubject()
        val attachments = listOf(
            fakeAttachment(uri = "uri-1", filename = "inline-1.png", inline = true),
            fakeAttachment(uri = "uri-2", filename = "inline-2.png", inline = true),
        )

        // Act
        testSubject.event(
            MessageReaderViewContract.Event.UpdateAttachments(
                nonInlineAttachments = attachments,
                extraNonInlineAttachments = emptyList(),
            ),
        )

        // Assert
        testSubject.state.test {
            val state = awaitItem()
            assertThat(state.attachments).isEmpty()
        }
    }

    @Test
    fun `event UpdateAttachments with empty list should result in empty state`() = runTest {
        // Arrange
        val testSubject = createTestSubject()

        // Act
        testSubject.event(
            MessageReaderViewContract.Event.UpdateAttachments(
                nonInlineAttachments = emptyList(),
                extraNonInlineAttachments = emptyList(),
            ),
        )

        // Assert
        testSubject.state.test {
            val state = awaitItem()
            assertThat(state.attachments).isEmpty()
        }
    }

    @Test
    fun `event UpdateAttachments should replace previously set attachments`() = runTest {
        // Arrange
        val testSubject = createTestSubject()
        testSubject.event(
            MessageReaderViewContract.Event.UpdateAttachments(
                nonInlineAttachments = listOf(fakeAttachment(uri = "uri-1", filename = "old.pdf")),
                extraNonInlineAttachments = emptyList(),
            ),
        )

        // Act
        testSubject.event(
            MessageReaderViewContract.Event.UpdateAttachments(
                nonInlineAttachments = listOf(fakeAttachment(uri = "uri-2", filename = "new.pdf")),
                extraNonInlineAttachments = emptyList(),
            ),
        )

        // Assert
        testSubject.state.test {
            val state = awaitItem()
            assertThat(state.attachments).containsExactly(
                expectedUiItem(uri = "uri-2", filename = "new.pdf"),
            )
        }
    }

    @Test
    fun `state attachments should be an immutable list`() = runTest {
        // Arrange
        val testSubject = createTestSubject()

        // Act
        testSubject.event(
            MessageReaderViewContract.Event.UpdateAttachments(
                nonInlineAttachments = listOf(fakeAttachment(uri = "uri-1", filename = "file.pdf")),
                extraNonInlineAttachments = emptyList(),
            ),
        )

        // Assert
        testSubject.state.test {
            val state = awaitItem()
            assertThat(state.attachments).isInstanceOf<ImmutableList<*>>()
        }
    }

    @Test
    fun `event UpdateAttachments should update attachments`() = runTest {
        // Arrange
        val testSubject = createTestSubject()
        val attachment = fakeAttachment(uri = "uri-1", filename = "file.pdf", size = 42L, mimeType = "application/pdf")

        // Act
        testSubject.event(
            MessageReaderViewContract.Event.UpdateAttachments(
                nonInlineAttachments = listOf(attachment),
                extraNonInlineAttachments = emptyList(),
            ),
        )

        // Assert
        testSubject.state.test {
            val state = awaitItem()
            assertThat(state.attachments).containsExactly(
                expectedUiItem(uri = "uri-1", filename = "file.pdf", size = 42L, mimeType = "application/pdf"),
            )
        }
    }

    @Test
    fun `event UpdateAttachments should flag extra attachments as encrypted`() = runTest {
        // Arrange
        val testSubject = createTestSubject()
        val extra = fakeAttachment(uri = "uri-1", filename = "encrypted.pdf", size = 42L, mimeType = "application/pdf")

        // Act
        testSubject.event(
            MessageReaderViewContract.Event.UpdateAttachments(
                nonInlineAttachments = emptyList(),
                extraNonInlineAttachments = listOf(extra),
            ),
        )

        // Assert
        testSubject.state.test {
            val state = awaitItem()
            assertThat(state.attachments).containsExactly(
                expectedUiItem(
                    uri = "uri-1",
                    filename = "encrypted.pdf",
                    size = 42L,
                    mimeType = "application/pdf",
                    encrypted = true,
                ),
            )
        }
    }

    @Test
    fun `event UpdateAttachments should only flag extra attachments as encrypted preserving order`() = runTest {
        // Arrange
        val testSubject = createTestSubject()
        val regular = fakeAttachment(uri = "uri-1", filename = "regular.pdf")
        val extra = fakeAttachment(uri = "uri-2", filename = "encrypted.pdf")

        // Act
        testSubject.event(
            MessageReaderViewContract.Event.UpdateAttachments(
                nonInlineAttachments = listOf(regular),
                extraNonInlineAttachments = listOf(extra),
            ),
        )

        // Assert
        testSubject.state.test {
            val state = awaitItem()
            assertThat(state.attachments).containsExactly(
                expectedUiItem(uri = "uri-1", filename = "regular.pdf", encrypted = false),
                expectedUiItem(uri = "uri-2", filename = "encrypted.pdf", encrypted = true),
            )
        }
    }

    @Test
    fun `message reader actions should dispatch trigger and close the sheet`() = runTest {
        mapOf(
            MessageReaderAction.Reply to MessageReaderViewContract.Effect.TriggerOnReplyListener,
            MessageReaderAction.ReplyAll to MessageReaderViewContract.Effect.TriggerOnReplyAllListener,
        ).forEach { (action, effect) ->
            // Arrange
            val testSubject = createTestSubject(
                initialState = MessageReaderViewContract.State(
                    showReaderActionsBottomSheet = true,
                ),
            )

            testSubject.effect.test {
                // Act
                testSubject.event(
                    MessageReaderViewContract.Event.OnMessageReaderBottomSheetActionClick(action),
                )

                // Assert
                assertThat(awaitItem()).isEqualTo(effect)
            }
            assertThat(testSubject.state.value.showReaderActionsBottomSheet).isFalse()
        }
    }

    @Test
    fun `completed image becomes a native preview without replacing sibling identities or action state`() = runTest {
        val part = MimeBodyPart()
        val subject = imageTestSubject()
        val pending = imageMetadata(part = part, available = false)
        subject.event(MessageReaderViewContract.Event.UpdateAttachments(
            nonInlineAttachments = listOf(fakeAttachment("left", "left.pdf")),
            extraNonInlineAttachments = listOf(pending, fakeAttachment("right", "right.pdf")),
        ))
        subject.event(MessageReaderViewContract.Event.OpenMessageReaderBottomSheet())
        val before = subject.state.value
        assertEquals(AttachmentUiItem.Kind.File, before.attachments[1].kind)

        subject.event(MessageReaderViewContract.Event.RefreshAttachment(imageMetadata(part = part, available = true)))

        val after = subject.state.value
        val image = after.attachments[1]
        assertEquals(AttachmentUiItem.Kind.Image, image.kind)
        assertSame(before.attachments[0], after.attachments[0])
        assertSame(before.attachments[2], after.attachments[2])
        assertEquals(before.copy(attachments = after.attachments), after)
        assertEquals(before.attachments[1].id, image.id)
        assertEquals("content://fixture/image", image.imageSource)
        assertEquals("preview.png", image.filename)
        assertEquals("42 bytes", image.formattedSize)
        assertEquals(42L, image.size)
        assertEquals("image/png", image.mimeType)
        assertSame(part, image.part)
        assertTrue(image.downloaded)
        assertTrue(image.encrypted)
    }

    @Test
    fun `failed or incomplete download cannot change attachment availability`() = runTest {
        val part = MimeBodyPart()
        val subject = imageTestSubject()
        val pending = imageMetadata(part = part, available = false)
        subject.event(MessageReaderViewContract.Event.UpdateAttachments(listOf(pending), emptyList()))
        val before = subject.state.value

        subject.event(MessageReaderViewContract.Event.RefreshAttachment(pending))

        assertSame(before, subject.state.value)
        assertFalse(subject.state.value.attachments.single().downloaded)
        assertEquals(AttachmentUiItem.Kind.File, subject.state.value.attachments.single().kind)
    }

    @Test
    fun `completion for another URI or part cannot refresh the current attachment`() = runTest {
        val currentPart = EqualPart()
        val differentPart = EqualPart()
        assertEquals(currentPart, differentPart)
        assertNotSame(currentPart, differentPart)
        val subject = imageTestSubject()
        subject.event(MessageReaderViewContract.Event.UpdateAttachments(
            listOf(imageMetadata(part = currentPart, available = false)), emptyList(),
        ))
        val before = subject.state.value

        subject.event(MessageReaderViewContract.Event.RefreshAttachment(
            imageMetadata(part = currentPart, available = true, uri = "content://fixture/other"),
        ))
        assertSame(before, subject.state.value)
        subject.event(MessageReaderViewContract.Event.RefreshAttachment(
            imageMetadata(part = differentPart, available = true),
        ))
        assertSame(before, subject.state.value)
    }

    @Test
    fun `late completion from a replaced message with the same URI is ignored`() = runTest {
        val oldPart = MimeBodyPart()
        val currentPart = MimeBodyPart()
        val subject = imageTestSubject()
        subject.event(MessageReaderViewContract.Event.UpdateAttachments(
            listOf(imageMetadata(part = oldPart, available = false)), emptyList(),
        ))
        subject.event(MessageReaderViewContract.Event.UpdateAttachments(
            listOf(imageMetadata(part = currentPart, available = false)), emptyList(),
        ))
        val current = subject.state.value

        subject.event(MessageReaderViewContract.Event.RefreshAttachment(imageMetadata(part = oldPart, available = true)))

        assertSame(current, subject.state.value)
        assertSame(currentPart, subject.state.value.attachments.single().part)
    }

    @Test
    fun `completion after attachments are cleared does not resurrect the old message`() = runTest {
        val part = MimeBodyPart()
        val subject = imageTestSubject()
        subject.event(MessageReaderViewContract.Event.UpdateAttachments(
            listOf(imageMetadata(part = part, available = false)), emptyList(),
        ))
        subject.event(MessageReaderViewContract.Event.UpdateAttachments(emptyList(), emptyList()))
        val cleared = subject.state.value

        subject.event(MessageReaderViewContract.Event.RefreshAttachment(imageMetadata(part = part, available = true)))

        assertSame(cleared, subject.state.value)
        assertTrue(subject.state.value.attachments.isEmpty())
    }

    @Test
    fun `current-generation metadata with a nullable part can refresh its matching URI`() = runTest {
        // Admission of the actual current metadata instance belongs to the caller. The generic
        // reader API retains nullable Part support; it cannot identify null-part generations.
        val subject = imageTestSubject()
        subject.event(MessageReaderViewContract.Event.UpdateAttachments(
            listOf(imageMetadata(part = null, available = false), fakeAttachment("other", "other.pdf")),
            emptyList(),
        ))
        val sibling = subject.state.value.attachments[1]

        subject.event(MessageReaderViewContract.Event.RefreshAttachment(imageMetadata(part = null, available = true)))

        val image = subject.state.value.attachments.first()
        assertEquals(AttachmentUiItem.Kind.Image, image.kind)
        assertEquals(null, image.part)
        assertTrue(image.downloaded)
        assertFalse(image.encrypted)
        assertSame(sibling, subject.state.value.attachments[1])
    }

    @Test
    fun `duplicate URI selects the matching part without changing another attachment`() = runTest {
        val firstPart = MimeBodyPart()
        val secondPart = MimeBodyPart()
        val subject = imageTestSubject()
        subject.event(MessageReaderViewContract.Event.UpdateAttachments(
            listOf(imageMetadata(part = firstPart, available = false)),
            listOf(imageMetadata(part = secondPart, available = false)),
        ))
        val untouched = subject.state.value.attachments.first()

        subject.event(MessageReaderViewContract.Event.RefreshAttachment(imageMetadata(part = secondPart, available = true)))

        assertSame(untouched, subject.state.value.attachments.first())
        val image = subject.state.value.attachments[1]
        assertEquals(AttachmentUiItem.Kind.Image, image.kind)
        assertSame(secondPart, image.part)
        assertTrue(image.encrypted)
        assertTrue(image.downloaded)
    }

    @Test
    fun `completed non-image keeps its file presentation with available content`() = runTest {
        val part = MimeBodyPart()
        val subject = imageTestSubject()
        fun document(available: Boolean) = FakeAttachment(
            uri = "content://fixture/document", filename = "document.pdf", sizeValue = 15L,
            mimeTypeValue = "application/pdf", partValue = part, isContentAvailable = available,
        )
        subject.event(MessageReaderViewContract.Event.UpdateAttachments(listOf(document(false)), emptyList()))

        subject.event(MessageReaderViewContract.Event.RefreshAttachment(document(true)))

        val file = subject.state.value.attachments.single()
        assertEquals(AttachmentUiItem.Kind.File, file.kind)
        assertEquals(AttachmentUri("content://fixture/document"), file.id)
        assertEquals("document.pdf", file.filename)
        assertEquals("15 bytes", file.formattedSize)
        assertEquals("application/pdf", file.mimeType)
        assertSame(part, file.part)
        assertTrue(file.downloaded)
        assertFalse(file.encrypted)
    }

    @Test
    fun cardPrecedenceAndInlineSourceStayConsistentWithTheNativeImageView() {
        val mapper = DefaultAttachmentViewInfoMapper { "size" }
        fun card(uri: String, ready: Boolean, failed: Boolean) = with(mapper) {
            FakeAttachment(uri, "preview.png", isSupportedImage = true, inline = true,
                isContentAvailable = ready, isUnavailable = failed).toUiItem(encrypted = false)
        }
        val raw = card("AA==", ready = false, failed = false)
        assertEquals(AttachmentUiItem.Kind.InlineImage, raw.kind)
        assertEquals("data:image/png;base64,AA==", raw.imageSource)
        val local = card("content://fixture/image", ready = true, failed = false)
        assertEquals(AttachmentUiItem.Kind.Image, local.kind)
        val unavailable = card("content://fixture/image", ready = true, failed = true)
        assertEquals(AttachmentUiItem.Kind.Unavailable, unavailable.kind)
        assertFalse(unavailable.downloaded)
        assertEquals(null, unavailable.imageSource)
    }

    private fun imageTestSubject() = MessageReaderViewModel(
        attachmentViewInfoMapper = DefaultAttachmentViewInfoMapper { "$it bytes" },
    )

    private fun imageMetadata(
        part: Part?,
        available: Boolean,
        uri: String = "content://fixture/image",
    ) = FakeAttachment(
        uri = uri,
        filename = "preview.png",
        isSupportedImage = true,
        isContentAvailable = available,
        sizeValue = 42L,
        mimeTypeValue = "image/png",
        partValue = part,
    )

    private fun createTestSubject(
        initialState: MessageReaderViewContract.State<Part> = MessageReaderViewContract.State(),
    ): MessageReaderViewModel =
        MessageReaderViewModel(
            attachmentViewInfoMapper = FakeAttachmentViewInfoMapper(),
            initialState = initialState,
        )

    private fun fakeAttachment(
        uri: String,
        filename: String,
        size: Long = 0L,
        inline: Boolean = false,
        mimeType: String? = null,
    ): FakeAttachment = FakeAttachment(
        uri = uri,
        filename = filename,
        sizeValue = size,
        inline = inline,
        mimeTypeValue = mimeType,
    )

    private fun expectedUiItem(
        uri: String,
        filename: String,
        size: Long = 0L,
        mimeType: String? = null,
        encrypted: Boolean = false,
    ): AttachmentUiItem<Part> = AttachmentUiItem(
        id = AttachmentUri(uri),
        filename = filename,
        formattedSize = "$size bytes",
        size = size,
        mimeType = mimeType,
        part = null,
        encrypted = encrypted,
    )
}

/**
 * Fake mapper that deterministically maps every [AttachmentMetadata] to an
 * [AttachmentUiItem.Kind.File] row so the [MessageReaderViewModel] mapping behaviour can be asserted without
 * relying on the real mapping implementation. It also records which attachments were mapped, so
 * tests can verify that inline attachments are never mapped.
 */
private class FakeAttachmentViewInfoMapper : AttachmentViewInfoMapper<Part> {

    val mappedFilenames = mutableListOf<String?>()

    override fun AttachmentMetadata<Part>.toUiItem(encrypted: Boolean): AttachmentUiItem<Part> {
        mappedFilenames += filename
        return AttachmentUiItem(
            id = AttachmentUri(uri),
            filename = filename,
            formattedSize = "${getSize()} bytes",
            size = getSize(),
            mimeType = getMimeType(),
            part = getPart(),
            encrypted = encrypted,
        )
    }
}

private class FakeAttachment(
    override val uri: String,
    override val filename: String,
    override val isSupportedImage: Boolean = false,
    override val isContentAvailable: Boolean = true,
    private val sizeValue: Long = 0L,
    private val inline: Boolean = false,
    private val mimeTypeValue: String? = null,
    private val partValue: Part? = null,
    override val isUnavailable: Boolean = false,
) : AttachmentMetadata<Part> {
    override fun getSize(): Long = sizeValue
    override fun isInlineAttachment(): Boolean = inline
    override fun getMimeType(): String? = mimeTypeValue
    override fun getPart(): Part? = partValue
}

/** Equal values must still not authorize a different message-part instance. */
private class EqualPart : MimeBodyPart() {
    override fun equals(other: Any?) = other is EqualPart
    override fun hashCode() = 1
}
