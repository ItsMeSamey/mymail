package app.smallthings.email.compat.feature.settings.import.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.ActivityResultCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.fragment.app.setFragmentResult
import androidx.navigation.fragment.findNavController
import app.smallthings.email.compat.feature.settings.import.SettingsImportExternalContract.QrCodeScannerContractProvider
import app.smallthings.email.compat.feature.settings.importing.R
import app.smallthings.email.legacy.ui.base.livedata.observeNotNull
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel

class SettingsImportFragment : Fragment() {
    private val viewModel: SettingsImportViewModel by viewModel()
    private val qrCodeContractProvider: QrCodeScannerContractProvider by inject()

    private var nativeContent: NativeSettingsImportView? = null

    private val pickDocumentCallback = ActivityResultCallback<Uri?> { contentUri ->
        if (contentUri != null) {
            viewModel.onDocumentPicked(contentUri)
        } else {
            viewModel.onDocumentPickCanceled()
        }
    }

    private val pickDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent(),
        pickDocumentCallback,
    )
    private val qrCodeScannerLauncher = registerForActivityResult(
        qrCodeContractProvider.createContract(),
        pickDocumentCallback,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel.initialize(savedInstanceState)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return NativeSettingsImportView(
            requireContext(),
            pickDocument = viewModel::onPickDocumentButtonClicked,
            scanQrCode = viewModel::onScanQrCodeButtonClicked,
            importSelected = viewModel::onImportButtonClicked,
            closeImport = viewModel::onCloseButtonClicked,
            selectItem = viewModel::onSettingsListItemClicked,
        ).also { nativeContent = it }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val viewHolder = ViewHolder(view)

        viewModel.getUiModel().observeNotNull(viewLifecycleOwner) { viewHolder.updateUi(it) }
        viewModel.getActionEvents().observeNotNull(viewLifecycleOwner) { handleActionEvents(it) }

        arguments?.let { arguments ->
            val action = SettingsImportAction.fromBundle(arguments)
            viewModel.setAction(action)
        }
    }

    private fun ViewHolder.updateUi(model: SettingsImportUiModel) {
        content.render(model)
    }

    override fun onResume() {
        super.onResume()
        nativeContent?.rebindAppearance()
    }

    override fun onDestroyView() {
        nativeContent?.close()
        nativeContent = null
        super.onDestroyView()
    }

    override fun onDestroy() {
        val host = activity
        if (host?.isChangingConfigurations != true && (isRemoving || host?.isFinishing == true)) {
            viewModel.abandonSource()
        }
        super.onDestroy()
    }

    private fun handleActionEvents(action: Action) {
        when (action) {
            is Action.Close -> closeImportScreen(action)
            is Action.PickDocument -> pickDocument()
            is Action.ScanQrCode -> scanQrCode()
            is Action.PasswordPrompt -> showPasswordPrompt(action)
            is Action.StartAuthorization -> startAuthorization(action)
        }
    }

    @Suppress("SwallowedException")
    private fun closeImportScreen(action: Action.Close) {
        setFragmentResult(action.importSuccess)

        try {
            findNavController().popBackStack()
        } catch (e: IllegalStateException) {
            // Fragment does not have NavController
        }
    }

    private fun pickDocument() {
        pickDocumentLauncher.launch("*/*")
    }

    private fun scanQrCode() {
        qrCodeScannerLauncher.launch(Unit)
    }

    private fun startAuthorization(action: Action.StartAuthorization) {
        val intent = OAuthFlowActivity.buildLaunchIntent(
            context = requireContext(),
            accountUuid = action.accountUuid,
        )

        startActivityForResult(intent, REQUEST_AUTHORIZATION)
    }

    private fun showPasswordPrompt(action: Action.PasswordPrompt) {
        val dialogFragment = PasswordPromptDialogFragment.create(
            action.accountUuid,
            action.accountName,
            action.inputIncomingServerPassword,
            action.incomingServerName,
            action.inputOutgoingServerPassword,
            action.outgoingServerName,
            targetFragment = this,
            requestCode = REQUEST_PASSWORD_PROMPT,
        )
        dialogFragment.show(requireFragmentManager(), null)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        viewModel.saveInstanceState(outState)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        when (requestCode) {
            REQUEST_PASSWORD_PROMPT -> handlePasswordPromptResult(resultCode, data)
            REQUEST_AUTHORIZATION -> handleAuthorizationResult(resultCode)
        }
    }

    private fun handlePasswordPromptResult(resultCode: Int, data: Intent?) {
        if (resultCode == Activity.RESULT_OK) {
            val resultIntent = data ?: error("No result intent received")
            val result = PasswordPromptResult.fromIntent(resultIntent)
            viewModel.onPasswordPromptResult(result)
        }
    }

    private fun handleAuthorizationResult(resultCode: Int) {
        if (resultCode == Activity.RESULT_OK) {
            viewModel.onReturnAfterAuthorization()
        } else {
            viewModel.onReturnAfterAuthorizationCanceled()
        }
    }

    private fun setFragmentResult(accountImported: Boolean) {
        setFragmentResult(
            requestKey = FRAGMENT_RESULT_KEY,
            result = Bundle().apply {
                putBoolean(FRAGMENT_RESULT_ACCOUNT_IMPORTED, accountImported)
            },
        )
    }

    companion object {
        private const val REQUEST_PASSWORD_PROMPT = Activity.RESULT_FIRST_USER
        private const val REQUEST_AUTHORIZATION = Activity.RESULT_FIRST_USER + 1

        const val FRAGMENT_RESULT_KEY = "settings_import"
        const val FRAGMENT_RESULT_ACCOUNT_IMPORTED = "accountImported"
    }
}

private class ViewHolder(view: View) {
    val content = view as NativeSettingsImportView
}
