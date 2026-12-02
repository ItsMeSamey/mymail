package app.smallthings.email.legacy.ui.messageview

import android.os.Bundle
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.NativeReaderProjection
import app.smallthings.email.legacy.view.WebViewConfig
import app.smallthings.email.legacy.view.WebViewConfigProvider
import app.smallthings.email.legacy.view.allowsPictures
import app.smallthings.email.legacy.view.submission
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.util.ReflectionHelpers

class ReaderColorChoicesTest : RobolectricTest() {
    @Test fun savedChoiceFollowsTheSameAccountFolderAndUidThroughRecreationAndPassivePreparation() {
        val first = MessageReference(AccountIdFactory.create(), 9L, "shared-uid")
        val siblings = listOf(first.copy(accountId = AccountIdFactory.create()), first.copy(folderId = 10L),
            first.copy(uid = "another-uid"))
        val state = Bundle()
        Robolectric.buildActivity(FragmentActivity::class.java).setup().use { owner ->
            val choices = ViewModelProvider(owner.get())[ReaderColorChoices::class.java]
            assertThat(choices.usesOriginal(first)).isFalse()
            choices.setOriginal(first, true)
            owner.pause().saveInstanceState(state)
        }
        Robolectric.buildActivity(FragmentActivity::class.java).create(state).start().resume().use { owner ->
            val choices = ViewModelProvider(owner.get())[ReaderColorChoices::class.java]
            assertThat(choices.usesOriginal(first)).isTrue()
            for (sibling in siblings) assertThat(choices.usesOriginal(sibling)).isFalse()
            val config = mock<WebViewConfigProvider>()
            whenever(config.createForMessageView()).thenReturn(WebViewConfig(true, true, 100))
            val renderer = NativeMessageBodyView(owner.get())
            val slot = FrameLayout(owner.get())
            val pool = mock<ReaderBodyPool>()
            for (reference in listOf(first, siblings.last())) {
                val passive = SwipeDocumentPresentation(pool, renderer, slot, choices.usesOriginal(reference))
                passive.bind("<p>Paper and ink</p>", config, 320) { true }
                val recipe = ReflectionHelpers.getField<NativeReaderProjection>(renderer, "readerProjection")
                assertThat(recipe.originalColors).isEqualTo(reference == first)
                assertThat(renderer.submission()?.inline).isNull()
                assertThat(renderer.submission()?.remote).isNull()
                assertThat(renderer.allowsPictures).isFalse()
                passive.release()
            }
            choices.setOriginal(first, false)
            assertThat(choices.usesOriginal(first)).isFalse()
        }
    }
}
