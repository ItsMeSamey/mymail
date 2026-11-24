package app.smallthings.email.visual

import android.content.ComponentName
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.view.descendants
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOption
import app.smallthings.email.compat.feature.account.setup.R as SetupR
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract as Folders
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersScreen
import app.smallthings.email.core.common.provider.BrandNameProvider
import app.smallthings.email.compat.feature.account.server.certificate.R as CertR
import app.smallthings.email.compat.feature.account.server.certificate.domain.entity.FormattedServerCertificateError
import app.smallthings.email.compat.feature.account.server.certificate.domain.entity.ServerCertificateProperties
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract as Certificate
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorScreen
import app.smallthings.email.compat.feature.settings.import.ui.PasswordPromptDialogFragment
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import okio.ByteString.Companion.toByteString
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.text.view.ParagraphView

@RunWith(AndroidJUnit4::class)
class SetupModalCaptureTest {
    @Test
    fun captureSetupModal() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "synthetic-renderer")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        val id = args.getString("visualFixture")
        check(id in setOf("setup-certificate", "setup-password", "setup-folder-choices"))
        VisualFixtureAdapter.assertEmptyFixture(context)
        IsolatedVisualDisplay.runIfRequested {
            val owner = IsolatedVisualDisplay.startActivity(Intent().apply {
                component = ComponentName(context.packageName, "app.smallthings.email.visual.VisualFixtureActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }) as FragmentActivity
            val capture = WindowCapture(instrumentation) { VisualFixtureAdapter.assertEmptyFixture(context) }
            try {
                when (id) {
                    "setup-password" -> password(owner, capture)
                    "setup-certificate" -> certificate(owner, capture)
                    else -> folderChoices(owner, capture)
                }
            } finally {
                capture.onMain { owner.finish() }
            }
        }
    }

    private fun password(owner: FragmentActivity, capture: WindowCapture) {
        val fragment = capture.onMain {
            val target = Fragment()
            owner.supportFragmentManager.beginTransaction().add(target, "empty-result-target").commitNow()
            PasswordPromptDialogFragment.create("synthetic", "Visual Mail", true, "imap.example.invalid",
                true, "smtp.example.invalid", target, 1).also { it.showNow(owner.supportFragmentManager, "password") }
        }
        try {
            val dialog = capture.onMain { fragment.requireDialog() }
            val decor = checkNotNull(dialog.window).decorView as ViewGroup
            fun verifyBlank(count: Int) = capture.onMain {
                val fields = decor.descendants.filterIsInstance<EditText>().toList()
                check(fields.all { it.text.isNullOrEmpty() })
                decor.hasWindowFocus() && fields.count { visible(it) } == count
            }
            await { verifyBlank(1) }
            val secure = capture.onMain { checkNotNull(dialog.window).attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 }
            if (!secure) capture.captureDialog(owner, dialog, "setup-password")
            capture.onMain {
                val toggle = decor.descendants.filterIsInstance<NativeToggleRow>().single { visible(it) }
                IsolatedVisualDisplay.beforeLocalInput(owner, decor)
                check(toggle.performClick())
            }
            await { verifyBlank(2) }
            if (!secure) capture.captureDialog(owner, dialog, "setup-password-separate")
        } finally {
            capture.onMain { fragment.dismissNow() }
        }
    }

    private fun certificate(owner: FragmentActivity, capture: WindowCapture) {
        val model = object : Certificate.ViewModel {
            override val state = MutableStateFlow(Certificate.State(certificateError = FormattedServerCertificateError(
                "imap.example.invalid", ServerCertificateProperties(listOf("imap.example.invalid"), "Jan 1, 2025",
                    "Jan 1, 2026", "CN=imap.example.invalid", "CN=Visual test issuer",
                    ByteArray(20).toByteString(), ByteArray(32).toByteString(), ByteArray(64).toByteString()),
            )))
            override val effect = MutableSharedFlow<Certificate.Effect>()
            override fun event(event: Certificate.Event) {
                check(event == Certificate.Event.OnShowAdvancedClicked)
                state.value = state.value.copy(isShowServerCertificate = true)
            }
        }
        val before = capture.onMain { WindowInspector.getGlobalWindowViews().toList() }
        capture.onMain {
            owner.setContentView(ServerCertificateErrorScreen(owner, owner, { error("Unexpected trust action") },
                { error("Unexpected navigation") }, model))
        }
        try {
            val decor = newWindow(owner, capture, before)
            val advancedLabel = owner.getString(CertR.string.account_server_certificate_button_advanced)
            fun button(label: String) = decor.descendants.filterIsInstance<NativeMaterialButtonView>()
                .singleOrNull { b -> visible(b) && b.descendants.filterIsInstance<ParagraphView>().any { it.getText() == label } }
            await { capture.onMain { button(advancedLabel) != null } }
            capture.captureViewWindow(owner, decor, "setup-certificate")
            capture.onMain {
                IsolatedVisualDisplay.beforeLocalInput(owner, decor)
                check(checkNotNull(button(advancedLabel)).performClick())
            }
            val acceptLabel = owner.getString(CertR.string.account_server_certificate_button_continue)
            await { capture.onMain { model.state.value.isShowServerCertificate && button(acceptLabel) != null &&
                decor.descendants.filterIsInstance<ParagraphView>().any { it.getText() == "CN=Visual test issuer" } } }
            capture.captureViewWindow(owner, decor, "setup-certificate-advanced")
        } finally {
            capture.onMain { owner.setContentView(FrameLayout(owner)) }
        }
    }

    private fun folderChoices(owner: FragmentActivity, capture: WindowCapture) {
        val automatic = SpecialFolderOption.None(isAutomatic = true)
        val none = SpecialFolderOption.None()
        val form = Folders.FormState(archiveSpecialFolderOptions = listOf(automatic, none),
            selectedArchiveSpecialFolderOption = automatic, draftsSpecialFolderOptions = listOf(automatic))
        val model = object : Folders.ViewModel {
            override val state = MutableStateFlow(Folders.State(formState = form, isManualSetup = true, isLoading = false))
            override val effect = MutableSharedFlow<Folders.Effect>()
            override fun event(event: Folders.Event) {
                if (event == Folders.Event.LoadSpecialFolderOptions) return
                check(event == Folders.FormEvent.ArchiveFolderChanged(none))
                state.value = state.value.copy(formState = form.copy(selectedArchiveSpecialFolderOption = none))
            }
        }
        val brand = object : BrandNameProvider { override val brandName = "Email" }
        capture.onMain { owner.setContentView(SpecialFoldersScreen(owner, owner, {}, {}, model, brand)) }
        try {
            val root = owner.window.decorView as ViewGroup
            fun dropdown() = root.descendants.filterIsInstance<NativeDropdown<*>>().singleOrNull { visible(it) }
            await { capture.onMain { root.hasWindowFocus() && dropdown() != null } }
            val before = capture.onMain { WindowInspector.getGlobalWindowViews().toList() }
            capture.onMain {
                IsolatedVisualDisplay.beforeLocalInput(owner, root)
                check(checkNotNull(dropdown()).performClick())
            }
            val popup = newWindow(owner, capture, before)
            capture.captureViewWindow(owner, popup, "setup-folder-choices")
            capture.onMain {
                val label = owner.getString(SetupR.string.account_setup_special_folders_folder_none)
                val option = popup.descendants.filterIsInstance<ParagraphView>().single { it.getText() == label }
                IsolatedVisualDisplay.beforeLocalInput(owner, popup)
                check((option.parent as View).performClick())
            }
            await { capture.onMain { !popup.isAttachedToWindow && model.state.value.formState.selectedArchiveSpecialFolderOption == none } }
        } finally {
            capture.onMain { owner.setContentView(FrameLayout(owner)) }
        }
    }

    private fun newWindow(owner: FragmentActivity, capture: WindowCapture, before: List<View>): ViewGroup {
        var window: ViewGroup? = null
        await {
            window = capture.onMain { WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
                .singleOrNull { d -> before.none { it === d } && d.context.packageName == owner.packageName &&
                    d.display?.displayId == owner.display?.displayId && d.hasWindowFocus() } }
            window != null
        }
        return checkNotNull(window)
    }

    private fun visible(view: View) = view.isShown && view.getGlobalVisibleRect(Rect())

    private fun await(condition: () -> Boolean) {
        val timeout = SystemClock.uptimeMillis() + 7_000
        while (SystemClock.uptimeMillis() < timeout) {
            if (condition()) return
            SystemClock.sleep(40)
        }
        error("The expected state did not appear in the owned setup window.")
    }
}
