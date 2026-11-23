package app.smallthings.email.compat.backend.demo

import app.smallthings.email.compat.backend.demo.DemoHelper.createNewServerId
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

internal class CommandSendMessage(
    private val backendStorage: BackendStorage,
    private val demoStore: DemoStore,
) {

    suspend fun sendMessage(message: Message) {
        val inboxServerId = demoStore.getInboxFolderId()
        val backendFolder = backendStorage.getFolder(inboxServerId)

        val newMessage = message.copy(uid = createNewServerId())
        backendFolder.saveMessage(newMessage, MessageDownloadState.FULL)
    }

    private fun Message.copy(uid: String): MimeMessage {
        val outputStream = ByteArrayOutputStream()
        writeTo(outputStream)
        val inputStream = ByteArrayInputStream(outputStream.toByteArray())
        return MimeMessage.parseMimeMessage(inputStream, false).apply {
            this.uid = uid
        }
    }
}
