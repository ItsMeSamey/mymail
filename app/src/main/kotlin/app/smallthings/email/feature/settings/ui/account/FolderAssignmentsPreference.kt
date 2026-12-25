package app.smallthings.email.legacy.ui.settings.account

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.base.ThemeType
import app.smallthings.email.legacy.ui.settings.general.ReverbDropdownPreference
import app.smallthings.email.legacy.ui.settings.general.ReverbPreferenceContent
import app.smallthings.email.legacy.ui.settings.general.bindDisclosureHeaderEdges
import app.smallthings.email.legacy.ui.settings.general.bindNative
import app.smallthings.email.legacy.ui.settings.general.reverbDropdownOwner
import kotlin.math.abs
import kotlin.math.roundToInt
import org.openintents.openpgp.util.OpenPgpApi
import org.openintents.openpgp.util.OpenPgpProviderUtil

/**
 * The adapter owns one stable row. Its nested preferences retain their AndroidX identities while the
 * shipped expansion measures and clips the two Reverb fields. The following folders move by layout.
 */
class FolderAssignmentsPreference(context: Context, attrs: AttributeSet) : PreferenceGroup(context, attrs) {
    private var target: FolderAssignmentFields? = null
    private var mounted: FolderAssignmentReveal? = null
    private var header: PreferenceViewHolder? = null
    private var first = true
    private var last = true

    init { layoutResource = R.layout.preference_folder_assignments }

    override fun isOnSameScreenAsChildren() = false

    internal fun present(selector: ReverbDropdownPreference, destination: FolderListPreference?) {
        target = destination?.let { FolderAssignmentFields(selector, it) }
        mounted?.present(target)
        updateHeaderEdges()
    }

    internal fun bindEdges(first: Boolean, last: Boolean) {
        this.first = first
        this.last = last
        updateHeaderEdges()
    }

    private fun updateHeaderEdges() {
        header?.let { bindDisclosureHeaderEdges(it, first, last, target != null || mounted?.hasContent == true) }
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        bindNative(holder, this)
        val container = holder.findViewById(R.id.folder_assignment_expansion) as FrameLayout
        val owner = holder.reverbDropdownOwner() ?: return release(holder)
        val old = mounted
        if (old != null && old.parent === container && old.dropdowns === owner) {
            // Preference.onBindViewHolder reapplies its enabled state to all descendants.
            old.updateAdmission()
            return
        }
        release()
        header = holder
        FolderAssignmentReveal(context, owner, target, ::updateHeaderEdges).also {
            mounted = it
            container.addView(it, FrameLayout.LayoutParams(-1, -2))
        }
    }

    internal fun release(holder: PreferenceViewHolder? = null) {
        val current = mounted ?: return
        val container = current.parent as? FrameLayout
        if (holder != null && holder.itemView !== container?.parent) return
        mounted = null
        header = null
        current.close()
        container?.removeView(current)
    }
}

internal data class FolderAssignmentFields(val selector: ReverbDropdownPreference, val destination: FolderListPreference)

internal class FolderAssignmentReveal(
    context: Context,
    val dropdowns: ReverbDropdownOwner,
    initial: FolderAssignmentFields?,
    private val contentRetired: () -> Unit,
) : FrameLayout(context), DefaultLifecycleObserver, AutoCloseable {
    private var target = initial
    private var lifecycle: Lifecycle? = null
    private var closed = false
    private var progress = if (initial == null) 0f else 1f
    private var animator: ValueAnimator? = null
    private var fields: Fields? = null
    val content: View? get() = fields
    val hasContent get() = fields != null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        initial?.let(::mount)
    }

    private fun mount(model: FolderAssignmentFields) {
        val body = fields ?: Fields(context, dropdowns, contentRetired).also {
            fields = it
            addView(it, LayoutParams(-1, -2))
        }
        body.bind(model)
        body.alpha = progress
    }

    fun present(model: FolderAssignmentFields?) {
        if (closed) return
        val wasOpen = target != null
        target = model
        if (model != null) mount(model) else if (wasOpen) fields?.retireInput()
        if (wasOpen == (model != null)) return
        cancelAnimation()
        val end = if (model != null) 1f else 0f
        if (!isLaidOut || lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != true ||
            !ValueAnimator.areAnimatorsEnabled() || progress == end) {
            settle()
            return
        }
        val next = ValueAnimator.ofFloat(progress, end)
        animator = next
        next.duration = (220 * abs(end - progress)).roundToInt().toLong()
        next.addUpdateListener { applyProgress(it.animatedValue as Float) }
        next.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (animator === animation) settle()
            }
        })
        next.start()
    }

    private fun cancelAnimation() {
        val previous = animator
        animator = null
        previous?.cancel()
    }

    private fun applyProgress(value: Float) {
        progress = value
        fields?.alpha = value
        requestLayout()
    }

    private fun settle() {
        cancelAnimation()
        applyProgress(if (target == null) 0f else 1f)
        if (target == null) fields?.let { body ->
            fields = null
            removeView(body)
            body.close()
        }
        updateAdmission()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        setMeasuredDimension(measuredWidth, (measuredHeight * progress).roundToInt())
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        updateAdmission()
    }

    fun updateAdmission() {
        val body = fields ?: return
        body.admit(target != null && isAttachedToWindow && lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true &&
            height > 0 && height == body.height && progress == 1f)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (closed) return
        lifecycle = findViewTreeLifecycleOwner()?.lifecycle
        lifecycle?.addObserver(this)
        updateAdmission()
    }

    override fun onStart(owner: LifecycleOwner) {
        updateAdmission()
    }

    override fun onStop(owner: LifecycleOwner) {
        settle()
        fields?.admit(false)
    }

    override fun onDestroy(owner: LifecycleOwner) = close()

    override fun onDetachedFromWindow() {
        lifecycle?.removeObserver(this)
        lifecycle = null
        settle()
        fields?.admit(false)
        super.onDetachedFromWindow()
    }

    override fun close() {
        if (closed) return
        closed = true
        lifecycle?.removeObserver(this)
        lifecycle = null
        target = null
        settle()
    }

    private data class FieldBinding(
        val field: ReverbDropdownPreference,
        val revision: Any?,
        val value: String?,
        val enabled: Boolean,
        val entries: Array<out CharSequence>?,
    )

    private class Fields(
        context: Context,
        private val owner: ReverbDropdownOwner,
        private val contentRetired: () -> Unit,
    ) : LinearLayout(context), AutoCloseable {
        private val selector = ReverbPreferenceContent(context, this)
        private val destination = ReverbPreferenceContent(context, this)
        private var selectorBinding: FieldBinding? = null
        private var destinationBinding: FieldBinding? = null

        init {
            orientation = VERTICAL
            admit(false)
            addView(selector, LayoutParams(-1, -2))
            addView(destination, LayoutParams(-1, -2))
            selector.bindEdges(first = false, last = false)
            destination.bindEdges(first = false, last = true, appendGap = false)
        }

        fun admit(value: Boolean) {
            selector.choiceInputAllowed = value
            destination.choiceInputAllowed = value
            importantForAccessibility = if (value) IMPORTANT_FOR_ACCESSIBILITY_NO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            descendantFocusability = if (value) FOCUS_AFTER_DESCENDANTS else FOCUS_BLOCK_DESCENDANTS
        }

        fun bind(fields: FolderAssignmentFields) {
            selectorBinding = bindField(selector, fields.selector, selectorBinding)
            destinationBinding = bindField(destination, fields.destination, destinationBinding)
        }

        // The group receives aggregate account updates. Rebuild option labels only for a changed field.
        private fun bindField(
            row: ReverbPreferenceContent,
            field: ReverbDropdownPreference,
            previous: FieldBinding?,
        ): FieldBinding {
            val next = FieldBinding(field, field.boundChoiceVersion, field.value, field.isEnabled, field.entries)
            if (next != previous) {
                row.bind(field, false, owner)
            }
            return next
        }

        fun retireInput() {
            admit(false)
            cancelPendingInputEvents()
            clearFocus()
            selectorBinding = null
            destinationBinding = null
            selector.retireDropdownForExit()
            destination.retireDropdownForExit()
        }

        override fun close() {
            selector.unbind()
            destination.unbind()
            contentRetired()
        }
    }
}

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
