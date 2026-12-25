package app.smallthings.email.feature.mcp.ui

import android.os.Handler
import android.os.Looper
import android.text.BidiFormatter
import android.text.format.Formatter
import android.view.View
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.MailParagraph

/** The controls belong to this immutable operation, never to whichever request opens next. */
internal class McpOperationReviewSheet(
    anchor: View,
    initialReview: McpUiOperationReview,
    private val vm: McpUiViewModel,
) : AutoCloseable {
    private val owned = initialReview
    private var displayed = initialReview
    private var closed = false
    private var currentSnapshot = vm.snapshots.value
    private var currentState = vm.state.value
    private val handler = Handler(Looper.getMainLooper())
    private val expiry = Runnable { updateAdmission() }
    private val sheet = McpNativeSheet(anchor, anchor.context.getString(initialReview.request.kind.actionLabel())) {
        // Destroy/recreation uses close(), which deliberately does not alter the retained route.
        if (!closed && sameOwner(vm.state.value.review) && owned.request.id !in vm.state.value.busy) {
            vm.closeReview()
        }
    }
    private val context = sheet.context
    private val identity = sheet.paragraph(sheet.body, MailParagraphRole.LABEL_LARGE)
    private val from = sheet.paragraph(sheet.body)
    private val to = sheet.paragraph(sheet.body)
    private val cc = sheet.paragraph(sheet.body)
    private val bcc = sheet.paragraph(sheet.body)
    private val subject = sheet.paragraph(sheet.body)
    private val targetsTitle = sheet.paragraph(sheet.body, MailParagraphRole.TITLE_SMALL)
    private val targets = sheet.paragraph(sheet.body)
    private val targetsPager = sheet.row().also(sheet.body::addView)
    private var targetPage = 0
    private val targetsPrevious = sheet.button(targetsPager, context.getString(R.string.mcp_previous)) {
        if (targetPage > 0) { targetPage--; bindTargets() }
    }
    private val targetsNext = sheet.button(targetsPager, context.getString(R.string.mcp_next)) {
        if ((targetPage + 1) * PAGE_SIZE < displayed.targetDescriptions.size) { targetPage++; bindTargets() }
    }
    private val bodyTitle = sheet.paragraph(sheet.body, MailParagraphRole.TITLE_SMALL)
    private val body = sheet.paragraph(sheet.body)
    private val bodyPager = sheet.row().also(sheet.body::addView)
    private val bodyPrevious = sheet.button(bodyPager, context.getString(R.string.mcp_previous)) {
        if (sameOwner(vm.state.value.review) && owned.request.id !in vm.state.value.busy) displayed.body?.previousCursor?.let(vm::pageBody)
    }
    private val bodyNext = sheet.button(bodyPager, context.getString(R.string.mcp_next)) {
        if (sameOwner(vm.state.value.review) && owned.request.id !in vm.state.value.busy) displayed.body?.nextCursor?.let(vm::pageBody)
    }
    private val attachmentsTitle = sheet.paragraph(sheet.body, MailParagraphRole.TITLE_SMALL)
    private val attachments = sheet.paragraph(sheet.body)
    private val attachmentsPager = sheet.row().also(sheet.body::addView)
    private var attachmentPage = 0
    private val attachmentsPrevious = sheet.button(attachmentsPager, context.getString(R.string.mcp_previous)) {
        if (attachmentPage > 0) { attachmentPage--; bindAttachments() }
    }
    private val attachmentsNext = sheet.button(attachmentsPager, context.getString(R.string.mcp_next)) {
        if ((attachmentPage + 1) * PAGE_SIZE < displayed.attachments.size) { attachmentPage++; bindAttachments() }
    }
    private val status = sheet.paragraph(sheet.body)
    private val deny = sheet.button(sheet.actions, context.getString(R.string.mcp_deny)) {
        if (sameOwner(vm.state.value.review) && owned.request.id !in vm.state.value.busy) {
            vm.denyReview(owned.request.id, owned.request.revision)
        }
    }
    private val approve = sheet.button(sheet.actions, context.getString(owned.request.kind.actionLabel()), filled = true) {
        if (canApprove(vm.snapshots.value, vm.state.value)) {
            vm.approveReview(owned.request.id, owned.request.revision, owned.fingerprint)
        } else updateAdmission()
    }

    init {
        sheet.setDismissalAdmission { owned.request.id !in vm.state.value.busy }
        bind(currentSnapshot, currentState)
        sheet.show()
        handler.postDelayed(expiry, (owned.request.expiresAtMillis - System.currentTimeMillis()).coerceAtLeast(0))
    }

    fun bind(snapshot: McpUiSnapshot, state: McpUiViewState) {
        if (closed) return
        currentSnapshot = snapshot
        currentState = state
        // Only the body page may change for this captured request. Parent replaces owners otherwise.
        if (sameOwner(state.review)) displayed = owned.copy(body = state.review?.body)
        sheet.rebindAppearance()
        identity.setPlainText(context.getString(R.string.mcp_review_identity,
            isolated(owned.request.connectionName), isolated(owned.request.accountName)))
        field(from, R.string.mcp_from, owned.from)
        field(to, R.string.mcp_to, owned.to)
        field(cc, R.string.mcp_cc, owned.cc)
        field(bcc, R.string.mcp_bcc, owned.bcc)
        field(subject, R.string.mcp_subject, listOfNotNull(owned.subject))
        bindTargets()
        val page = displayed.body
        bodyTitle.visibility = if (page == null) View.GONE else View.VISIBLE
        body.visibility = bodyTitle.visibility
        bodyTitle.setPlainText(context.getString(R.string.mcp_message))
        // Content is a bounded plain-text page from the immutable snapshot. No HTML, spans or links.
        body.setPlainText(page?.text.orEmpty())
        bodyPager.visibility = if (page?.previousCursor != null || page?.nextCursor != null) View.VISIBLE else View.GONE
        bodyPrevious.bind(enabled = page?.previousCursor != null && !state.bodyLoading && owned.request.id !in state.busy)
        bodyNext.bind(enabled = page?.nextCursor != null && !state.bodyLoading && owned.request.id !in state.busy)
        bindAttachments()
        updateAdmission()
    }

    private fun sameOwner(review: McpUiOperationReview?): Boolean = review != null &&
        review.request.id == owned.request.id && review.request.revision == owned.request.revision &&
        review.fingerprint == owned.fingerprint

    private fun canApprove(snapshot: McpUiSnapshot, state: McpUiViewState): Boolean =
        !closed && snapshot.available && snapshot.enabled && sameOwner(state.review) &&
            owned.request.id !in state.busy && !state.bodyLoading &&
            owned.request.expiresAtMillis > System.currentTimeMillis() &&
            snapshot.operationRequests.any { it.id == owned.request.id && it.revision == owned.request.revision }

    private fun updateAdmission() {
        if (closed) return
        val allowed = canApprove(currentSnapshot, currentState)
        val busy = owned.request.id in currentState.busy
        approve.bind(enabled = allowed)
        deny.bind(enabled = !busy && sameOwner(currentState.review))
        status.visibility = if (!allowed) View.VISIBLE else View.GONE
        status.setPlainText(context.getString(when {
            busy || currentState.bodyLoading -> R.string.mcp_loading
            owned.request.expiresAtMillis <= System.currentTimeMillis() -> R.string.mcp_request_expired
            !currentSnapshot.available -> R.string.mcp_unavailable
            else -> R.string.mcp_stale
        }))
        sheet.refreshDismissalAdmission()
    }

    private fun field(view: MailParagraph, label: Int, values: List<String>) {
        view.visibility = if (values.isEmpty()) View.GONE else View.VISIBLE
        view.setPlainText(context.getString(R.string.mcp_review_field, context.getString(label), values.joinToString("\n", transform = ::isolated)))
    }
    private fun bindTargets() {
        val values = displayed.targetDescriptions
        targetsTitle.visibility = if (values.isEmpty()) View.GONE else View.VISIBLE
        targets.visibility = targetsTitle.visibility
        targetsTitle.setPlainText(pageTitle(R.string.mcp_targets, targetPage, values.size))
        targets.setPlainText(values.drop(targetPage * PAGE_SIZE).take(PAGE_SIZE).joinToString("\n", transform = ::isolated))
        targetsPager.visibility = if (values.size > PAGE_SIZE) View.VISIBLE else View.GONE
        targetsPrevious.bind(enabled = targetPage > 0)
        targetsNext.bind(enabled = (targetPage + 1) * PAGE_SIZE < values.size)
    }
    private fun bindAttachments() {
        val values = displayed.attachments
        attachmentsTitle.visibility = if (values.isEmpty()) View.GONE else View.VISIBLE
        attachments.visibility = attachmentsTitle.visibility
        attachmentsTitle.setPlainText(pageTitle(R.string.mcp_attachments, attachmentPage, values.size))
        attachments.setPlainText(values.drop(attachmentPage * PAGE_SIZE).take(PAGE_SIZE).joinToString("\n") {
            context.getString(R.string.mcp_attachment_size, isolated(it.name), Formatter.formatFileSize(context, it.sizeBytes))
        })
        attachmentsPager.visibility = if (values.size > PAGE_SIZE) View.VISIBLE else View.GONE
        attachmentsPrevious.bind(enabled = attachmentPage > 0)
        attachmentsNext.bind(enabled = (attachmentPage + 1) * PAGE_SIZE < values.size)
    }
    private fun pageTitle(label: Int, page: Int, count: Int): String = if (count <= PAGE_SIZE) {
        context.getString(R.string.mcp_items_count, context.getString(label), count)
    } else context.getString(R.string.mcp_items_page, context.getString(label), page * PAGE_SIZE + 1,
        minOf(count, (page + 1) * PAGE_SIZE), count)

    override fun close() {
        if (closed) return
        closed = true
        handler.removeCallbacks(expiry)
        sheet.close()
    }
    companion object { private const val PAGE_SIZE = 20 }
}

private fun isolated(text: String): String = BidiFormatter.getInstance().unicodeWrap(text)

internal fun McpUiOperationKind.actionLabel(): Int = when (this) {
    McpUiOperationKind.READ -> R.string.mcp_read_once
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
    McpUiOperationKind.SEND -> R.string.mcp_approve_send
}
