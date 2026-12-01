package app.smallthings.email.feature.mcp.ui

import app.smallthings.email.android.R

internal fun McpUiCapability.labelResource(): Int = when (this) {
    McpUiCapability.READ -> R.string.mcp_read
    McpUiCapability.DRAFT_WRITE -> R.string.mcp_drafts
    McpUiCapability.MESSAGE_MODIFY -> R.string.mcp_edit
    McpUiCapability.TRASH -> R.string.mcp_trash
    McpUiCapability.PERMANENT_DELETE -> R.string.mcp_delete
    McpUiCapability.APPLICATION -> R.string.mcp_edit
    McpUiCapability.SEND -> R.string.mcp_send
}

internal fun McpUiDecision.labelResource(): Int = when (this) {
    McpUiDecision.ALLOW -> R.string.mcp_allow
    McpUiDecision.ASK -> R.string.mcp_ask
    McpUiDecision.DENY -> R.string.mcp_block
}

internal fun McpUiOperationKind.labelResource(): Int = when (this) {
    McpUiOperationKind.READ -> R.string.mcp_read
    McpUiOperationKind.EDIT_FOLDER_SETTINGS -> R.string.mcp_edit_folder_settings
    McpUiOperationKind.SYNC_ACCOUNT -> R.string.navigation_drawer_dropdown_action_sync_account
    McpUiOperationKind.CREATE_FOLDER -> R.string.mcp_create_folder
    McpUiOperationKind.CREATE_DRAFT -> R.string.mcp_create_draft
    McpUiOperationKind.UPDATE_DRAFT -> R.string.mcp_update_draft
    McpUiOperationKind.EDIT_MESSAGES -> R.string.mcp_edit
    McpUiOperationKind.MOVE -> R.string.mcp_move
    McpUiOperationKind.ARCHIVE -> R.string.mcp_archive
    McpUiOperationKind.TRASH -> R.string.mcp_trash
    McpUiOperationKind.PERMANENT_DELETE -> R.string.mcp_delete
    McpUiOperationKind.SEND -> R.string.mcp_send
}
