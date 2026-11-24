package app.smallthings.email.legacy.ui.settings.account

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.ui.AvatarSize
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.settings.bindNativeSettingsPanel
import app.smallthings.email.legacy.ui.settings.createNativeSettingsActionRow
import smallthingz.ui.components.NativeSettingsRow

class AccountAvatarPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : Preference(context, attrs) {
    private var avatar: Avatar? = null
    private var color: Int = 0

    init {
        isPersistent = false
        layoutResource = R.layout.preference_reverb
    }

    fun bindAvatar(avatar: Avatar, color: Int) {
        if (this.avatar != avatar || this.color != color) {
            this.avatar = avatar
            this.color = color
            notifyChanged()
        }
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.itemView.isClickable = false
        holder.itemView.isFocusable = false
        holder.itemView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false

        val container = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
        val binding = (container.tag as? Binding) ?: Binding(
            row = createNativeSettingsActionRow(container),
            avatarView = NativeAvatarView(container.context),
        ).also {
            it.row.setAccessory(it.avatarView)
            container.tag = it
        }
        bindNativeSettingsPanel(container, first = true, last = true)
        binding.row.bind(title = title?.toString().orEmpty())
        binding.row.isFocusable = true
        binding.row.filterTouchesWhenObscured = true
        binding.row.setOnClickListener { holder.itemView.performClick() }
        avatar?.let { binding.avatarView.bind(it, color, AvatarSize.LARGE) }
    }

    private data class Binding(val row: NativeSettingsRow, val avatarView: NativeAvatarView)
}
