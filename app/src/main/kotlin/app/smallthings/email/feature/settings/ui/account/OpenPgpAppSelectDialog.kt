package app.smallthings.email.legacy.ui.settings.account

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.base.ThemeType
import org.openintents.openpgp.util.OpenPgpApi
import org.openintents.openpgp.util.OpenPgpProviderUtil

class OpenPgpAppSelectDialog : BaseActivity(ThemeType.DIALOG) {
    private val accountManager = DI.get<LegacyAccountManager>()
    private var account: LegacyAccount? = null

    public override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_ACCOUNT)?.let { raw ->
            try {
                AccountIdFactory.of(raw)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
        account = id?.let { accountManager.findById(it) }
        if (account == null) finish()
    }

    override fun onStart() {
        super.onStart()
        if (isFinishing || account == null) return
        val manager = supportFragmentManager
        if (manager.findFragmentByTag(FRAG_OPENPGP_SELECT) != null ||
            manager.findFragmentByTag(FRAG_OPENKEYCHAIN_INFO) != null
        ) return

        val providers = eligibleProviderPackages(this)
        when (providers.size) {
            0 -> OpenKeychainInfoFragment().show(manager, FRAG_OPENKEYCHAIN_INFO)
            1 -> onSelectProvider(providers.single())
            else -> OpenPgpAppSelectFragment().show(manager, FRAG_OPENPGP_SELECT)
        }
    }

    fun onSelectProvider(selectedPackage: String?) {
        val current = account
        if (current != null && !isFinishing) {
            account = accountManager.updateSync(current.id) { it.updateOpenPgpProvider(selectedPackage) } ?: current
        }
        finish()
    }

    abstract class ProviderPromptFragment : DialogFragment() {
        private var prompt: AccountCryptoPrompt? = null

        protected fun buildPrompt(title: String, configure: AccountCryptoPrompt.() -> Unit): Dialog {
            val owner = AccountCryptoPrompt(requireActivity(), title) { dismiss() }
            prompt = owner
            return owner.apply(configure).build()
        }

        protected fun installOpenKeychain(market: Intent = marketIntent()) {
            try {
                startActivity(market)
            } catch (_: ActivityNotFoundException) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$OPENKEYCHAIN_PACKAGE")))
            }
        }

        override fun onStop() {
            super.onStop()
            dismissAllowingStateLoss()
        }

        override fun onDismiss(dialog: DialogInterface) {
            super.onDismiss(dialog)
            activity?.takeUnless { it.isChangingConfigurations }?.finish()
        }

        override fun onDestroyView() {
            prompt?.close()
            prompt = null
            super.onDestroyView()
        }
    }

    class OpenPgpAppSelectFragment : ProviderPromptFragment() {
        override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
            val host = requireActivity() as OpenPgpAppSelectDialog
            val manager = host.packageManager
            // Refresh after restoration because providers can change while this activity is stopped.
            val services = manager.queryIntentServices(Intent(OpenPgpApi.SERVICE_INTENT_2), 0)
                .orEmpty().mapNotNull { it.serviceInfo }
                .filter { OpenPgpProviderUtil.isProviderAllowed(it.packageName) }
            return buildPrompt(getString(R.string.account_settings_crypto_app_select_title)) {
                addChoice(
                    getString(R.string.openpgp_list_preference_none),
                    host.getDrawable(R.drawable.ic_action_cancel_launchersize_light),
                    selected = true,
                ) {
                    host.onSelectProvider(null)
                    dismiss()
                }
                for (service in services) {
                    addChoice(service.loadLabel(manager).toString(), service.loadIcon(manager), selected = false) {
                        host.onSelectProvider(service.packageName)
                        dismiss()
                    }
                }
                if (services.isEmpty()) {
                    for (result in manager.queryIntentActivities(marketIntent(), 0)) {
                        val store = result.activityInfo ?: continue
                        val name = store.applicationInfo.loadLabel(manager)
                        val label = getString(R.string.openpgp_install_openkeychain_via, name)
                        addChoice(label, store.loadIcon(manager), selected = false) {
                            installOpenKeychain(marketIntent().setPackage(store.packageName))
                        }
                    }
                }
            }
        }
    }

    class OpenKeychainInfoFragment : ProviderPromptFragment() {
        override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
            buildPrompt(getString(R.string.dialog_openkeychain_info_title)) {
                addMessage(getText(R.string.dialog_openkeychain_info_text), links = false)
                addAction(getString(R.string.cancel_action), primary = false) { dismiss() }
                addAction(getString(R.string.dialog_openkeychain_info_install), primary = true) {
                    dismiss()
                    installOpenKeychain()
                }
            }
    }

    companion object {
        const val FRAG_OPENPGP_SELECT = "openpgp_select"
        const val FRAG_OPENKEYCHAIN_INFO = "openkeychain_info"
        private const val EXTRA_ACCOUNT = "account"
        private const val OPENKEYCHAIN_PACKAGE = "org.sufficientlysecure.keychain"

        private fun marketIntent() = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$OPENKEYCHAIN_PACKAGE"))

        @JvmStatic
        fun eligibleProviderPackages(context: Context): List<String> =
            OpenPgpProviderUtil.getOpenPgpProviderPackages(context).filter(OpenPgpProviderUtil::isProviderAllowed)

        @JvmStatic
        fun startOpenPgpChooserActivity(context: Context, account: LegacyAccount) {
            context.startActivity(Intent(context, OpenPgpAppSelectDialog::class.java).putExtra(EXTRA_ACCOUNT, account.id.toString()))
        }
    }
}
