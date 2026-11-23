package app.smallthings.email.compat.feature.migration.qrcode.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.compat.feature.migration.qrcode.R
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerContract.DisplayText
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerContract.Effect
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerContract.Event
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerContract.UiPermissionState
import app.smallthings.email.legacy.ui.base.BaseActivity
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import app.smallthings.email.legacy.logging.Log
import org.koin.androidx.viewmodel.ext.android.viewModel
import smallthingz.ui.components.NativeMaterialButtonView
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.components.NativeBackdropBinding
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeDeterminateLinearProgress
import smallthingz.ui.components.NativeFloatingDialog
import smallthingz.ui.components.NativeFloatingDialogContent
import smallthingz.ui.components.NativeFloatingPanelSurface
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView

/** Camera scanning and permission handling use Android Views and the shared native UI library. */
class QrCodeScannerActivity : BaseActivity() {
    private val viewModel: QrCodeScannerViewModel by viewModel()
    private lateinit var ui: ReverbUiEnvironment
    private val colors get() = ui.colors
    private val buttonLabels = mutableMapOf<NativeMaterialButtonView, String>()
    private val paragraphs = mutableMapOf<ParagraphView, NativeTypographyRole>()
    private val buttons = mutableListOf<NativeMaterialButtonView>()
    private lateinit var content: FrameLayout
    private lateinit var backdrop: NativeBackdropBinding
    private var currentPermission: UiPermissionState? = null
    private var status: ParagraphView? = null
    private var scanProgress: NativeDeterminateLinearProgress? = null
    private var scannerGroup: NativeGroupLayout? = null
    private var permissionDialog: NativeFloatingDialog? = null
    private var permissionPanel: NativeFloatingPanelSurface? = null
    private var permissionGroup: NativeGroupLayout? = null
    private var cameraJob: Job? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var cameraUseCases = emptyList<UseCase>()
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.event(Event.CameraPermissionResult(granted))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = reverbUiEnvironment()
        content = FrameLayout(this)
        backdrop = ui.appearance.backdrops.attachPage(content, colors)
        ViewCompat.setOnApplyWindowInsetsListener(content) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        setContentView(content)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    viewModel.collectEffects { effect ->
                        when (effect) {
                            Effect.RequestCameraPermission -> permissionLauncher.launch(Manifest.permission.CAMERA)
                            Effect.GoToAppInfoScreen -> openAppSettings()
                            is Effect.ReturnResult -> finishWithResult(effect.contentUri)
                            Effect.Cancel -> finish()
                        }
                    }
                }
                launch { viewModel.state.collect { render(it.cameraPermissionState, it.displayText) } }
                viewModel.event(Event.StartScreen)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::content.isInitialized) rebindAppearance()
        if (viewModel.state.value.cameraPermissionState == UiPermissionState.Waiting) {
            viewModel.event(Event.ReturnedFromAppInfoScreen)
        }
    }

    private fun render(permission: UiPermissionState, text: DisplayText) {
        if (permission != currentPermission) {
            currentPermission = permission
            cameraJob?.cancel()
            releaseCamera()
            permissionDialog?.dismiss()
            permissionDialog = null
            permissionPanel = null
            permissionGroup = null
            buttons.forEach { it.close() }
            buttons.clear()
            buttonLabels.clear()
            paragraphs.clear()
            scanProgress = null
            scannerGroup = null
            content.removeAllViews()
            status = null
            when (permission) {
                UiPermissionState.Granted -> showScanner()
                UiPermissionState.Denied -> showPermissionDenied()
                UiPermissionState.Unknown, UiPermissionState.Waiting -> Unit
            }
        }
        status?.setText(when (text) {
            DisplayText.HelpText -> getString(R.string.migration_qrcode_scanning_instructions)
            DisplayText.UnsupportedQrCode -> getString(R.string.migration_qrcode_unsupported_code)
            is DisplayText.ProgressText -> getString(
                R.string.migration_qrcode_scanning_progress, text.scannedCount, text.totalCount,
            )
        })
        bindScanProgress(text)
    }

    private fun showScanner() {
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val previewView = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FIT_CENTER }
        column.addView(previewView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            setMargins(dp(16), dp(16), dp(16), 0)
        })
        scanProgress = NativeDeterminateLinearProgress(
            this, colors.primary, colors.field, ui.textDensity.density,
        ).also { progress ->
            progress.visibility = View.GONE
            column.addView(progress, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(dp(16), dp(12), dp(16), 0) })
        }
        val bottom = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        status = textView(NativeTypographyRole.BODY_MEDIUM).apply {
            setPaddingRelative(dp(16), dp(16), 0, dp(16))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            tag = "ScannedStatus"
        }
        bottom.addView(status, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val done = button(getString(R.string.migration_qrcode_done_button_text), filled = false) {
            viewModel.event(Event.DoneClicked)
        }.apply { tag = "DoneButton" }
        bottom.addView(NativeButtonTouchTarget(done), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) })
        val recipe = ui.appearance.groupSurfaces.settingsGroup
        scannerGroup = recipe.create(this).also { group ->
            recipe.bind(group, colors)
            group.addRow(bottom, NativeGroupLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            column.addView(group, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(dp(16), dp(12), dp(16), dp(16)) })
        }
        content.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        cameraJob = lifecycleScope.launch {
            try {
                val provider = ProcessCameraProvider.awaitInstance(this@QrCodeScannerActivity)
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                cameraProvider = provider
                cameraUseCases = listOf(preview) + viewModel.cameraUseCasesProvider.getUseCases()
                provider.bindToLifecycle(
                    this@QrCodeScannerActivity,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    *cameraUseCases.toTypedArray(),
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.e(TAG, failure, "Unable to start camera preview")
                status?.setText(getString(R.string.migration_qrcode_camera_unavailable))
            }
        }
    }

    private fun showPermissionDenied() {
        lateinit var dialog: NativeFloatingDialog
        dialog = NativeFloatingDialog(
            anchor = content,
            density = ui.textDensity.density,
            onDismiss = {
                dialog.dismiss()
                if (permissionDialog === dialog) permissionDialog = null
                if (currentPermission == UiPermissionState.Denied) finish()
            },
        ) { windowContext, _, _ ->
            val recipe = ui.appearance.modals.floating
            val title = textView(NativeTypographyRole.HEADLINE_SMALL, windowContext).apply {
                setText(getString(R.string.migration_qrcode_permission_denied_title))
                isAccessibilityHeading = true
            }
            val message = textView(NativeTypographyRole.BODY_MEDIUM, windowContext).apply {
                setText(getString(R.string.migration_qrcode_permission_denied_message))
            }
            val settings = button(
                getString(R.string.migration_qrcode_go_to_settings_button_text),
                context = windowContext,
            ) { viewModel.event(Event.GoToSettingsClicked) }
            val groupRecipe = ui.appearance.groupSurfaces.settingsGroup
            val group = groupRecipe.create(windowContext).also { group ->
                permissionGroup = group
                groupRecipe.bind(group, colors)
                val body = LinearLayout(windowContext).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(recipe.horizontalPaddingDp), dp(recipe.headingGapDp),
                        dp(recipe.horizontalPaddingDp), dp(recipe.headingGapDp))
                    addView(title, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ))
                    addView(message, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(recipe.headingGapDp) })
                    addView(NativeButtonTouchTarget(settings), LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        topMargin = dp(recipe.linkGapDp)
                        gravity = Gravity.END
                    })
                }
                group.addRow(body, NativeGroupLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ))
            }
            val viewport = ScrollView(windowContext).apply {
                isFillViewport = false
                addView(group, ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ))
                setPadding(dp(recipe.horizontalPaddingDp), dp(recipe.topPaddingDp),
                    dp(recipe.horizontalPaddingDp), dp(recipe.bottomPaddingDp))
            }
            val panel = object : NativeFloatingPanelSurface(
                windowContext, ui.textDensity.density, recipe, colors,
            ) {
                init { setPanelViewport(viewport) }
            }
            permissionPanel = panel
            NativeFloatingDialogContent(
                view = panel,
                bindWindowAccessibility = { window ->
                    window.accessibilityPaneTitle = getString(R.string.migration_qrcode_permission_denied_title)
                },
                dispose = {
                    settings.close()
                    buttons.remove(settings)
                    buttonLabels.remove(settings)
                    paragraphs.remove(title)
                    paragraphs.remove(message)
                },
            )
        }
        permissionDialog = dialog
        dialog.show()
    }

    private fun textView(role: NativeTypographyRole, context: Context = this) =
        ParagraphView(context, ui.appearance.typography[role], ui.textDensity, ui.fontResolver, colors.onSurface)
            .also { paragraphs[it] = role }

    private fun button(
        label: String,
        filled: Boolean = true,
        context: Context = this,
        action: () -> Unit,
    ): NativeMaterialButtonView = NativeMaterialButtonView(
        context,
        if (filled) ui.appearance.buttons.filled else ui.appearance.buttons.neutralText,
        ui.textDensity,
        ui.fontResolver,
        onClick = action,
    ).apply {
        bind(label, true, colors.buttonPalette)
        buttons += this
        buttonLabels[this] = label
    }

    private fun rebindAppearance() {
        ui = reverbUiEnvironment()
        ui.appearance.backdrops.bindPage(backdrop, colors)
        paragraphs.forEach { (paragraph, role) ->
            paragraph.setTypography(ui.appearance.typography[role], ui.textDensity, ui.fontResolver)
            paragraph.animateTextColor(colors.onSurface)
        }
        buttons.forEach { button ->
            button.bindTypography(ui.textDensity, ui.fontResolver)
            button.bind(buttonLabels.getValue(button), button.isEnabled, colors.buttonPalette)
        }
        scannerGroup?.let { ui.appearance.groupSurfaces.settingsGroup.bind(it, colors) }
        permissionGroup?.let { ui.appearance.groupSurfaces.settingsGroup.bind(it, colors) }
        permissionPanel?.bindSurface(ui.textDensity.density, ui.appearance.modals.floating, colors)
        bindScanProgress(viewModel.state.value.displayText)
    }

    private fun bindScanProgress(text: DisplayText) {
        scanProgress?.let { progress ->
            val counts = text as? DisplayText.ProgressText
            progress.visibility = if (counts == null || counts.totalCount <= 0) View.GONE else View.VISIBLE
            if (counts != null && counts.totalCount > 0) {
                progress.bind(
                    value = counts.scannedCount.toFloat() / counts.totalCount,
                    indicatorColor = colors.primary,
                    trackColor = colors.field,
                    density = ui.textDensity.density,
                    operationId = 0L,
                    terminal = counts.scannedCount >= counts.totalCount,
                )
            }
        }
    }

    private fun openAppSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        } catch (failure: ActivityNotFoundException) {
            Log.e(TAG, failure, "Error opening Android app settings")
        }
    }

    private fun finishWithResult(result: Uri) {
        setResult(RESULT_OK, Intent().apply { data = result })
        finish()
    }

    private fun releaseCamera() {
        if (cameraUseCases.isNotEmpty()) cameraProvider?.unbind(*cameraUseCases.toTypedArray())
        cameraUseCases = emptyList()
    }

    override fun onDestroy() {
        cameraJob?.cancel()
        releaseCamera()
        permissionDialog?.dismiss()
        permissionDialog = null
        buttons.forEach { it.close() }
        buttons.clear()
        buttonLabels.clear()
        paragraphs.clear()
        super.onDestroy()
    }

    private fun dp(value: Int) = dp(value.toFloat())
    private fun dp(value: Float) = (value * resources.displayMetrics.density + 0.5f).toInt()

    private companion object { const val TAG = "QrCodeScannerActivity" }
}
