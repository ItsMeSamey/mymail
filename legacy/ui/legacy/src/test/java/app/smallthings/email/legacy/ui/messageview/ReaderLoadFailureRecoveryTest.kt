package app.smallthings.email.legacy.ui.messageview

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.descendants
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.ui.nativeui.NativeXmlButton
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.activity.MessageLoaderHelper
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.view.ToolableViewAnimator
import org.junit.Assert.*
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.*
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@Config(sdk = [28])
class ReaderLoadFailureRecoveryTest : LegacyMailRobolectricTest() {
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

    private fun exercise(reason: Int, fail: MessageLoaderHelper.MessageLoaderCallbacks.() -> Unit) {
        val factory = mock<MessageLoaderHelperFactory>()
        val loader = mock<MessageLoaderHelper>()
        whenever(factory.createForMessageView(any(), any(), any(), any())).thenReturn(loader)
        loadKoinModules(module { single<MessageLoaderHelperFactory> { factory } })
        Robolectric.buildActivity(Host::class.java).also { it.get().setTheme(R.style.Theme_Legacy_Test) }.create().use { controller ->
            val host = controller.get()
            val account = FakeLegacyAccount.create()
            val reader = MessageViewFragment.newInstance(MessageReference(account.id, 9L, "fixture"), false)
            host.supportFragmentManager.beginTransaction().add(reader, "reader").commitNow()
            val top = MessageTopView(host, null)
            val animator = ToolableViewAnimator(host)
            val progress = ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal)
            val body = LinearLayout(host)
            animator.addView(View(host))
            animator.addView(progress)
            animator.addView(body)
            top.addView(animator)
            val remainder = View(host)
            top.addView(remainder)
            top.messageHeaderView = mock()
            ReflectionHelpers.setField(top, "containerView", body)
            ReflectionHelpers.setField(top, "viewAnimator", animator)
            ReflectionHelpers.setField(top, "progressBar", progress)
            ReflectionHelpers.setField(top, "progressText", mock<NativeXmlTextView>())
            ReflectionHelpers.setField(top, "downloadRemainderButton", remainder)
            ReflectionHelpers.setField(top, "extraHeaderContainer", View(host))
            ReflectionHelpers.setField(top, "showPicturesButton", View(host))
            // The CREATED Fragment supplies a real callback without starting a mailbox query.
            ReflectionHelpers.setField(reader, "messageTopView", top)
            ReflectionHelpers.setField(reader, "mView", top)
            top.isSelectedReader = { true }
            val callbacks = ReflectionHelpers.getField<MessageLoaderHelper.MessageLoaderCallbacks>(reader, "messageLoaderCallbacks")
            try {
                top.setToLoadingState()
                assertEquals(0, animator.displayedChild)
                top.setLoadingProgress(1, 4)
                assertSame(progress, animator.currentView)
                callbacks.fail()
                val current = animator.currentView
                val labels = (current as? ViewGroup)?.descendants.orEmpty().filterIsInstance<TextView>()
                assertTrue("Expected persistent reader error: " + host.getString(reason),
                    labels.any { it.text.toString() == host.getString(reason) })
                val retry = (current as ViewGroup).descendants.filterIsInstance<NativeXmlButton>().single()
                assertEquals(host.getString(R.string.message_list_retry), retry.text.toString())
                assertTrue(retry.isEnabled)
                clearInvocations(loader)
                retry.performClick()
                retry.performClick()
                assertEquals(1, mockingDetails(loader).invocations.size)
                assertEquals(0, animator.displayedChild)
            } finally {
                ReflectionHelpers.setField(reader, "mView", null)
            }
        }
    }
}
