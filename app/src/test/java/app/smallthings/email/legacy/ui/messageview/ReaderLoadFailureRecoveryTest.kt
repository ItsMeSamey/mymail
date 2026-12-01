package app.smallthings.email.legacy.ui.messageview

import android.view.LayoutInflater
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.android.testing.shadows.WeightAwareTypefaceShadow
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.descendants
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.ui.nativeui.NativeXmlButton
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.activity.MessageLoaderHelper
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.android.R
import app.smallthings.email.legacy.view.ToolableViewAnimator
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.koin.core.module.dsl.viewModel
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.*
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@Config(sdk = [28], shadows = [WeightAwareTypefaceShadow::class])
class ReaderLoadFailureRecoveryTest : LegacyUiRobolectricTest() {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    class Host : FragmentActivity(),
        MessageViewFragment.MessageViewFragmentListener by mock<MessageViewFragment.MessageViewFragmentListener>()

    @Test fun localFailureReplacesLoadingWithPersistentRetry() = exercise(R.string.status_loading_error) {
        onMessageDataLoadFailed()
    }

    @Test fun initialDownloadFailureReplacesProgressWithPersistentRetry() = exercise(R.string.status_network_error) {
        onDownloadErrorNetworkError()
    }

    @Test fun missingRemoteMessageReplacesProgressWithPersistentRetry() = exercise(R.string.status_invalid_id_error) {
        onDownloadErrorMessageNotFound()
    }

    @Test fun remainderNetworkFailureRestoresSameBodyAndAllowsRetry() = exercise(R.string.status_network_error, partial = true) {
        onDownloadErrorNetworkError()
    }

    @Test fun replacementDecodeFailureAfterHeaderKeepsSamePartialBody() = exercise(R.string.status_loading_error, partial = true) {
        val replacement = mock<LocalMessage>()
        onMessageDataLoadFinished(replacement)
        onMessageViewInfoLoadFailed(MessageViewInfo.createWithErrorState(replacement, false))
    }

    private fun exercise(reason: Int, partial: Boolean = false, fail: MessageLoaderHelper.MessageLoaderCallbacks.() -> Unit) {
        val factory = mock<MessageLoaderHelperFactory>()
        val loader = mock<MessageLoaderHelper>()
        whenever(factory.createForMessageView(any(), any(), any(), any())).thenReturn(loader)
        val accounts = mock<LegacyAccountManager>()
        loadKoinModules(module {
            single<MessageLoaderHelperFactory> { factory }
            single<LegacyAccountManager> { accounts }
            viewModel<MessageReaderViewContract.ViewModel<Part>> {
                object : MessageReaderViewContract.ViewModel<Part>(MessageReaderViewContract.State()) {
                    override fun event(event: MessageReaderViewContract.Event<Part>) = Unit
                }
            }
        })
        Robolectric.buildActivity(Host::class.java).also { it.get().setTheme(R.style.Theme_Legacy_Test) }.create().use { controller ->
            val host = controller.get()
            val account = UiFakeLegacyAccount.create()
            whenever(accounts.findById(account.id)).thenReturn(account)
            whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(account)
            val reader = MessageViewFragment.newInstance(MessageReference(account.id, 9L, "fixture"), false)
            host.supportFragmentManager.beginTransaction()
                .add(reader, "reader")
                .setMaxLifecycle(reader, androidx.lifecycle.Lifecycle.State.CREATED)
                .commitNow()
            val top = LayoutInflater.from(host).inflate(R.layout.message, null) as MessageTopView
            val animator = top.findViewById<ToolableViewAnimator>(R.id.message_layout_animator)
            val progress = animator.getChildAt(1)
            val body = top.findViewById<FrameLayout>(R.id.message_container)
            // The CREATED fixture owns loader delivery; install the usual view listeners before sending callbacks.
            ReflectionHelpers.setField(reader, "messageTopView", top)
            ReflectionHelpers.setField(reader, "mView", top)
            ReflectionHelpers.callInstanceMethod<Unit>(reader, "initializeMessageTopView",
                ReflectionHelpers.ClassParameter.from(MessageTopView::class.java, top))
            top.isSelectedReader = { true }
            host.setContentView(top)
            controller.start().resume().visible()
            val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            main.idleFor(java.time.Duration.ofMillis(32))
            assertTrue(host.window.decorView.isAttachedToWindow)
            controller.windowFocusChanged(true)
            assertEquals(androidx.lifecycle.Lifecycle.State.CREATED, reader.lifecycle.currentState)
            ReflectionHelpers.callInstanceMethod<Unit>(reader, "startReaderLoad")
            verify(loader).startSelectedReader(any(), same(account), isNull(), isNull())
            val callbacks = ReflectionHelpers.getField<MessageLoaderHelper.MessageLoaderCallbacks>(reader, "messageLoaderCallbacks")
            try {
                top.setToLoadingState()
                assertEquals(0, animator.displayedChild)
                val existingBody = LayoutInflater.from(host).inflate(R.layout.message_container, body, false) as MessageContainerView
                val info = MessageViewInfo.createForMetadataOnly(mock(), true)
                if (partial) {
                    ReflectionHelpers.setField(reader, "mMessageViewInfo", info)
                    body.addView(existingBody)
                    animator.displayedChild = 2
                    ReflectionHelpers.callInstanceMethod<Unit>(top, "setShowDownloadButton",
                        ReflectionHelpers.ClassParameter.from(MessageViewInfo::class.java, info))
                    val remainder = top.findViewById<NativeXmlButton>(R.id.download_remainder)
                    assertTrue(remainder.isAttachedToWindow && remainder.isShown && remainder.hasWindowFocus())
                    assertTrue(remainder.performClick())
                    verify(loader).downloadCompleteMessage()
                    callbacks.onMessageViewInfoLoadFinished(info)
                    assertFalse(remainder.isEnabled)
                }
                top.setLoadingProgress(1, 4)
                assertSame(progress, animator.currentView)
                callbacks.fail()
                if (partial) {
                    assertSame(body, animator.currentView)
                    assertSame(existingBody, body.getChildAt(0))
                    assertSame(info, ReflectionHelpers.getField<MessageViewInfo>(reader, "mMessageViewInfo"))
                    assertTrue(top.descendants.filterIsInstance<TextView>().any { it.text == host.getString(reason) })
                    top.setLoadingProgress(3, 4)
                    assertSame(body, animator.currentView)
                    val remainder = top.findViewById<NativeXmlButton>(R.id.download_remainder)
                    assertTrue(remainder.isEnabled)
                    assertTrue(remainder.performClick())
                    assertFalse(remainder.performClick())
                    verify(loader, times(2)).downloadCompleteMessage()
                    assertFalse(top.descendants.filterIsInstance<TextView>().any { it.text == host.getString(reason) })
                    return@use
                }
                reader.onDelete()
                reader.onReplyAll()
                reader.onForward()
                reader.onMove()
                reader.onCopy()
                reader.onArchive()
                reader.onToggleRead()
                reader.onToggleFlagged()
                val current = animator.currentView
                val labels = (current as? ViewGroup)?.descendants.orEmpty().filterIsInstance<TextView>()
                assertTrue("Expected persistent reader error: " + host.getString(reason),
                    labels.any { it.text.toString() == host.getString(reason) })
                val retry = (current as ViewGroup).descendants.filterIsInstance<NativeXmlButton>().single()
                assertEquals(host.getString(R.string.message_list_retry), retry.text.toString())
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                    .idleFor(java.time.Duration.ofMillis(64))
                assertTrue(retry.isAttachedToWindow && retry.isShown && retry.hasWindowFocus())
                val visibleBounds = android.graphics.Rect()
                assertTrue(retry.getGlobalVisibleRect(visibleBounds) && !visibleBounds.isEmpty)
                assertTrue(retry.isEnabled)
                clearInvocations(loader)
                top.isSelectedReader = { false }
                retry.performClick()
                verifyNoInteractions(loader)
                top.isSelectedReader = { true }
                retry.performClick()
                retry.performClick()
                verify(loader).retryReaderLoad(same(account))
                assertEquals(1, mockingDetails(loader).invocations.size)
                assertEquals(0, animator.displayedChild)
            } finally {
                ReflectionHelpers.setField(reader, "mView", null)
            }
        }
    }
}
