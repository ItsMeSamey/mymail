package app.smallthings.email.feature.mail.message

import assertk.Assert
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.test.Test
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.serialization.json.Json

@OptIn(ExperimentalUuidApi::class)
class AttachmentIdFactoryTest {

    @Test
    fun `given existing UUID when of is called then returns compatible AttachmentId`() {
        // Arrange
        val raw = "123e4567-e89b-42d3-a456-426655440000"

        // Act
        val attachmentId = AttachmentIdFactory.of(raw)

        // Assert
        assertThat(attachmentId.value).isEqualTo(Uuid.parse(raw))
    }

    @Test
    fun `given create is called then returns UUIDv7 AttachmentId`() {
        // Arrange + Act
        val attachmentId = AttachmentIdFactory.create()

        // Assert
        assertThat(attachmentId.value).isUuidV7()
    }

    private fun Assert<Uuid>.isUuidV7() = given { actual ->
        actual.toLongs { mostSignificantBits, leastSignificantBits ->
            assertThat((mostSignificantBits ushr 12) and 0x0F).isEqualTo(7L)
            assertThat(leastSignificantBits ushr 62).isEqualTo(2L)
        }
    }
}

class AttachmentIdTest {

    private val rawUuid = "123e4567-e89b-42d3-a456-426655440000"
    private val json = Json

    @Test
    fun `should serialize AttachmentId to JSON string`() {
        val attachmentId = AttachmentIdFactory.of(rawUuid)

        val serialized = json.encodeToString(AttachmentId.serializer(), attachmentId)

        assertThat(serialized).isEqualTo("\"$rawUuid\"")
    }

    @Test
    fun `should deserialize AttachmentId from JSON string`() {
        val expectedAttachmentId = AttachmentIdFactory.of(rawUuid)

        val deserialized = json.decodeFromString(AttachmentId.serializer(), "\"$rawUuid\"")

        assertThat(deserialized).isEqualTo(expectedAttachmentId)
    }
}

@OptIn(ExperimentalUuidApi::class)
class MessageIdFactoryTest {

    @Test
    fun `given existing UUID when of is called then returns compatible MessageId`() {
        // Arrange
        val raw = "123e4567-e89b-42d3-a456-426655440000"

        // Act
        val messageId = MessageIdFactory.of(raw)

        // Assert
        assertThat(messageId.value).isEqualTo(Uuid.parse(raw))
    }

    @Test
    fun `given create is called then returns UUIDv7 MessageId`() {
        // Arrange + Act
        val messageId = MessageIdFactory.create()

        // Assert
        assertThat(messageId.value).isUuidV7()
    }

    private fun Assert<Uuid>.isUuidV7() = given { actual ->
        actual.toLongs { mostSignificantBits, leastSignificantBits ->
            assertThat((mostSignificantBits ushr 12) and 0x0F).isEqualTo(7L)
            assertThat(leastSignificantBits ushr 62).isEqualTo(2L)
        }
    }
}

class MessageIdTest {

    private val rawUuid = "123e4567-e89b-42d3-a456-426655440000"
    private val json = Json

    @Test
    fun `should serialize MessageId to JSON string`() {
        val messageId = MessageIdFactory.of(rawUuid)

        val serialized = json.encodeToString(MessageId.serializer(), messageId)

        assertThat(serialized).isEqualTo("\"$rawUuid\"")
    }

    @Test
    fun `should deserialize MessageId from JSON string`() {
        val expectedMessageId = MessageIdFactory.of(rawUuid)

        val deserialized = json.decodeFromString(MessageId.serializer(), "\"$rawUuid\"")

        assertThat(deserialized).isEqualTo(expectedMessageId)
    }
}

@OptIn(ExperimentalUuidApi::class)
class ThreadIdFactoryTest {

    @Test
    fun `given existing UUID when of is called then returns compatible ThreadId`() {
        // Arrange
        val raw = "123e4567-e89b-42d3-a456-426655440000"

        // Act
        val threadId = ThreadIdFactory.of(raw)

        // Assert
        assertThat(threadId.value).isEqualTo(Uuid.parse(raw))
    }

    @Test
    fun `given create is called then returns UUIDv7 ThreadId`() {
        // Arrange + Act
        val threadId = ThreadIdFactory.create()

        // Assert
        assertThat(threadId.value).isUuidV7()
    }

    private fun Assert<Uuid>.isUuidV7() = given { actual ->
        actual.toLongs { mostSignificantBits, leastSignificantBits ->
            assertThat((mostSignificantBits ushr 12) and 0x0F).isEqualTo(7L)
            assertThat(leastSignificantBits ushr 62).isEqualTo(2L)
        }
    }
}

class ThreadIdTest {

    private val rawUuid = "123e4567-e89b-42d3-a456-426655440000"
    private val json = Json

    @Test
    fun `should serialize ThreadId to JSON string`() {
        val threadId = ThreadIdFactory.of(rawUuid)

        val serialized = json.encodeToString(ThreadId.serializer(), threadId)

        assertThat(serialized).isEqualTo("\"$rawUuid\"")
    }

    @Test
    fun `should deserialize ThreadId from JSON string`() {
        val expectedThreadId = ThreadIdFactory.of(rawUuid)

        val deserialized = json.decodeFromString(ThreadId.serializer(), "\"$rawUuid\"")

        assertThat(deserialized).isEqualTo(expectedThreadId)
    }
}
