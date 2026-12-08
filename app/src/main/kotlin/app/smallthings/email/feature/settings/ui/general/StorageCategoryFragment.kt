package app.smallthings.email.legacy.ui.settings.general

import android.annotation.SuppressLint
import android.content.Context
import android.content.DialogInterface
import android.os.Bundle
import android.view.View
import android.view.ViewTreeObserver
import android.animation.ValueAnimator
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.core.os.bundleOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.CheckBoxPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceViewHolder
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.android.R
import app.smallthings.email.core.preference.network.NetworkSettingsPreferenceManager
import app.smallthings.email.core.ui.theme.api.nativePageBackground
import app.smallthings.email.legacy.fragment.NativeLegacyDialogSheet
import app.smallthings.email.legacy.view.ReaderImageStore
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.smallthingz.ui.NativeStorageCategory

class StorageCategoryFragment : PreferenceFragmentCompat() {
    private val manager: LocalStorageManager by inject()
    private val settings: GeneralSettingsDataStore by inject()
    private val network: NetworkSettingsPreferenceManager by inject()
    private val model by lazy { ViewModelProvider(this)[StorageCategoryModel::class.java] }
    private val category by lazy { StorageCategory.valueOf(requireNotNull(requireArguments().getString(CATEGORY))) }
    private val groupId get() = requireArguments().getString(GROUP_ID)
    private var sheet: NativeLegacyDialogSheet? = null
    private lateinit var usage: Preference
    private lateinit var policy: PortableChoicePreference
    private lateinit var policyNote: Preference
    private lateinit var feedback: Preference
    private lateinit var refresh: Preference
    private lateinit var selection: Preference
    private lateinit var remove: Preference
    private lateinit var items: PreferenceCategory
    private lateinit var status: Preference
    private lateinit var paging: Preference
    private val itemRows = mutableMapOf<String, StorageItemPreference>()
    private var lastItems: List<StorageItem>? = null
    private var lastSelecting = false
    private var lastSelection = emptySet<String>()
    private var lastRemoving = false
    private var lastRemoval: RemovalResult? = null
    private val back = object : OnBackPressedCallback(false), ViewTreeObserver.OnWindowFocusChangeListener {
        private var tracking = false
        private var target: View? = null
        private var selection: Set<String>? = null
        private var originalX = 0f
        private var originalAlpha = 1f

        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            clearPreview()
            tracking = true
            val root = view?.takeIf { it.isAttachedToWindow && it.isShown && it.hasWindowFocus() } ?: return
            target = root
            selection = model.state.value.selected
            originalX = root.translationX
            originalAlpha = root.alpha
            root.viewTreeObserver.addOnWindowFocusChangeListener(this)
            handleOnBackProgressed(backEvent)
        }

        private fun current() = target != null && target === view && target?.isShown == true &&
            target?.hasWindowFocus() == true && isEnabled && selection == model.state.value.selected

        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            if (!current()) {
                clearPreview()
                return
            }
            if (!ValueAnimator.areAnimatorsEnabled()) return
            val root = target ?: return
            val progress = backEvent.progress.coerceIn(0f, 1f)
            val direction = if (backEvent.swipeEdge == BackEventCompat.EDGE_LEFT) 1 else -1
            root.translationX = originalX + direction * 32f * root.resources.displayMetrics.density * progress
            root.alpha = originalAlpha * (1f - .25f * progress)
        }

        fun clearPreview() {
            target?.let { root ->
                if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnWindowFocusChangeListener(this)
                root.translationX = originalX
                root.alpha = originalAlpha
            }
            target = null
            selection = null
        }

        override fun onWindowFocusChanged(hasFocus: Boolean) {
            if (!hasFocus) clearPreview()
        }

        override fun handleOnBackCancelled() {
            clearPreview()
            tracking = false
        }

        override fun handleOnBackPressed() {
            val deliver = !tracking || current()
            handleOnBackCancelled()
            if (deliver) leaveSelection()
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val screen = preferenceManager.createPreferenceScreen(requireContext())
        preferenceScreen = screen
        usage = screen.row("storage_detail_usage", getString(R.string.storage_usage_label))
        if (groupId == ProtectedStorageFiles.CACHE || groupId == ProtectedStorageFiles.DATA) {
            val explanation = if (groupId == ProtectedStorageFiles.CACHE) R.string.storage_cache_group_explanation
                else R.string.storage_group_explanation
            screen.row("storage_detail_description", getString(explanation))
        }
        policyNote = screen.row("storage_detail_policy_info", "")
        val options = category.choices(requireContext())
        policy = PortableChoicePreference(requireContext()).apply {
            key = category.policyKey
            isPersistent = false
            title = getString(category.policyLabel)
            entries = options.map { requireContext().limitLabel(it) }.toTypedArray()
            entryValues = options.map { it.toString() }.toTypedArray()
            setOnPreferenceChangeListener { _, value ->
                if (isResumed) changePolicy(value as String)
                // Rebind from the settings owner, including after failed admission.
                false
            }
            screen.addPreference(this)
        }
        feedback = screen.row("storage_detail_feedback", "").apply { isVisible = false }
        refresh = screen.row("storage_detail_refresh", getString(R.string.email_storage_refresh)) {
            val rows = listRows(model.state.value)
            if (rows.retryUsage) model.measure(manager, category, groupId)
            else if (rows.refresh) load()
        }
        selection = screen.row("storage_detail_select", getString(R.string.storage_select)) {
            val rows = listRows(model.state.value)
            if (rows.itemsEnabled && rows.cancelSelection) leaveSelection()
            else if (rows.itemsEnabled && rows.select) model.select()
        }
        remove = screen.row("storage_detail_remove", getString(R.string.storage_remove)) { confirmRemoval() }
        items = ReverbPreferenceCategory(requireContext()).apply {
            key = "storage_detail_items"
            title = getString(R.string.storage_files)
            screen.addPreference(this)
        }
        status = screen.row("storage_detail_status", "")
        paging = screen.row("storage_detail_page", getString(R.string.storage_more)) {
            when (listRows(model.state.value).page) {
                NativeStorageCategory.Page.More, NativeStorageCategory.Page.RetryMore ->
                    model.readPage(manager, category, more = true, groupId = groupId)
                NativeStorageCategory.Page.RetryFirst -> model.readPage(manager, category, more = false, groupId = groupId)
                NativeStorageCategory.Page.Hidden -> Unit
            }
        }
        itemRows.clear()
        lastItems = null
        render(model.state.value)
    }

    private fun PreferenceGroup.row(id: String, label: String, action: (() -> Unit)? = null): ReverbActionPreference =
        ReverbActionPreference(requireContext()).also { row ->
            row.key = id
            row.isPersistent = false
            row.title = label
            row.isSelectable = action != null
            if (action != null) row.setOnPreferenceClickListener { if (isResumed) action()
                true }
            addPreference(row)
        }

    @SuppressLint("RestrictedApi")
    override fun onCreateAdapter(preferenceScreen: PreferenceScreen): RecyclerView.Adapter<*> =
        object : PreferenceGroupAdapter(preferenceScreen) {
            override fun onBindViewHolder(holder: PreferenceViewHolder, position: Int) {
                super.onBindViewHolder(holder, position)
                val item = getItem(position)
                val first = position == 0 || getItem(position - 1)?.parent !== item?.parent || getItem(position - 1) is PreferenceCategory
                val last = position + 1 == itemCount || getItem(position + 1)?.parent !== item?.parent || getItem(position + 1) is PreferenceCategory
                if (item is PortableChoicePreference) item.bindEdges(first, last)
                else bindNativePreferenceEdges(holder, first, last)
            }

            override fun onViewRecycled(holder: PreferenceViewHolder) {
                holder.releaseCachedPreferenceDropdown()
                super.onViewRecycled(holder)
            }
        }

    override fun onDisplayPreferenceDialog(preference: Preference) {
        if (preference !== policy) super.onDisplayPreferenceDialog(preference)
    }

    override fun onResume() {
        super.onResume()
        requireActivity().title = requireArguments().getString(GROUP_TITLE) ?: getString(category.titleRes)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val owner = viewLifecycleOwner
        super.onViewCreated(view, savedInstanceState)
        // Loading and selection replace several rows together. Keep their text at final positions.
        listView.itemAnimator = null
        view.background = view.context.nativePageBackground()
        requireActivity().onBackPressedDispatcher.addCallback(owner, back)
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { model.state.collectLatest { state -> waitForClosedMenu(); render(state) } }
                launch { network.getConfigFlow().collectLatest { waitForClosedMenu(); bindUsage(model.state.value) } }
            }
        }
        val images = ReaderImageStore.from(requireContext().applicationContext).cacheRevisions
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                combine(images, StorageQuotaMaintenance.revisions) { image, mail -> image to mail }.collect {
                    if (!model.state.value.selecting) load()
                }
            }
        }
    }

    private fun load() = model.load(manager, category, groupId)

    private fun leaveSelection() {
        if (model.state.value.removing) return
        model.cancelSelection()
        load()
    }

    private fun bindUsage(state: StorageCategoryState) {
        val group = groupId != null
        val bytes = if (group) state.group?.bytes else state.usage?.categories?.get(category)
        val eligible = state.usage?.eligibleBytes?.get(category)
        val raw = if (group) null else settings.getString(category.policyKey, null)
        val frame = NativeStorageCategory.usage(
            group = group, hasReading = state.usage != null || state.group != null, measuring = state.measuring,
            failed = state.usageFailed, bytes = bytes, hasEligible = eligible != null, warning = category.warningOnly,
            target = category.targetsCopies, limitMiB = raw?.toIntOrNull(),
        )
        val used = when (frame.size) {
            NativeStorageCategory.Size.Calculating -> getString(R.string.email_storage_calculating)
            NativeStorageCategory.Size.Unknown -> getString(R.string.email_storage_unavailable)
            NativeStorageCategory.Size.Known -> requireContext().storageSize(bytes)
        }
        usage.summary = listOfNotNull(
            used,
            if (frame.eligible) getString(R.string.storage_eligible_size, requireContext().storageSize(eligible)) else null,
            if (frame.failed) getString(R.string.storage_usage_error) else null,
        ).joinToString("\n")
        policy.isVisible = frame.policy
        if (frame.policy) policy.value = raw
        val explanation = if (frame.targetNote) getString(R.string.storage_target_explanation) else null
        val status = when {
            frame.unavailableLimit -> getString(R.string.email_storage_unavailable)
            frame.aboveWarning -> getString(R.string.storage_above_warning)
            else -> null
        }
        policyNote.title = status ?: explanation
        policyNote.summary = explanation.takeIf { status != null }
        policyNote.isVisible = policyNote.title != null
    }

    private fun listRows(state: StorageCategoryState) = NativeStorageCategory.rows(
        group = groupId != null, warning = category.warningOnly, hasItems = state.items.isNotEmpty(),
        hasRemovable = state.items.any { it.removable }, selecting = state.selecting,
        hasSelection = state.selected.isNotEmpty(), removing = state.removing, loading = state.loading,
        listFailed = state.listFailed, failedMore = state.failedMore, hasNext = state.next != null,
        usageFailed = state.usageFailed,
    )

    /** The wheel publishes its choice before it removes its overlay. Keep the anchor and its siblings
     * in place until the menu has closed and Android has finished the corresponding layout pass. */
    private suspend fun waitForClosedMenu() {
        if (!policy.isExpanded) return
        val root = requireView()
        suspendCancellableCoroutine { continuation ->
            val tree = root.viewTreeObserver
            val listener = object : ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    if (policy.isExpanded) return
                    if (tree.isAlive) tree.removeOnGlobalLayoutListener(this)
                    root.post { if (continuation.isActive) continuation.resume(Unit) }
                }
            }
            tree.addOnGlobalLayoutListener(listener)
            continuation.invokeOnCancellation { if (tree.isAlive) tree.removeOnGlobalLayoutListener(listener) }
        }
    }

    private fun changePolicy(value: String) {
        val accepted = try {
            if (settings.getString(category.policyKey, null) == policy.value) {
                settings.putString(category.policyKey, value)
                settings.getString(category.policyKey, null) == value
            } else false
        } catch (_: Exception) {
            false
        }
        viewLifecycleOwner.lifecycleScope.launch {
            waitForClosedMenu()
            bindUsage(model.state.value)
            val failure = getString(R.string.storage_setting_failed)
            if (accepted) {
                if (feedback.title == failure) feedback.isVisible = false
                view?.announceForAccessibility(getString(R.string.storage_setting_applied, getString(category.policyLabel),
                    requireContext().limitLabel(value.toInt())))
            } else {
                showFeedback(failure)
            }
            load()
        }
    }

    private fun showFeedback(message: String) {
        feedback.title = message
        feedback.isVisible = true
        view?.announceForAccessibility(message)
    }

    private fun render(state: StorageCategoryState) {
        val context = requireContext()
        bindUsage(state)
        val rows = listRows(state)
        back.isEnabled = rows.cancelSelection
        selection.isVisible = rows.select || rows.cancelSelection
        selection.isEnabled = rows.itemsEnabled
        selection.title = getString(if (rows.cancelSelection) R.string.storage_cancel_selection else R.string.storage_select)
        remove.isVisible = rows.remove
        remove.title = resources.getQuantityString(R.plurals.storage_remove_count, state.selected.size, state.selected.size)
        policy.isEnabled = rows.editPolicy
        refresh.isEnabled = rows.refresh || rows.retryUsage

        val changedItems = lastItems !== state.items
        if (changedItems) {
            val keep = state.items.mapTo(mutableSetOf()) { it.id }
            itemRows.keys.filterNot { it in keep }.forEach { id ->
                items.removePreference(requireNotNull(itemRows.remove(id)))
            }
            lastItems = state.items
        }
        if (changedItems || lastSelecting != state.selecting || lastRemoving != state.removing) {
            state.items.forEachIndexed { index, item ->
                val row = itemRows.getOrPut(item.id) {
                    StorageItemPreference(context) { id, offered -> if (isResumed) activate(id, offered) }.also {
                        it.key = "item:" + item.id
                        items.addPreference(it)
                    }
                }
                // Keep the selected mark visible during removal, but disable input. Activation
                // below checks the live removing state rather than admitting the displayed mode.
                row.bindItem(item, index, itemAction(item, state.selecting, removing = false))
                row.isEnabled = rows.itemsEnabled
                row.isChecked = item.id in state.selected
            }
        } else if (lastSelection != state.selected) {
            (lastSelection - state.selected).forEach { itemRows[it]?.isChecked = false }
            (state.selected - lastSelection).forEach { itemRows[it]?.isChecked = true }
        }
        lastSelecting = state.selecting
        lastSelection = state.selected
        lastRemoving = state.removing
        val info = when (rows.status) {
            NativeStorageCategory.Status.Listed -> null
            NativeStorageCategory.Status.Removing -> R.string.storage_removing
            NativeStorageCategory.Status.Loading -> R.string.email_storage_calculating
            NativeStorageCategory.Status.Failed -> R.string.storage_list_error
            NativeStorageCategory.Status.Aggregate -> R.string.storage_aggregate_only
            NativeStorageCategory.Status.Empty -> R.string.storage_empty
        }
        status.isVisible = info != null
        if (info != null) status.title = getString(info)
        paging.isVisible = rows.page != NativeStorageCategory.Page.Hidden
        paging.title = getString(when (rows.page) {
            NativeStorageCategory.Page.RetryFirst, NativeStorageCategory.Page.RetryMore -> R.string.storage_retry
            else -> R.string.storage_more
        })
        state.result?.takeIf { it !== lastRemoval }?.let { result ->
            lastRemoval = result
            val success = resources.getQuantityString(R.plurals.storage_removed_count, result.removed, result.removed)
            val skipped = resources.getQuantityString(R.plurals.storage_skipped_count, result.skipped, result.skipped)
            showFeedback(listOfNotNull(success.takeIf { result.removed > 0 }, skipped.takeIf { result.skipped > 0 }).joinToString(" · "))
        }
    }

    private fun itemAction(item: StorageItem, selecting: Boolean, removing: Boolean) =
        NativeStorageCategory.item(groupId != null, selecting, removing, item.removable, item.browsable)

    private fun activate(id: String, offered: NativeStorageCategory.Item) {
        val state = model.state.value
        val item = state.items.firstOrNull { it.id == id } ?: return
        if (itemAction(item, state.selecting, state.removing) != offered) return
        when (offered) {
            NativeStorageCategory.Item.Disabled -> Unit
            NativeStorageCategory.Item.Inspect -> inspect(item)
            NativeStorageCategory.Item.Browse -> (activity as? GeneralSettingsActivity)?.openStorageCategory(category, item)
            NativeStorageCategory.Item.Select -> model.select(item.id)
        }
    }

    private fun inspect(item: StorageItem) {
        val detail = listOfNotNull(requireContext().storageSize(item.bytes), item.detail,
            getString(if (item.removable) R.string.storage_item_removable else R.string.storage_item_protected),
        ).joinToString("\n\n")
        showSheet(item.label, detail, getString(R.string.storage_select_item).takeIf { item.removable },
            destructive = false) { model.select(item.id) }
    }

    private fun confirmRemoval() {
        val selected = model.state.value.selected.toSet()
        if (selected.isEmpty()) return
        val title = resources.getQuantityString(R.plurals.storage_remove_count, selected.size, selected.size)
        val explanation = getString(when (category) {
            StorageCategory.OTHER_CACHE -> R.string.storage_remove_temp_explanation
            StorageCategory.RENDERED_MESSAGES -> R.string.storage_remove_rendered
            StorageCategory.REMOTE_IMAGES -> R.string.storage_remove_images_explanation
            else -> R.string.storage_remove_explanation
        })
        showSheet(title, explanation, getString(R.string.storage_remove), destructive = true) {
            model.remove(manager, category, selected, groupId)
        }
    }

    private fun showSheet(title: String, detail: String, confirm: String?, destructive: Boolean, action: () -> Unit) {
        if (sheet != null || !isResumed) return
        val modal = NativeLegacyDialogSheet.confirmation(requireActivity(), title, detail, confirm,
            getString(if (confirm == null) android.R.string.ok else android.R.string.cancel), destructive,
            { button ->
                closeSheet()
                if (button == DialogInterface.BUTTON_POSITIVE && isResumed) action()
            }, { closeSheet() })
        sheet = modal
        modal.dialog.setOnDismissListener {
            if (sheet === modal) sheet = null
            modal.close()
        }
        modal.setOwnerResumed(true)
        modal.dialog.show()
    }

    private fun closeSheet() {
        sheet?.let {
            sheet = null
            it.dialog.dismiss()
            it.close()
        }
    }

    override fun onPause() {
        back.clearPreview()
        closeSheet()
        super.onPause()
    }

    companion object {
        private const val CATEGORY = "storageCategory"
        private const val GROUP_ID = "storageGroup"
        private const val GROUP_TITLE = "storageGroupTitle"
        internal fun create(category: StorageCategory, group: StorageItem? = null) = StorageCategoryFragment().also {
            it.arguments = bundleOf(CATEGORY to category.name, GROUP_ID to group?.id, GROUP_TITLE to group?.label)
        }
    }
}

/** The RecyclerView creates only the visible native action/checkbox controls. */
private class StorageItemPreference(context: Context, val activated: (String, NativeStorageCategory.Item) -> Unit) :
    CheckBoxPreference(context) {
    private var item: StorageItem? = null
    private var action = NativeStorageCategory.Item.Disabled
    init {
        layoutResource = R.layout.preference_reverb
        isPersistent = false
    }
    fun bindItem(value: StorageItem, position: Int, mode: NativeStorageCategory.Item) {
        order = position
        if (item == value && action == mode) return
        action = mode
        item = value
        title = value.label
        summary = listOfNotNull(context.storageSize(value.bytes), value.detail,
            context.getString(when {
                mode == NativeStorageCategory.Item.Browse && (value.removable || value.id == ProtectedStorageFiles.CACHE) -> R.string.storage_cache_group_browse
                mode == NativeStorageCategory.Item.Browse -> R.string.storage_group_browse
                value.removable -> R.string.storage_item_removable
                else -> R.string.storage_item_protected
            })).joinToString(" · ")
        notifyChanged()
    }
    override fun onClick() { item?.let { activated(it.id, action) } }
    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        bindNative(holder, this, forceAction = action != NativeStorageCategory.Item.Select)
    }
}
