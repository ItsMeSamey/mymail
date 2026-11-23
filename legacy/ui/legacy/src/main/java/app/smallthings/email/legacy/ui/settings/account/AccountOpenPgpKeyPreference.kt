package app.smallthings.email.legacy.ui.settings.account

import android.content.Context
import android.util.AttributeSet
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.settings.general.bindNative
import org.openintents.openpgp.util.OpenPgpKeyPreference

/** Keeps provider-owned key selection/results while replacing only the app-owned preference row. */
class AccountOpenPgpKeyPreference(context: Context, attrs: AttributeSet?) : OpenPgpKeyPreference(context, attrs) {
    init { layoutResource = R.layout.preference_reverb }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        bindNative(holder, this, forceAction = true)
    }
}
