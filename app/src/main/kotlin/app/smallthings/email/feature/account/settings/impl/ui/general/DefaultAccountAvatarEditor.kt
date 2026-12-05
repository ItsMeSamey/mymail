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
        val mode = if (target == AvatarEditorTarget.CURRENT) {
            when (avatar) {
                is Avatar.Monogram -> AvatarEditorTarget.MONOGRAM
                is Avatar.Icon -> AvatarEditorTarget.ICON
                is Avatar.Image -> AvatarEditorTarget.IMAGE
            }
        } else {
            target
        }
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
        if (requester !== draft || requester.saving || imageRequester != null) return false
        imageRequester = requester
        requester.awaitingImage = true
        if (requester.error == AvatarImageError.PICKER_UNAVAILABLE) requester.error = null
        return true
    }

    fun finishImageSelection(uri: Uri?, pickerUnavailable: Boolean = false) {
        val requester = imageRequester ?: return
        imageRequester = null
        requester.awaitingImage = false
        if (requester !== draft) return
        if (pickerUnavailable) {
            requester.error = AvatarImageError.PICKER_UNAVAILABLE
        } else if (uri != null) {
            requester.selectedImage = uri
            requester.error = null
        }
    }

    fun commit(requester: AvatarEditorDraft, save: ((Boolean) -> Unit) -> Unit) {
        if (requester !== draft || requester.saving) return
        requester.saving = true
        requester.saveFailed = false
        if (requester is AvatarEditorDraft.Image) requester.error = null
        save { saved ->
            requester.saving = false
            if (requester === draft) {
                if (saved) {
                    requested = null
                    draft = null
                } else {
                    requester.saveFailed = true
                    if (requester is AvatarEditorDraft.Image) requester.error = AvatarImageError.SAVE_FAILED
                }
                commitRevision.value++
            }
        }
    }
}

internal enum class AvatarImageError { PICKER_UNAVAILABLE, SAVE_FAILED }

internal sealed class AvatarEditorDraft(val avatar: Avatar, val color: Int) {
    var saving = false
    var saveFailed = false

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
        var awaitingImage = false
        var error: AvatarImageError? = null
    }

    fun toEvent(): Event? = when (this) {
        is Color -> Event.OnColorChange(selected)
        is Monogram -> Event.OnAvatarChange(Avatar.Monogram(avatar.accountId, value.uppercase()))
        is Icon -> Event.OnAvatarChange(Avatar.Icon(avatar.accountId, selection))
        is Image -> selectedImage?.let { Event.OnAvatarImagePicked(it.toKmpUri()) }
    }
}
