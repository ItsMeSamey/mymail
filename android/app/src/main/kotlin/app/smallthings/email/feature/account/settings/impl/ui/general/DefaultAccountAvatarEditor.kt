package app.smallthings.email.feature.account.settings.impl.ui.general

import android.content.ActivityNotFoundException
import android.graphics.drawable.Drawable
import android.net.Uri
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.eygraber.uri.toKmpUri
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.AvatarIcon
import app.smallthings.email.feature.account.avatar.AvatarIconCatalog
import app.smallthings.email.feature.account.avatar.AvatarMonogramCreator
import app.smallthings.email.feature.account.settings.api.AccountAvatarEditor
import app.smallthings.email.feature.account.settings.api.AvatarEditorTarget
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.Event
import app.smallthings.email.feature.account.settings.impl.ui.general.components.AccountAvatarEditorSheet
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountActivity
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountViewModel
import app.smallthings.email.legacy.ui.settings.general.SettingsSearchNative

internal class DefaultAccountAvatarEditor(
    private val accountColors: List<Int>,
    private val monogramCreator: AvatarMonogramCreator,
    private val validator: GeneralSettingsContract.Validator,
    private val iconCatalog: AvatarIconCatalog<AvatarIcon<Drawable>>,
) : AccountAvatarEditor {

    override fun attach(
        anchor: View,
        lifecycleOwner: LifecycleOwner,
        viewModelStoreOwner: ViewModelStoreOwner,
        accountId: AccountId,
    ): (AvatarEditorTarget) -> Unit {
        val viewModel by lazy(LazyThreadSafetyMode.NONE) {
            nativeAccountViewModel<GeneralSettingsViewModel>(
                viewModelStoreOwner, "AccountAvatarEditor/$accountId", accountId,
            )
        }
        val session = ViewModelProvider(viewModelStoreOwner)[
            "AccountAvatarEditorDraft/$accountId", AvatarEditorSession::class.java,
        ]
        var sheet: AccountAvatarEditorSheet? = null
        val activity = anchor.context.nativeAccountActivity() as ComponentActivity
        var imagePicker: ActivityResultLauncher<Array<String>>? = null

        fun dismiss() {
            session.requested = null
            session.draft = null
            sheet?.close()
            sheet = null
        }

        fun launchImagePicker(draft: AvatarEditorDraft.Image) {
            val picker = imagePicker ?: return
            if (!session.beginImageSelection(draft)) return
            try {
                picker.launch(arrayOf("image/jpeg", "image/png"))
            } catch (_: ActivityNotFoundException) {
                session.finishImageSelection(null, pickerUnavailable = true)
            }
            sheet?.bindDraft()
        }

        fun isActive(): Boolean = anchor.isAttachedToWindow &&
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

        fun present() {
            if (sheet != null || !isActive()) return
            val draft = session.draft ?: run {
                val target = session.requested ?: return
                val state = viewModel.state.value
                val avatar = state.avatar ?: return
                val color = state.color.value ?: return
                createDraft(target, avatar, color, state.name.value).also { session.draft = it }
            }
            sheet = AccountAvatarEditorSheet(
                anchor = anchor,
                draft = draft,
                accountColors = accountColors,
                iconCatalog = iconCatalog,
                validator = validator,
                onChooseImage = ::launchImagePicker,
                onSave = { event ->
                    if (isActive() && session.draft === draft && viewModel.state.value.avatar?.accountId == accountId) {
                        session.commit(draft) { complete -> viewModel.saveAvatarEditorChange(event, complete) }
                        sheet?.bindDraft()
                    }
                },
                onCancel = {
                    if (session.draft === draft) dismiss()
                },
            ).also { it.show() }
        }

        lifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onResume(owner: LifecycleOwner) {
                if (imagePicker == null) {
                    imagePicker = activity.activityResultRegistry.register(
                        session.imagePickerKey,
                        ActivityResultContracts.OpenDocument(),
                    ) { uri ->
                        session.finishImageSelection(uri)
                        sheet?.bindDraft()
                    }
                }
                present()
                sheet?.setOwnerResumed(true)
                sheet?.bindAppearance()
            }

            override fun onPause(owner: LifecycleOwner) {
                sheet?.setOwnerResumed(false)
            }

            override fun onDestroy(owner: LifecycleOwner) {
                sheet?.close()
                sheet = null
                imagePicker?.unregister()
                imagePicker = null
            }
        })
        var observingEditor = false
        fun observeEditor() {
            if (observingEditor) return
            observingEditor = true
            lifecycleOwner.lifecycleScope.launch {
                lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    launch {
                        viewModel.state.collect { state ->
                            if (state.avatar == null && session.draft != null) dismiss() else present()
                        }
                    }
                    launch {
                        session.saveRevision.collect {
                            if (session.draft == null) {
                                sheet?.close()
                                sheet = null
                            } else {
                                sheet?.bindDraft()
                            }
                        }
                    }
                }
            }
        }
        if (session.requested != null || session.draft != null) observeEditor()
        return { target ->
            if (sheet == null && isActive()) {
                session.requested = target
                observeEditor()
                present()
            }
        }
    }

    private fun createDraft(target: AvatarEditorTarget, avatar: Avatar, color: Int, name: String): AvatarEditorDraft {
        val kind = when (avatar) { is Avatar.Monogram -> 0; is Avatar.Icon -> 1; is Avatar.Image -> 2 }
        val mode = AvatarEditorTarget.entries[avatarPlans[1024 + target.ordinal * 3 + kind].code]
        return when (mode) {
            AvatarEditorTarget.MONOGRAM -> AvatarEditorDraft.Monogram(
                avatar, color, (avatar as? Avatar.Monogram)?.value ?: monogramCreator.create(name, null),
            )
            AvatarEditorTarget.ICON -> AvatarEditorDraft.Icon(
                avatar, color, iconCatalog.get((avatar as? Avatar.Icon)?.name ?: iconCatalog.defaultIcon.id).id,
            )
            AvatarEditorTarget.IMAGE -> AvatarEditorDraft.Image(avatar, color)
            AvatarEditorTarget.COLOR -> AvatarEditorDraft.Color(avatar, color)
            AvatarEditorTarget.CURRENT -> error("Current avatar mode must resolve to an editor")
        }
    }
}

/** Scoped to the hosting route. Window recreation can rebuild the sheet around the same draft. */
internal class AvatarEditorSession : ViewModel() {
    val imagePickerKey = "account-avatar-editor-image-${UUID.randomUUID()}"
    var requested: AvatarEditorTarget? = null
    var draft: AvatarEditorDraft? = null
    private var imageRequester: AvatarEditorDraft.Image? = null
    private val commitRevision = MutableStateFlow(0)
    val saveRevision = commitRevision.asStateFlow()

    fun beginImageSelection(requester: AvatarEditorDraft.Image): Boolean {
        if (requester.advance(AvatarEdit.Pick, requester === draft, imageRequester != null) == 0) return false
        imageRequester = requester
        return true
    }

    fun finishImageSelection(uri: Uri?, pickerUnavailable: Boolean = false) {
        val requester = imageRequester ?: return
        imageRequester = null
        if (requester.advance(AvatarEdit.Picked, requester === draft, pickerUnavailable, uri != null) != 0) {
            requester.selectedImage = uri
        }
    }

    fun commit(requester: AvatarEditorDraft, save: ((Boolean) -> Unit) -> Unit) {
        if (requester.advance(AvatarEdit.Save, requester === draft) == 0) return
        save completion@{ saved ->
            when (requester.advance(AvatarEdit.Saved, requester === draft, saved, requester is AvatarEditorDraft.Image)) {
                0 -> return@completion
                2 -> { requested = null; draft = null }
            }
            commitRevision.value++
        }
    }
}

private val avatarPlans by lazy { SettingsSearchNative.accountV1(6).also { check(it.length == 1039) } }
internal enum class AvatarEdit { Pick, Picked, Save, Saved }
internal enum class AvatarImageError { PICKER_UNAVAILABLE, SAVE_FAILED }

internal sealed class AvatarEditorDraft(val avatar: Avatar, val color: Int) {
    private var phase = 0
    val saving get() = phase and 1 != 0
    val saveFailed get() = phase and 2 != 0
    val awaitingImage get() = phase and 4 != 0
    val canPickImage get() = phase and 5 == 0
    val error get() = AvatarImageError.entries.getOrNull((phase ushr 3) - 1)
    fun advance(event: AvatarEdit, current: Boolean, b: Boolean = false, c: Boolean = false): Int {
        val facts = (if (current) 1 else 0) or (if (b) 2 else 0) or (if (c) 4 else 0)
        val plan = avatarPlans[event.ordinal * 256 + facts * 32 + phase].code
        phase = plan and 31
        return plan ushr 5
    }

    class Color(avatar: Avatar, color: Int) : AvatarEditorDraft(avatar, color) {
        var selected: Int = color
    }

    class Monogram(avatar: Avatar, color: Int, var value: String) : AvatarEditorDraft(avatar, color) {
        var selectionStart = value.length
        var selectionEnd = value.length
    }

    class Icon(avatar: Avatar, color: Int, var selection: String) : AvatarEditorDraft(avatar, color)

    class Image(avatar: Avatar, color: Int) : AvatarEditorDraft(avatar, color) {
        var selectedImage: Uri? = null
    }

    fun toEvent(): Event? = when (this) {
        is Color -> Event.OnColorChange(selected)
        is Monogram -> Event.OnAvatarChange(Avatar.Monogram(avatar.accountId, value.uppercase()))
        is Icon -> Event.OnAvatarChange(Avatar.Icon(avatar.accountId, selection))
        is Image -> selectedImage?.let { Event.OnAvatarImagePicked(it.toKmpUri()) }
    }
}
