package app.smallthings.email.visual

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.os.Process
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.contacts.ContactLetterBitmapCreator
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.view.RecipientSelectView
import com.tokenautocomplete.ViewSpan
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class ComposeRecipientRecoveryTest {
    @Test
    fun focusesAndRevealsInvalidRecipientThenAcceptsCorrection() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualFixtureScope") == "isolated-demo-compose-recovery")
        check(args.getString("visualFixture") == "compose-recipient-recovery")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
        val context = instrumentation.targetContext
        requireOfflineRecoveryFixture(context)
        VisualFixtureAdapter.assertEmptyFixture(context)
        val session = HomeOverviewVisualFixtures.seed(context)
        val pm = context.packageManager
        val component = ComponentName(context, MessageCompose::class.java)
        val previous = pm.getComponentEnabledSetting(component)
        val koin = GlobalContext.get()
        val general = koin.get<GeneralSettingsManager>()
        val confirmDiscard = general.getConfig().interaction.isConfirmDiscardMessage
        try {
            val info = pm.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
            check(!info.exported && info.applicationInfo.uid == Process.myUid())
            pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            general.update { it.copy(interaction = it.interaction.copy(isConfirmDiscardMessage = true)) }
            val store = koin.get<LocalStoreProvider>().getInstance(session.accountId)
            val drafts = store.getFolder("drafts").also { it.open() }
            val outboxId = koin.get<OutboxFolderManager>().getOutboxFolderIdSync(session.accountId)
            val outbox = store.getFolder(outboxId).also { it.open() }
            check(drafts.messages.isEmpty() && outbox.messages.isEmpty())

            IsolatedVisualDisplay.runIfRequested {
                val owner = IsolatedVisualDisplay.startActivity(
                    Intent(context, MessageCompose::class.java)
                        .setAction(MessageCompose.ACTION_COMPOSE)
                        .putExtra(MessageCompose.EXTRA_ACCOUNT, session.accountId.toString()),
                ) as MessageCompose
                val capture = WindowCapture(instrumentation, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                try {
                    val root = owner.window.decorView
                    val to = owner.findViewById<RecipientSelectView>(R.id.to)
                    val subject = owner.findViewById<EditText>(R.id.subject)
                    val body = owner.findViewById<EditText>(R.id.message_content)
                    errorRecoveryWait("owned composer and labeled To editor") {
                        capture.onMain { root.hasWindowFocus() && errorRecoveryVisible(to) }
                    }

                    capture.onMain {
                        root.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                        errorRecoveryTap(owner, to)
                        to.isCursorVisible = false
                        withRecoveryEditor(owner, to) { input, editor ->
                            check(editor.imeOptions and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_NEXT)
                            check(input.commitText(INVALID, 1))
                        }
                        check(to.hasUncompletedText() && to.addresses.isEmpty())
                        errorRecoveryTap(owner, subject)
                        subject.isCursorVisible = false
                        withRecoveryEditor(owner, subject) { input, editor ->
                            check(editor.imeOptions and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_NEXT)
                            check(input.commitText(SUBJECT, 1))
                            check(input.performEditorAction(EditorInfo.IME_ACTION_NEXT))
                        }
                    }
                    errorRecoveryWait("Subject Next moved focus to Body") { capture.onMain { body.hasFocus() } }
                    capture.onMain {
                        body.isCursorVisible = false
                        withRecoveryEditor(owner, body) { input, _ -> check(input.commitText(BODY, 1)) }
                        check(to.hasUncompletedText() && to.addresses.isEmpty())
                        errorRecoveryTap(owner, owner.findViewById(R.id.send))
                    }

                    val detail = owner.getString(R.string.compose_error_incomplete_recipient)
                    fun inlineErrorIsFullyVisible(): Boolean {
                        val label = errorRecoveryLabel(root, detail) ?: return false
                        val bounds = Rect()
                        return label.paddingBottom > 0 && label.getLocalVisibleRect(bounds) && bounds.height() == label.height
                    }
                    fun assertFocusedError(field: RecipientSelectView, description: String) {
                        val focused = field.hasFocus()
                        val visible = errorRecoveryVisible(field)
                        val inlineVisible = inlineErrorIsFullyVisible()
                        check(focused && visible && inlineVisible) {
                            "$description (editorFocused=$focused, editorVisible=$visible, inlineVisible=$inlineVisible, " +
                                "subjectFocused=${subject.hasFocus()}, bodyFocused=${body.hasFocus()})"
                        }
                        val node = field.createAccessibilityNodeInfo()
                        check(node.isFocused && node.isContentInvalid && node.error?.toString() == detail)
                    }
                    fun awaitVisibleError(field: RecipientSelectView, description: String) {
                        errorRecoveryWait(description) {
                            capture.onMain { field.hasFocus() && errorRecoveryVisible(field) && inlineErrorIsFullyVisible() }
                        }
                        capture.onMain { assertFocusedError(field, description) }
                    }
                    awaitVisibleError(to, "focused visible To validation")
                    capture.onMain {
                        val insets = ViewCompat.getRootWindowInsets(root)
                        instrumentation.sendStatus(0, Bundle().apply {
                            putString("composeRecoveryInput", "editor-next,focused-inline-error,accessible-invalid")
                            putBoolean("composeRecoveryImeVisible", insets?.isVisible(WindowInsetsCompat.Type.ime()) == true)
                            putInt("composeRecoveryImeBottom", insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0)
                        })
                    }
                    capture.captureActivity(owner, "compose-invalid-recipient")
                    check(drafts.messages.isEmpty() && outbox.messages.isEmpty())

                    capture.onMain {
                        withRecoveryEditor(owner, to) { input, _ ->
                            check(input.setSelection(0, to.length()))
                            check(input.commitText(VALID, 1))
                        }
                        errorRecoveryTap(owner, subject)
                        check(subject.text.toString() == SUBJECT && body.text.toString() == BODY)
                    }
                    errorRecoveryWait("valid token and retired inline error") {
                        capture.onMain {
                            to.addresses.singleOrNull()?.address == VALID && !to.hasUncompletedText() &&
                                to.error == null && errorRecoveryLabel(root, detail) == null
                        }
                    }
                    val corrected = capture.captureActivity(owner, "compose-recipient-corrected")
                    val (editorBounds, avatarColor, avatarDiameter) = capture.onMain {
                        check(to.isHardwareAccelerated)
                        val text = to.editableText
                        val span = text.getSpans(0, text.length, ViewSpan::class.java).single()
                        val metrics = Paint.FontMetricsInt()
                        span.getSize(to.paint, text, text.getSpanStart(span), text.getSpanEnd(span), metrics)
                        val location = IntArray(2).also(to::getLocationInWindow)
                        val origin = IntArray(2).also(root::getLocationInWindow)
                        val bounds = Rect().also { check(to.getLocalVisibleRect(it)) }
                        bounds.offset(location[0] - origin[0] - to.scrollX, location[1] - origin[1] - to.scrollY)
                        val color = koin.get<ContactLetterBitmapCreator>().calcUnknownContactColor(to.addresses.single())
                        Triple(bounds, color, metrics.descent - metrics.ascent)
                    }
                    assertRoundedRecipientAvatar(corrected, editorBounds, avatarColor, avatarDiameter)
                    check(drafts.messages.isEmpty() && outbox.messages.isEmpty())

                    val replyTo = owner.findViewById<RecipientSelectView>(R.id.reply_to)
                    capture.onMain {
                        check(!replyTo.isShown)
                        errorRecoveryTap(owner, owner.findViewById(R.id.reply_to_expander))
                    }
                    errorRecoveryWait("expanded and focused Reply-To") {
                        capture.onMain { replyTo.hasFocus() && errorRecoveryVisible(replyTo) }
                    }
                    capture.onMain {
                        replyTo.isCursorVisible = false
                        // Below the completion threshold, so both attempts report the same error.
                        withRecoveryEditor(owner, replyTo) { input, _ -> check(input.commitText("x", 1)) }
                        check(replyTo.hasUncompletedText() && !replyTo.enoughToFilter())
                        errorRecoveryTap(owner, subject)
                        errorRecoveryTap(owner, owner.findViewById(R.id.send))
                    }
                    awaitVisibleError(replyTo, "focused visible Reply-To validation")
                    capture.onMain {
                        // Move focus through a different editor so the previous Subject tap cannot select a word.
                        errorRecoveryTap(owner, body)
                        check(body.hasFocus() && replyTo.hasUncompletedText() && replyTo.error?.toString() == detail)
                        check(subject.selectionStart == subject.selectionEnd && body.selectionStart == body.selectionEnd)
                        errorRecoveryTap(owner, owner.findViewById(R.id.send))
                    }
                    awaitVisibleError(replyTo, "repeated Reply-To error revealed again")
                    capture.captureActivity(owner, "compose-reply-to-repeated-error")
                    capture.onMain {
                        assertFocusedError(replyTo, "Repeated Reply-To validation lost its editor or inline error after capture")
                        withRecoveryEditor(owner, replyTo) { input, _ ->
                            check(input.setSelection(0, replyTo.length()))
                            check(input.commitText(REPLY_TO, 1))
                        }
                        errorRecoveryTap(owner, subject)
                        check(subject.text.toString() == SUBJECT && body.text.toString() == BODY)
                    }
                    errorRecoveryWait("corrected Reply-To with To token and authored fields preserved") {
                        capture.onMain {
                            replyTo.addresses.singleOrNull()?.address == REPLY_TO && replyTo.error == null &&
                                to.addresses.singleOrNull()?.address == VALID && errorRecoveryLabel(root, detail) == null
                        }
                    }
                    check(drafts.messages.isEmpty() && outbox.messages.isEmpty())
                } finally {
                    closeSyntheticComposer(owner, capture, session)
                }
            }
            check(drafts.messages.isEmpty() && outbox.messages.isEmpty())
        } finally {
            try {
                general.update { it.copy(interaction = it.interaction.copy(isConfirmDiscardMessage = confirmDiscard)) }
            } finally {
                try { session.close() } finally {
                    pm.setComponentEnabledSetting(component, previous, PackageManager.DONT_KILL_APP)
                }
            }
        }
    }

    private fun assertRoundedRecipientAvatar(
        screenshot: File,
        editorBounds: Rect,
        avatarColor: Int,
        avatarDiameter: Int,
    ) {
        val bitmap = checkNotNull(BitmapFactory.decodeFile(screenshot.path))
        try {
            check(!editorBounds.isEmpty && Rect(0, 0, bitmap.width, bitmap.height).contains(editorBounds))
            fun isAvatarPixel(x: Int, y: Int): Boolean {
                val pixel = bitmap.getPixel(x, y)
                return abs(Color.red(pixel) - Color.red(avatarColor)) <= 6 &&
                    abs(Color.green(pixel) - Color.green(avatarColor)) <= 6 &&
                    abs(Color.blue(pixel) - Color.blue(avatarColor)) <= 6
            }

            // The synthetic address has a solid-color letter tile. Its extrema locate the avatar
            // with either a square or circular mask in the real compositor's captured frame.
            val avatarBounds = Rect()
            for (y in editorBounds.top until editorBounds.bottom) {
                for (x in editorBounds.left until editorBounds.right) {
                    if (isAvatarPixel(x, y)) avatarBounds.union(x, y, x + 1, y + 1)
                }
            }
            check(
                avatarDiameter >= 16 && abs(avatarBounds.width() - avatarDiameter) <= 2 &&
                    abs(avatarBounds.height() - avatarDiameter) <= 2,
            ) {
                "Expected a ${avatarDiameter}px recipient letter tile, found $avatarBounds"
            }
            val inset = avatarDiameter / 8
            val left = avatarBounds.left + inset
            val right = avatarBounds.right - 1 - inset
            val top = avatarBounds.top + inset
            val bottom = avatarBounds.bottom - 1 - inset
            check(isAvatarPixel(left, avatarBounds.centerY())) { "Recipient avatar lost its solid fill" }
            check(
                !isAvatarPixel(left, top) && !isAvatarPixel(left, bottom) &&
                    !isAvatarPixel(right, top) && !isAvatarPixel(right, bottom),
            ) { "Recipient avatar filled its outer corners on the hardware canvas" }
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val INVALID = "not-an-address"
        const val VALID = "correction@example.invalid"
        const val REPLY_TO = "reply-to@example.invalid"
        const val SUBJECT = "Synthetic validation recovery"
        const val BODY = "Keep the authored body during recipient correction."
    }
}
