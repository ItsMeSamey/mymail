package app.smallthings.email.legacy.ui.settings.account

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import androidx.preference.PreferenceDialogFragmentCompat
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.base.R as BaseR

class AutocryptPreferEncryptDialogFragment : PreferenceDialogFragmentCompat() {
    private val preferEncryptPreference: AutocryptPreferEncryptPreference
        get() = preference as AutocryptPreferEncryptPreference

    private var pendingPreferEncrypt = false
    private var prompt: AccountCryptoPrompt? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        pendingPreferEncrypt = savedInstanceState?.getBoolean(STATE_PREFER_ENCRYPT)
            ?: preferEncryptPreference.isPreferEncryptEnabled
        val content = AccountCryptoPrompt(
            requireActivity().window.decorView,
            getString(R.string.dialog_autocrypt_mutual_title),
            Runnable { dismiss() },
        )
        prompt = content
        content.addMessage(getText(R.string.dialog_autocrypt_mutual_description_1), false)
        content.addToggle(getString(R.string.dialog_autocrypt_mutual_description_2), pendingPreferEncrypt) {
            pendingPreferEncrypt = it
        }
        content.addMessage(getText(R.string.dialog_autocrypt_mutual_learn_more), true)
        content.addAction(getString(BaseR.string.cancel_action), false) {
            onClick(content.dialog, DialogInterface.BUTTON_NEGATIVE)
            dismiss()
        }
        content.addAction(getString(BaseR.string.okay_action), true) {
            onClick(content.dialog, DialogInterface.BUTTON_POSITIVE)
            dismiss()
        }
        return content.build()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_PREFER_ENCRYPT, pendingPreferEncrypt)
    }

    override fun onDialogClosed(positiveResult: Boolean) {
        if (positiveResult) {
            preferEncryptPreference.setPreferEncryptEnabled(pendingPreferEncrypt)
        }
    }

    override fun onDestroyView() {
        prompt?.close()
        prompt = null
        super.onDestroyView()
    }

    private companion object {
        const val STATE_PREFER_ENCRYPT = "account_crypto_prefer_encrypt"
    }
}
