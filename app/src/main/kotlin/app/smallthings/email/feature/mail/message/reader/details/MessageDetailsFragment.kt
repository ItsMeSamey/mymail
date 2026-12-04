package app.smallthings.email.legacy.ui.messagedetails

import app.smallthings.email.core.ui.dialog.NativeSheetEdge
import android.app.Dialog
import android.app.PendingIntent
import android.content.Intent
import android.content.IntentSender.SendIntentException
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import app.smallthings.email.legacy.ui.messageview.NativeReaderMenu
import androidx.fragment.app.setFragmentResult
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.compat.legacy.ui.folder.FolderIconProvider
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.contacts.ContactPictureLoader
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mailstore.CryptoResultAnnotation
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.extensions.withArguments
import com.mikepenz.fastadapter.FastAdapter
import com.mikepenz.fastadapter.GenericItem
import com.mikepenz.fastadapter.adapters.ItemAdapter
import com.mikepenz.fastadapter.listeners.ClickEventHook
import app.smallthings.email.legacy.logging.Log
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.core.parameter.parametersOf
import org.openintents.openpgp.util.OpenPgpIntentStarter

private const val TAG = "MessageDetailsFragment"

class MessageDetailsFragment : DialogFragment() {
    private var sheet: MessageDetailsSheet? = null
    private var observeJob: Job? = null
    private var participantMenu: ParticipantMenu? = null
    private val viewModel: MessageDetailsViewModel by viewModel()
    private val addToContactsLauncher: AddToContactsLauncher by inject()
    private val showContactLauncher: ShowContactLauncher by inject()
    private val contactPictureLoader: ContactPictureLoader by inject()
    private val folderIconProvider: FolderIconProvider by inject { parametersOf(requireContext().theme) }

    private lateinit var messageReference: MessageReference
    private val itemAdapter = ItemAdapter<GenericItem>()

    // FIXME: Replace this with a mechanism that survives process death
    var cryptoResult: CryptoResultAnnotation? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        messageReference = MessageReference.parse(arguments?.getString(ARG_REFERENCE))
            ?: error("Missing argument $ARG_REFERENCE")
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        cryptoResult?.let { viewModel.cryptoResult = it }
        val edge = NativeSheetEdge.entries.firstOrNull {
            it.name == arguments?.getString(ARG_ENTRY_EDGE)
        } ?: NativeSheetEdge.BOTTOM
        val owner = MessageDetailsSheet(requireActivity(), ::dismissAllowingStateLoss, edge)
        sheet = owner
        val view = owner.content
        val progressBar = view.findViewById<View>(R.id.message_details_progress)
        val errorView = view.findViewById<View>(R.id.message_details_error)
        val recyclerView = owner.recyclerView
        initializeRecyclerView(recyclerView)
        observeJob?.cancel()
        observeJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.uiEvents.collect { event ->
                        when (event) {
                            is MessageDetailEvent.ShowCryptoKeys -> showCryptoKeys(event.pendingIntent)
                            MessageDetailEvent.SearchCryptoKeys -> searchCryptoKeys()
                            MessageDetailEvent.ShowCryptoWarning -> showCryptoWarning()
                        }
                    }
                }
                launch {
                    viewModel.uiState.collect { state ->
                        if (state !is MessageDetailsState.DataLoaded) retireParticipantMenu()
                        when (state) {
                            MessageDetailsState.Loading -> {
                                progressBar.isVisible = true
                                errorView.isVisible = false
                                recyclerView.isVisible = false
                            }

                            MessageDetailsState.Error -> {
                                progressBar.isVisible = false
                                errorView.isVisible = true
                                recyclerView.isVisible = false
                            }

                            is MessageDetailsState.DataLoaded -> {
                                progressBar.isVisible = false
                                errorView.isVisible = false
                                recyclerView.isVisible = true
                                setMessageDetails(state.details, state.appearance)
                            }
                        }
                    }
                }
            }
        }
        viewModel.initialize(messageReference)
        return owner.dialog
    }

    override fun onStart() {
        super.onStart()
        sheet?.rebindEnvironment()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        retireParticipantMenu()
        super.onConfigurationChanged(newConfig)
        sheet?.rebindEnvironment()
    }

    override fun onDestroyView() {
        retireParticipantMenu()
        observeJob?.cancel()
        observeJob = null
        sheet?.close()
        sheet = null
        super.onDestroyView()
    }

    override fun onPause() {
        sheet?.setOwnerResumed(false)
        retireParticipantMenu()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        sheet?.setOwnerResumed(true)

        viewModel.reload()
    }

    private fun initializeRecyclerView(recyclerView: RecyclerView) {
        recyclerView.adapter = FastAdapter.with(itemAdapter).apply {
            addEventHook(cryptoStatusClickEventHook)
            addEventHook(participantClickEventHook)
            addEventHook(addToContactsClickEventHook)
            addEventHook(overflowClickEventHook)
        }
    }

    private fun setMessageDetails(details: MessageDetailsUi, appearance: MessageDetailsAppearance) {
        val items = buildList {
            add(MessageDateItem(details.date))

            addCryptoStatus(details)

            addParticipants(details.from, R.string.message_details_from_section_title, appearance)
            addParticipants(details.sender, R.string.message_details_sender_section_title, appearance)
            addParticipants(details.replyTo, R.string.message_details_replyto_section_title, appearance)

            add(MessageDetailsDividerItem())

            addParticipants(details.to, R.string.message_details_to_section_title, appearance)
            addParticipants(details.cc, R.string.message_details_cc_section_title, appearance)
            addParticipants(details.bcc, R.string.message_details_bcc_section_title, appearance)

            addFolderName(details.folder)
        }

        // Use list index as stable identifier. This means changes to the list may only update existing items or add
        // new items to the end of the list. Use place holder items (EmptyItem) if necessary.
        items.forEachIndexed { index, item ->
            item.identifier = index.toLong()
        }

        // The list reuses row identifiers by position, even when the participant changes.
        participantMenu?.let { menu ->
            if ((items.getOrNull(menu.position) as? ParticipantItem)?.participant != menu.participant) {
                retireParticipantMenu()
            }
        }
        itemAdapter.setNewList(items)
    }

    private fun MutableList<GenericItem>.addCryptoStatus(details: MessageDetailsUi) {
        if (details.cryptoDetails != null) {
            add(CryptoStatusItem(details.cryptoDetails))
        } else {
            add(EmptyItem())
        }
    }

    private fun MutableList<GenericItem>.addParticipants(
        participants: List<Participant>,
        @StringRes title: Int,
        appearance: MessageDetailsAppearance,
    ) {
        if (participants.isNotEmpty()) {
            val extraText = if (participants.size > 1) participants.size.toString() else null
            add(SectionHeaderItem(title = getString(title), extra = extraText))

            for (participant in participants) {
                add(
                    ParticipantItem(
                        contactPictureLoader,
                        appearance.showContactPicture,
                        participant,
                    ),
                )
            }
        }
    }

    private fun MutableList<GenericItem>.addFolderName(folder: FolderInfoUi?) {
        if (folder != null) {
            val folderNameItem = FolderNameItem(
                displayName = folder.displayName,
                iconResourceId = folderIconProvider.getFolderIcon(folder.type),
            )
            add(folderNameItem)
        } else {
            add(EmptyItem())
        }
    }

    private val cryptoStatusClickEventHook = object : ClickEventHook<CryptoStatusItem>() {
        override fun onBind(viewHolder: RecyclerView.ViewHolder): View? {
            return if (viewHolder is CryptoStatusItem.ViewHolder) {
                viewHolder.itemView
            } else {
                null
            }
        }

        override fun onClick(
            v: View,
            position: Int,
            fastAdapter: FastAdapter<CryptoStatusItem>,
            item: CryptoStatusItem,
        ) {
            if (sheet?.acceptsContentAction() == true && item.cryptoDetails.isClickable) {
                viewModel.onCryptoStatusClicked()
            }
        }
    }

    private val participantClickEventHook = object : ClickEventHook<ParticipantItem>() {
        override fun onBind(viewHolder: RecyclerView.ViewHolder): View? {
            return if (viewHolder is ParticipantItem.ViewHolder) {
                viewHolder.itemView
            } else {
                null
            }
        }

        override fun onClick(v: View, position: Int, fastAdapter: FastAdapter<ParticipantItem>, item: ParticipantItem) {
            if (sheet?.acceptsContentAction() != true) return
            val contactLookupUri = item.participant.contactLookupUri ?: return
            showContact(contactLookupUri)
        }
    }

    private fun showContact(contactLookupUri: Uri) {
        if (!showContactLauncher.launch(requireContext(), contactLookupUri)) {
            Toast.makeText(requireContext(), R.string.error_no_contact_provider, Toast.LENGTH_LONG).show()
        }
    }

    private val addToContactsClickEventHook = object : ClickEventHook<ParticipantItem>() {
        override fun onBind(viewHolder: RecyclerView.ViewHolder): View? {
            return if (viewHolder is ParticipantItem.ViewHolder) {
                viewHolder.menuAddContact
            } else {
                null
            }
        }

        override fun onClick(v: View, position: Int, fastAdapter: FastAdapter<ParticipantItem>, item: ParticipantItem) {
            if (sheet?.acceptsContentAction() != true) return
            val participant = item.participant
            val lookup = participant.contactLookupUri
            if (lookup != null) showContact(lookup) else addToContacts(participant.address)
        }
    }

    private fun addToContacts(address: Address) {
        val wasLaunched = addToContactsLauncher.launch(
            context = requireContext(),
            name = address.personal,
            email = address.address,
        )

        if (!wasLaunched) {
            Toast.makeText(requireContext(), R.string.error_no_contact_provider, Toast.LENGTH_LONG).show()
        }
    }

    private val overflowClickEventHook = object : ClickEventHook<ParticipantItem>() {
        override fun onBind(viewHolder: RecyclerView.ViewHolder): View? {
            return if (viewHolder is ParticipantItem.ViewHolder) {
                viewHolder.menuOverflow
            } else {
                null
            }
        }

        override fun onClick(v: View, position: Int, fastAdapter: FastAdapter<ParticipantItem>, item: ParticipantItem) {
            if (sheet?.acceptsContentAction() != true) return
            showOverflowMenu(v, position, item.participant)
        }
    }

    private fun retireParticipantMenu() {
        val menu = participantMenu ?: return
        participantMenu = null
        menu.popup.close()
    }

    private fun showOverflowMenu(view: View, position: Int, participant: Participant) {
        retireParticipantMenu()
        val entries = buildList {
            add(NativeReaderMenu.Entry(
                R.id.compose_to, getString(R.string.action_compose_message_to), Icons.Outlined.Edit,
            ))
            add(NativeReaderMenu.Entry(
                R.id.copy_email_address, getString(R.string.action_copy_email_address), Icons.Outlined.ContentCopy,
            ))
            if (participant.address.personal != null) {
                add(NativeReaderMenu.Entry(
                    R.id.copy_name_and_email_address, getString(R.string.action_copy_name_and_email_address),
                    Icons.Outlined.ContentCopy,
                ))
            }
        }
        lateinit var popup: NativeReaderMenu
        popup = NativeReaderMenu(view, entries) { itemId ->
            if (participantMenu?.popup !== popup) return@NativeReaderMenu
            retireParticipantMenu()
            val holder = sheet?.recyclerView?.findContainingViewHolder(view)
            val current = itemAdapter.adapterItems.getOrNull(position) as? ParticipantItem
            if (isResumed && dialog?.isShowing == true && view.isShown &&
                holder?.bindingAdapterPosition == position && current?.participant == participant
            ) {
                onOverflowMenuItemClick(itemId, participant)
            }
        }
        participantMenu = ParticipantMenu(popup, position, participant)
        popup.show()
    }

    private fun onOverflowMenuItemClick(itemId: Int, participant: Participant) {
        when (itemId) {
            R.id.compose_to -> composeMessageToAddress(participant.address)
            R.id.copy_email_address -> viewModel.onCopyEmailAddressToClipboard(participant)
            R.id.copy_name_and_email_address -> viewModel.onCopyNameAndEmailAddressToClipboard(participant)
        }
    }

    private fun composeMessageToAddress(address: Address) {
        // TODO: Use the identity this message was sent to as sender identity

        val intent = Intent(context, MessageCompose::class.java).apply {
            action = Intent.ACTION_SEND
            putExtra(Intent.EXTRA_EMAIL, arrayOf(address.toString()))
            putExtra(MessageCompose.EXTRA_ACCOUNT, messageReference.accountId.toString())
        }

        dismissAllowingStateLoss()
        requireContext().startActivity(intent)
    }

    private fun showCryptoKeys(pendingIntent: PendingIntent) {
        try {
            OpenPgpIntentStarter.startIntentSender(requireActivity(), pendingIntent.intentSender)
        } catch (e: SendIntentException) {
            Log.e(TAG, e, "Error starting PendingIntent")
        }
    }

    private fun searchCryptoKeys() {
        setFragmentResult(resultKey(messageReference), Bundle().apply { putString(RESULT_ACTION, ACTION_SEARCH_KEYS) })
        dismissAllowingStateLoss()
    }

    private fun showCryptoWarning() {
        setFragmentResult(resultKey(messageReference), Bundle().apply { putString(RESULT_ACTION, ACTION_SHOW_WARNING) })
        dismissAllowingStateLoss()
    }

    private class ParticipantMenu(val popup: NativeReaderMenu, val position: Int, val participant: Participant)

    companion object {
        private const val ARG_REFERENCE = "reference"
        private const val ARG_ENTRY_EDGE = "entryEdge"

        internal const val LEGACY_RESULT_KEY = "messageDetailsResult"
        internal fun resultKey(reference: MessageReference): String = "$LEGACY_RESULT_KEY/${reference.toIdentityString()}"

        const val RESULT_ACTION = "action"
        const val ACTION_SEARCH_KEYS = "search_keys"
        const val ACTION_SHOW_WARNING = "show_warning"

        fun create(messageReference: MessageReference,
            entryEdge: NativeSheetEdge = NativeSheetEdge.BOTTOM,
        ): MessageDetailsFragment {
            return MessageDetailsFragment().withArguments {
                putString(ARG_REFERENCE, messageReference.toIdentityString())
                putString(ARG_ENTRY_EDGE, entryEdge.name)
            }
        }
    }
}
