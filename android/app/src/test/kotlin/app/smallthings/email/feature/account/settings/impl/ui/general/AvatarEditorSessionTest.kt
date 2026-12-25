package app.smallthings.email.feature.account.settings.impl.ui.general

import android.net.Uri
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.eygraber.uri.toKmpUri
import kotlin.test.Test
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.Event
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
internal class AvatarEditorSessionTest {
    private val saved = Avatar.Image(AccountIdFactory.create(), "file:///account-avatars/saved.png")
    private val picked = Uri.parse("content://test-images/new.png")

    @Test
    fun `image picker cancellation leaves the saved image and draft unchanged`() {
        val editor = AvatarEditorSession()
        val draft = AvatarEditorDraft.Image(saved, 0).also { editor.draft = it }

        assertThat(editor.beginImageSelection(draft)).isEqualTo(true)
        editor.finishImageSelection(null)

        assertThat(draft.awaitingImage).isEqualTo(false)
        assertThat(draft.toEvent()).isNull()
        assertThat(draft.avatar).isEqualTo(saved)
    }

    @Test
    fun `unavailable picker preserves selection and retry clears the error even if canceled`() {
        val editor = AvatarEditorSession()
        val draft = AvatarEditorDraft.Image(saved, 0).also { editor.draft = it }
        editor.beginImageSelection(draft)
        editor.finishImageSelection(picked)

        assertThat(editor.beginImageSelection(draft)).isEqualTo(true)
        editor.finishImageSelection(null, pickerUnavailable = true)
        assertThat(draft.error).isEqualTo(AvatarImageError.PICKER_UNAVAILABLE)
        assertThat(draft.awaitingImage).isEqualTo(false)
        assertThat(draft.selectedImage).isEqualTo(picked)

        assertThat(editor.beginImageSelection(draft)).isEqualTo(true)
        assertThat(draft.error).isNull()
        editor.finishImageSelection(null)
        assertThat(draft.error).isNull()
        assertThat(draft.toEvent()).isEqualTo(Event.OnAvatarImagePicked(picked.toKmpUri()))
    }

    @Test
    fun `replacement result builds a save event without replacing the saved image in the draft`() {
        val editor = AvatarEditorSession()
        val draft = AvatarEditorDraft.Image(saved, 0).also { editor.draft = it }

        assertThat(editor.beginImageSelection(draft)).isEqualTo(true)
        editor.finishImageSelection(picked)

        assertThat(draft.toEvent()).isEqualTo(Event.OnAvatarImagePicked(picked.toKmpUri()))
        assertThat(draft.avatar).isEqualTo(saved)
    }

    @Test
    fun `failed save keeps picked preview available and success retires the draft`() {
        val editor = AvatarEditorSession()
        val draft = AvatarEditorDraft.Image(saved, 0).also { editor.draft = it }
        assertThat(editor.beginImageSelection(draft)).isEqualTo(true)
        editor.finishImageSelection(picked)

        editor.commit(draft) { complete ->
            assertThat(draft.saving).isEqualTo(true)
            complete(false)
        }

        assertThat(editor.draft).isEqualTo(draft)
        assertThat(draft.saving).isEqualTo(false)
        assertThat(draft.error).isEqualTo(AvatarImageError.SAVE_FAILED)
        assertThat(draft.selectedImage).isEqualTo(picked)

        editor.commit(draft) { complete -> complete(true) }

        assertThat(editor.draft).isNull()
    }

    @Test
    fun `failed color save keeps draft for retry and only confirmed success retires it`() {
        val editor = AvatarEditorSession()
        val avatar = Avatar.Icon(AccountIdFactory.create(), "star")
        val draft = AvatarEditorDraft.Color(avatar, color = 1).apply { selected = 2 }
        editor.draft = draft
        var complete: ((Boolean) -> Unit)? = null

        editor.commit(draft) { complete = it }
        editor.commit(draft) { error("Duplicate save while commit pending") }

        assertThat(draft.saving).isTrue()
        assertThat(editor.draft).isEqualTo(draft)
        checkNotNull(complete)(false)
        assertThat(draft.saving).isFalse()
        assertThat(draft.saveFailed).isTrue()
        assertThat(draft.selected).isEqualTo(2)
        assertThat(editor.draft).isEqualTo(draft)

        editor.commit(draft) { callback -> callback(true) }
        assertThat(editor.draft).isNull()
    }

    @Test
    fun `retired save completion clears only the old draft and never republishes the new sheet`() {
        val editor = AvatarEditorSession()
        val old = AvatarEditorDraft.Image(saved, 0).also { editor.draft = it }
        var finish: ((Boolean) -> Unit)? = null
        editor.commit(old) { finish = it }
        val now = AvatarEditorDraft.Image(saved, 1).also { editor.draft = it }

        checkNotNull(finish)(false)
        assertThat(old.saving).isFalse()
        assertThat(old.error).isNull()
        assertThat(editor.draft).isEqualTo(now)
        assertThat(editor.saveRevision.value).isEqualTo(0)
    }

    @Test
    fun `result delivered after closing the requesting draft cannot reach a new editor`() {
        val editor = AvatarEditorSession()
        val original = AvatarEditorDraft.Image(saved, 0).also { editor.draft = it }
        assertThat(editor.beginImageSelection(original)).isEqualTo(true)

        val reopened = AvatarEditorDraft.Image(saved, 0).also { editor.draft = it }
        assertThat(editor.beginImageSelection(reopened)).isEqualTo(false)
        editor.finishImageSelection(picked)

        assertThat(original.toEvent()).isNull()
        assertThat(reopened.toEvent()).isNull()
        assertThat(editor.beginImageSelection(reopened)).isEqualTo(true)
    }
}
