package app.smallthings.email.legacy.ui.messageview

interface MessageHeaderClickListener {
    fun onParticipantsContainerClick()
    fun onMenuItemClick(itemId: Int)
    fun onViewAllAttachmentsClick()
}
