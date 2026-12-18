package app.smallthings.email.legacy.ui.messageview

import android.content.DialogInterface
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.activity.MessageLoaderHelper
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.fragment.ConfirmationDialogFragment
import app.smallthings.email.android.R
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.Answers
import org.mockito.kotlin.*
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.android.controller.ActivityController
import org.robolectric.util.ReflectionHelpers

class ReaderSpamConfirmationTest : LegacyUiRobolectricTest() {
    class Host : FragmentActivity(),
        MessageViewFragment.MessageViewFragmentListener by mock<MessageViewFragment.MessageViewFragmentListener>(),
        MessageViewContainerFragment.MessageViewContainerListener {
        var removals = 0
        override fun setActiveMessage(messageReference: MessageReference) = Unit
        override fun performNavigationAfterMessageRemoval() { removals++ }
    }

    private val account = UiFakeLegacyAccount.create(spamFolderId = 21L)
    private val reference = MessageReference(account.id, 10L, "message")
    private val accounts = mock<LegacyAccountManager>()
    private val mail = mock<MessagingController>()
    private val confirm = R.id.dialog_confirm_spam

    @Before
    fun configureReader() {
        whenever(accounts.findById(account.id)).thenReturn(account)
        whenever(mail.isMoveCapable(account.id)).thenReturn(true)
        whenever(mail.isMoveCapable(reference)).thenReturn(true)
        val settings = mock<GeneralSettingsManager>(defaultAnswer = Answers.RETURNS_DEEP_STUBS)
        whenever(settings.getConfig().interaction.isConfirmSpam).thenReturn(true)
        val factory = mock<MessageLoaderHelperFactory>()
        val loader = mock<MessageLoaderHelper>()
        whenever(factory.createForMessageView(any(), any(), any(), any())).thenReturn(loader)
        loadKoinModules(module {
            single<LegacyAccountManager> { accounts }
            single<MessagingController> { mail }
            single<GeneralSettingsManager> { settings }
            single<MessageLoaderHelperFactory> { factory }
        })
    }

    private fun restoreWithConfirmation(): ActivityController<Host> {
        val controller = Robolectric.buildActivity(Host::class.java).create()
        val pager = MessageViewContainerFragment.newInstance(reference, false)
        val reader = MessageViewFragment.newInstance(reference, false)
        controller.get().supportFragmentManager.beginTransaction().add(pager, "pager").commitNow()
        pager.childFragmentManager.beginTransaction().add(reader, "reader").commitNow()
        pager.isActive = true
        reader.setMenuVisibility(true)
        // The host stays CREATED to exercise FragmentManager state restoration without loading an actual mailbox.
        // Seed an already admitted command. A CREATED reader with no loaded message cannot issue onSpam().
        ReflectionHelpers.setField(reader, "pendingSpamConfirmation", Bundle().apply {
            putString("reference", reference.toIdentityString())
            putLong("destinationFolderId", 21L)
        })
        ReflectionHelpers.callInstanceMethod<Unit>(
            reader, "showDialog", ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType!!, confirm),
        )
        pager.childFragmentManager.executePendingTransactions()
        val saved = Bundle()
        controller.saveInstanceState(saved).destroy()
        return Robolectric.buildActivity(Host::class.java).create(saved).also { restored ->
            restored.get().pager().isActive = true
        }
    }

    private fun Host.pager() = supportFragmentManager.findFragmentByTag("pager") as MessageViewContainerFragment
    private fun Host.reader() = pager().childFragmentManager.findFragmentByTag("reader") as MessageViewFragment
    private fun Host.dialog() = pager().childFragmentManager.fragments.filterIsInstance<ConfirmationDialogFragment>().single()

    private fun assertLocalizedConfirmation() {
        restoreWithConfirmation().use { controller ->
            val host = controller.get()
            val expected = host.resources.getQuantityString(R.plurals.dialog_confirm_spam_message, 1, 1)
            assertEquals(expected, host.dialog().requireArguments().getString("message"))
            verify(mail, never()).moveMessage(any(), any(), any(), any())
        }
    }

    @Test @Config(qualifiers = "en")
    fun singularConfirmationAllowsAnUnnumberedEnglishMessage() = assertLocalizedConfirmation()

    @Test @Config(qualifiers = "fr")
    fun singularConfirmationInsertsTheFrenchMessageCount() = assertLocalizedConfirmation()

    @Test @Config(qualifiers = "ja")
    fun singularConfirmationInsertsTheJapaneseMessageCount() = assertLocalizedConfirmation()

    @Test fun confirmedRestoredDialogMovesOriginalMessageOnce() {
        restoreWithConfirmation().use { controller ->
            val host = controller.get()
            host.dialog().onClick(null, DialogInterface.BUTTON_POSITIVE)
            host.reader().doPositiveClick(confirm)
            verify(mail).moveMessage(account.id, reference.folderId, reference, 21L)
            assertEquals(1, host.removals)
        }
    }

    @Test fun changedSpamFolderConsumesRestoredConfirmationWithoutMoving() {
        restoreWithConfirmation().use { controller ->
            val host = controller.get()
            whenever(accounts.findById(account.id)).thenReturn(account.copy(spamFolderId = 22L))
            host.dialog().onClick(null, DialogInterface.BUTTON_POSITIVE)
            whenever(accounts.findById(account.id)).thenReturn(account)
            host.reader().doPositiveClick(confirm)
            verify(mail, never()).moveMessage(any(), any(), any(), any())
            assertEquals(0, host.removals)
        }
    }

    @Test fun restoredConfirmationCannotMoveAnotherAccountsMessage() {
        restoreWithConfirmation().use { controller ->
            val host = controller.get()
            val other = reference.copy(accountId = AccountIdFactory.create())
            host.reader().messageReference = other
            ReflectionHelpers.setField(host.pager(), "messageReference", other)
            host.dialog().onClick(null, DialogInterface.BUTTON_POSITIVE)
            verify(mail, never()).moveMessage(any(), any(), any(), any())
            assertEquals(0, host.removals)
        }
    }

    @Test fun cancelledAndDeclinedConfirmationsCannotBeReplayed() {
        for (cancel in listOf(true, false)) {
            restoreWithConfirmation().use { controller ->
                val host = controller.get()
                if (cancel) host.dialog().onCancel(mock()) else host.dialog().onClick(null, DialogInterface.BUTTON_NEGATIVE)
                host.reader().doPositiveClick(confirm)
                assertEquals(0, host.removals)
            }
        }
        verify(mail, never()).moveMessage(any(), any(), any(), any())
    }
}
