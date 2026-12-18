package app.smallthings.email.backend

/** Wire tags are independent of persisted enum names. No user content or IDs cross JNI. */
internal object ComposerNavigation {
    const val SAVE_OR_DISCARD = 1
    const val WITHOUT_FOLDER = 2
    const val CONFIRM_DISCARD = 3
    const val DISCARD_NEW = 4
    const val FINISH = 5
    const val DEFAULT_FOLDER = 6

    init {
        MailNativeLibrary.load()
    }

    @JvmStatic
    external fun exitRoute(unsaved: Boolean, folder: Boolean, saved: Boolean, editing: Boolean, up: Boolean): Int

    @JvmStatic
    external fun draftPanelV1(sheet: Int, saved: Boolean, up: Boolean): Int

    const val BLOCKED = 0
    const val EXIT_ONLY = 1
    const val EDITABLE = 2

    @JvmStatic
    external fun access(pending: Boolean, initializing: Boolean): Int

    const val CAPTURE = -1
    @JvmStatic external fun activityOwnerV1(request: Int, camera: Int, success: Boolean): Int
    @JvmStatic external fun pickerResultV1(request: Int, attachment: Boolean, usable: Boolean): Int

    @JvmStatic external fun intentImportV1(action: Int): Int

    @JvmStatic external fun shareHeaderV1(
        hasSubject: Boolean, subjectLabel: String, subject: String, dateLabel: String, date: String,
        fromLabel: String, from: String, toLabel: String, to: String, ccLabel: String, cc: String,
    ): String

    const val SWITCH_ACCOUNT = 1
    const val PARK_ACTIVE = 2
    const val RECOVER_PREVIOUS = 4
    const val DETACH_REFERENCE = 8
    const val REPLACE_DRAFT = 16

    @JvmStatic
    external fun senderChange(same: Boolean, editing: Boolean, dirty: Boolean, active: Boolean,
                              previous: Boolean, previousMatches: Boolean): Int

    const val SENDER_EDIT = 1
    const val SIGNATURE_EDIT = 2
    const val USE_SIGNATURE = 4
    const val HTML_SIGNATURE = 8
    const val PREVIEW_SIGNATURE = 16

    @JvmStatic
    external fun senderPresentation(name: Boolean, email: Boolean, signature: Boolean, html: Boolean,
                                    enabled: Boolean, fallbackHtml: Boolean, present: Boolean): Int

    @JvmStatic
    external fun plainText(included: Boolean, quote: Boolean, recipient: Boolean): Boolean

    const val WRITE_START = 0
    const val WRITE_COMPLETE = 1
    const val WRITE_ATTACH = 2
    const val WRITE_PHASE_MASK = 7
    const val WRITE_QUEUED = 2
    const val WRITE_RETRY = 3
    const val WRITE_CLOSE = 6

    // Start supplies the close preference; Complete/Attach supply receipt presence.
    @JvmStatic
    external fun draftWriteV2(state: Int, event: Int, active: Boolean, value: Boolean, edited: Boolean): Int

    const val EDITOR_DIRTY = 1
    const val EDITOR_EDITED = 2
    const val EDITOR_SUBJECT_WARNED = 4
    const val EDITOR_CLOSE_AFTER_SAVE = 8
    const val EDITOR_NAVIGATE_UP = 16
    const val EDITOR_RESTORE = 1
    const val EDITOR_CLOSE = 2
    const val EDITOR_MARK_EDITED = 3
    const val EDITOR_DIRTY_CHANGE = 4
    const val EDITOR_START_SAVE = 5
    const val EDITOR_DRAFT_RECEIPT = 6
    const val EDITOR_CHECK_SUBJECT = 7
    const val EDITOR_EXIT_DIRECTION = 8

    @JvmStatic external fun editorProgressV1(state: Int, event: Int, value: Int): Int

    const val EMPTY = 0
    const val PRESENT = 1
    const val INSPECT_ADDRESSES = 2

    @JvmStatic
    external fun content(dirty: Boolean, body: Boolean, subject: Boolean, attachment: Boolean): Int

    @JvmStatic
    external fun autosave(
        changing: Boolean, subactivity: Boolean, building: Boolean, pending: Boolean,
        dirty: Boolean, account: Boolean, initializing: Boolean, folder: Boolean, missing: Boolean,
    ): Boolean

    // The low three bits select an editor mode; these tags describe source effects.
    const val MODE_MASK = 7
    const val ANSWERED = 8
    const val FORWARDED = 16
    const val METADATA = 32
    const val RECOVER = 64
    const val LOAD = 128

    const val SOURCE_PROCESSED = 256
    const val SOURCE_CONTINUED = 512
    const val SOURCE_PENDING = 1024
    const val SOURCE_DRAFT_PENDING = 2048
    const val SOURCE_CAN_RECOVER = 4096

    const val SOURCE_APPLY = 1
    const val SOURCE_FAIL = 2
    const val SOURCE_RETRY = 3
    const val SOURCE_CONTINUE = 4

    @JvmStatic
    external fun sourceTransitionV1(state: Int, event: Int): Int

    @JvmStatic
    external fun sourceBeginV1(
        requested: Int, external: Boolean, processed: Boolean, restoring: Boolean,
        marked: Boolean, failed: Boolean, continued: Boolean,
    ): Int

    const val SEED_SUBJECT = 1
    const val USE_PARENT = 2
    const val EXTEND_CHAIN = 4

    @JvmStatic
    external fun sourceHeaders(reply: Boolean, vacant: Boolean, subject: Boolean, parent: Boolean): Int

    const val INITIALIZE_SOURCE = 1
    const val REFRESH_QUOTE = 2
    const val REFRESH_DRAFT_ATTACHMENTS = 3
    const val REJECT_DRAFT_ATTACHMENTS = 4
    const val CLOSE_DRAFT = 5
    const val REPORT_SOURCE_FAILURE = 6
    const val RECOVER_SOURCE_FAILURE = 7

    @JvmStatic
    external fun sourceDeliveryV2(
        state: Int, editQuote: Boolean,
        loaded: Boolean, incomplete: Boolean, decoded: Boolean,
    ): Int
}

internal object ComposerFields {
    init { MailNativeLibrary.load() }

    const val OK = 0
    const val TO = 1
    const val CC = 2
    const val BCC = 3
    const val EMPTY = 4

    @JvmStatic external fun tokenRangeV1(bounds: LongArray, cursor: Int, replacementEnd: Int): Long
    @JvmStatic external fun tokenOrderV1(starts: LongArray): Int
    @JvmStatic external fun retainedField(field: Int, cc: Boolean, bcc: Boolean): Int
    @JvmStatic external fun promptV1(prompt: Int, variant: Boolean): Int
    @JvmStatic external fun buildReceiptV1(
        attached: Boolean, cancelled: Boolean, message: Boolean, error: Boolean, prompt: Boolean,
    ): Int
    @JvmStatic external fun pickedRow(current: Boolean, count: Int): Int

    @JvmStatic
    external fun subject(source: String?, forward: Boolean): String

    @JvmStatic
    external fun bcc(rows: IntArray, current: Int, tracked: Int, automatic: Boolean): Int

    @JvmStatic
    external fun protectionV2(
        provider: Int, mode: Int, key: Boolean, inline: Boolean, drafts: Boolean, reply: Boolean,
        prefer: Boolean, mutual: Boolean, available: Boolean, confirmed: Boolean, failed: Boolean, pending: Boolean,
        protectSubject: Boolean,
    ): Int

    @JvmStatic
    external fun recipients(
        sending: Boolean, reply: Boolean, needsDestination: Boolean,
        to: Array<String>, cc: Array<String>, anyBcc: Boolean,
        pendingTo: Boolean, pendingCc: Boolean, pendingBcc: Boolean,
    ): Int
}
