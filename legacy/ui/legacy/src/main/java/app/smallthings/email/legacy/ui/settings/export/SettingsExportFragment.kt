package app.smallthings.email.legacy.ui.settings.export

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.ActivityResultLauncher
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.compat.core.android.common.activity.CreateDocumentResultContract
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.viewModel

class SettingsExportFragment : Fragment() {
    private val viewModel: SettingsExportViewModel by viewModel()
    private var screen: NativeSettingsExportView? = null

    private val createDocumentLauncher: ActivityResultLauncher<CreateDocumentResultContract.Input> =
        registerForActivityResult(CreateDocumentResultContract()) { contentUri ->
            viewModel.event(
                if (contentUri != null) SettingsExportContract.Event.OnDocumentPicked(contentUri)
                else SettingsExportContract.Event.OnDocumentPickCanceled,
            )
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        NativeSettingsExportView(requireContext(), viewModel::event).also { screen = it }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        if (savedInstanceState != null) viewModel.initializeFromSavedState(savedInstanceState)
        screen?.render(viewModel.state.value)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    viewModel.collectEffects { effect ->
                        when (effect) {
                            is SettingsExportContract.Effect.PickDocument -> launchDocumentPicker(effect)
                            is SettingsExportContract.Effect.ShareDocument ->
                                shareDocument(effect.contentUri, effect.mimeType)
                        }
                    }
                }
                launch { viewModel.state.collect { screen?.render(it) } }
            }
        }
    }

    private fun launchDocumentPicker(effect: SettingsExportContract.Effect.PickDocument) {
        try {
            createDocumentLauncher.launch(
                CreateDocumentResultContract.Input(title = effect.fileNameSuggestion, mimeType = effect.mimeType),
            )
            viewModel.onDocumentPickerLaunched()
        } catch (_: ActivityNotFoundException) {
            viewModel.onDocumentPickerUnavailable()
        }
    }

    private fun shareDocument(contentUri: Uri, mimeType: String) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(shareIntent, null))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        viewModel.saveInstanceState(outState)
    }

    override fun onDestroyView() {
        screen?.close()
        screen = null
        super.onDestroyView()
    }
}
