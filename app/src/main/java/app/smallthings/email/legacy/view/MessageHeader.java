package app.smallthings.email.legacy.view;



import android.content.Context;
import android.content.res.Configuration;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewStub;
import android.view.View.OnClickListener;
import android.view.View.OnLongClickListener;
import android.widget.ImageView;
import app.smallthings.email.legacy.ui.NativeContactAvatarView;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.TooltipCompat;
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons;
import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.legacy.FontSizes;
import app.smallthings.email.legacy.LegacyMail;
import app.smallthings.email.legacy.activity.misc.ContactPicture;
import app.smallthings.email.legacy.helper.ClipboardManager;
import app.smallthings.email.legacy.helper.MessageHelper;
import app.smallthings.email.legacy.mail.Address;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.android.R;
import app.smallthings.email.legacy.ui.helper.BottomBaselineTextView;
import app.smallthings.email.legacy.ui.helper.RelativeDateTimeFormatter;
import app.smallthings.email.legacy.ui.messageview.DisplayRecipients;
import app.smallthings.email.legacy.ui.messageview.DisplayRecipientsExtractor;
import app.smallthings.email.legacy.ui.messageview.DisplayRecipientAddresses;
import app.smallthings.email.legacy.ui.messageview.MessageHeaderClickListener;
import app.smallthings.email.legacy.ui.messageview.MessageViewRecipientFormatter;
import app.smallthings.email.legacy.ui.messageview.RecipientNamesView;
import app.smallthings.email.legacy.ui.messageview.ReaderHeaderNames;
import app.smallthings.email.legacy.ui.messageview.NativeReaderMenu;
import android.widget.TextView;
import app.smallthings.email.core.android.account.LegacyAccount;
import app.smallthings.email.core.common.mail.Flag;
import app.smallthings.email.core.preference.display.visualSettings.message.list.DisplayMessageListSettings;
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListDateTimeFormat;
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager;
import app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction;
import app.smallthings.email.feature.mail.message.reader.api.domain.ReplyActions;
import app.smallthings.email.feature.mail.message.reader.api.strategy.ReplyActionStrategy;


public class MessageHeader extends LinearLayout implements OnClickListener, OnLongClickListener {
    private static final int DEFAULT_SUBJECT_LINES = 3;

    private final MessageViewRecipientFormatter recipientFormatter = DI.get(MessageViewRecipientFormatter.class);
    private final MessageListPreferencesManager messageListPreferencesManager =
        DI.get(MessageListPreferencesManager.class);
    private final ReplyActionStrategy<LegacyAccount, Message> replyActionStrategy = DI.get(ReplyActionStrategy.class);
    private final MessageHelper messageHelper = DI.get(MessageHelper.class);
    private final FontSizes fontSizes = LegacyMail.getFontSizes();

    private NativeReaderAccountBadge accountNameView;
    private BottomBaselineTextView subjectView;
    private ImageView starView;
    private NativeContactAvatarView contactPictureView;
    private TextView fromView;
    private TextView fromAddressView;
    private ImageView cryptoStatusIcon;
    private RecipientNamesView recipientNamesView;
    private TextView dateView;
    private ImageView menuPrimaryActionView;
    private ViewGroup attachmentSummaryContainer;
    private TextView attachmentSummaryText;
    private TextView viewAllAttachmentsButton;

    private RelativeDateTimeFormatter relativeDateTimeFormatter;

    private MessageHeaderClickListener messageHeaderClickListener;
    private BooleanSupplier userActionsAllowed = () -> true;
    private Supplier<BooleanSupplier> actionGestureOwner;
    private BooleanSupplier pendingGesture;
    private ReplyActions replyActions;
    private MessageHeaderChrome reverbChrome;
    private NativeReaderMenu overflowMenu;
    private View menuOverflowView;
    private ReaderSenderHeading senderHeading;
    private boolean senderInToolbar;
    private Address boundSender;
    private boolean showSenderAvatar;
    private boolean senderPhotoSelected;
    private DisplayRecipients boundRecipientNames;


    public MessageHeader(Context context, AttributeSet attrs) {
        super(context, attrs);

        if (!isInEditMode()) {
            relativeDateTimeFormatter = DI.get(RelativeDateTimeFormatter.class);
        }
    }

    @Override
    protected void onFinishInflate() {
        super.onFinishInflate();

        subjectView = findViewById(R.id.subject);
        starView = findViewById(R.id.flagged);
        contactPictureView = findViewById(R.id.contact_picture);
        fromView = findViewById(R.id.from);
        fromAddressView = findViewById(R.id.reader_sender_address);
        cryptoStatusIcon = findViewById(R.id.crypto_status_icon);
        recipientNamesView = findViewById(R.id.recipients);
        dateView = findViewById(R.id.date);

        fontSizes.setViewTextSize(subjectView, fontSizes.getMessageViewSubject());
        fontSizes.setViewTextSize(dateView, fontSizes.getMessageViewDate());
        fontSizes.setViewTextSize(fromView, fontSizes.getMessageViewSender());

        int recipientTextSize = fontSizes.getMessageViewRecipients();
        if (recipientTextSize != FontSizes.FONT_DEFAULT) {
            recipientNamesView.setTextSize(recipientTextSize);
        }

        subjectView.setOnClickListener(this);
        subjectView.setOnLongClickListener(this);

        menuPrimaryActionView = findViewById(R.id.menu_primary_action);
        menuPrimaryActionView.setOnClickListener(this);

        menuOverflowView = findViewById(R.id.menu_overflow);
        menuOverflowView.setOnClickListener(this);
        String menuOverflowDescription =
            getContext().getString(androidx.appcompat.R.string.abc_action_menu_overflow_description);
        TooltipCompat.setTooltipText(menuOverflowView, menuOverflowDescription);

        findViewById(R.id.participants_container).setOnClickListener(this);

        reverbChrome = new MessageHeaderChrome(this, fontSizes);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (reverbChrome != null) reverbChrome.bind(senderInToolbar);
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        closeOverflowMenu();
        if (reverbChrome != null) reverbChrome.bind(senderInToolbar);
        if (contactPictureView != null) bindSenderAvatar();
    }

    @Override
    public void onClick(View view) {
        if (!userActionsAllowed.getAsBoolean()) return;
        int id = view.getId();
        if (id == R.id.subject) {
            toggleSubjectViewMaxLines();
        } else if (id == R.id.menu_primary_action) {
            performPrimaryReplyAction();
        } else if (id == R.id.menu_overflow) {
            showOverflowMenu(view);
        } else if (id == R.id.participants_container) {
            messageHeaderClickListener.onParticipantsContainerClick();
        } else if (id == R.id.view_all_attachments || id == R.id.attachment_summary_container) {
            messageHeaderClickListener.onViewAllAttachmentsClick();
        }
    }

    private void performPrimaryReplyAction() {
        ReplyAction defaultAction = replyActions.getDefaultAction();
        if (defaultAction == null) {
            return;
        }

        switch (defaultAction) {
            case REPLY: {
                messageHeaderClickListener.onMenuItemClick(R.id.reply);
                break;
            }
            case REPLY_ALL: {
                messageHeaderClickListener.onMenuItemClick(R.id.reply_all);
                break;
            }
            default: {
                throw new IllegalStateException("Unknown reply action: " + defaultAction);
            }
        }
    }

    private void showOverflowMenu(View view) {
        closeOverflowMenu();
        overflowMenu = NativeReaderMenu.messageActions(view, replyActions.getAdditionalActions(),
            itemId -> messageHeaderClickListener.onMenuItemClick(itemId));
        overflowMenu.show();
    }

    private void closeOverflowMenu() {
        if (overflowMenu != null) {
            overflowMenu.close();
            overflowMenu = null;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        pendingGesture = null;
        closeOverflowMenu();
        super.onDetachedFromWindow();
    }

    @Override
    public boolean onLongClick(View view) {
        if (!userActionsAllowed.getAsBoolean()) return false;
        int id = view.getId();

        if (id == R.id.subject) {
            onAddSubjectToClipboard(subjectView.getText().toString());
        }

        return true;
    }

    private void toggleSubjectViewMaxLines() {
        if (subjectView.getMaxLines() == DEFAULT_SUBJECT_LINES) {
            subjectView.setMaxLines(Integer.MAX_VALUE);
        } else {
            subjectView.setMaxLines(DEFAULT_SUBJECT_LINES);
        }
    }

    private void onAddSubjectToClipboard(String subject) {
        ClipboardManager clipboardManager = DI.get(ClipboardManager.class);
        clipboardManager.setText("subject", subject);

        Toast.makeText(getContext(), createMessageForSubject(), Toast.LENGTH_LONG).show();
    }

    public String createMessageForSubject() {
        return getResources().getString(R.string.copy_subject_to_clipboard);
    }

    public void setOnFlagListener(OnClickListener listener) {
        starView.setOnClickListener(listener);
    }

    public void setActionGestureOwner(Supplier<BooleanSupplier> actionGestureOwner) {
        this.actionGestureOwner = actionGestureOwner;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN && actionGestureOwner != null) {
            pendingGesture = actionGestureOwner.get();
        } else if (action == MotionEvent.ACTION_UP) {
            BooleanSupplier owner = pendingGesture;
            pendingGesture = null;
            if (owner != null && !owner.getAsBoolean()) {
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                try {
                    return super.dispatchTouchEvent(cancel);
                } finally {
                    cancel.recycle();
                }
            }
        } else if (action == MotionEvent.ACTION_CANCEL) {
            pendingGesture = null;
        }
        return super.dispatchTouchEvent(event);
    }

    public void setUserActionsAllowed(BooleanSupplier userActionsAllowed) {
        this.userActionsAllowed = userActionsAllowed;
    }

    public void bindAccountIndicator(LegacyAccount account, boolean showAccountIndicator) {
        if (showAccountIndicator) {
            if (accountNameView == null) {
                ViewStub stub = findViewById(R.id.reader_account_badge_stub);
                accountNameView = (NativeReaderAccountBadge) stub.inflate();
                fontSizes.setViewTextSize(accountNameView, fontSizes.getMessageViewAccountName());
                reverbChrome.bindAccountBadge(accountNameView);
            }
            accountNameView.setVisibility(View.VISIBLE);
            accountNameView.setText(account.getProfile().getName());
            accountNameView.setAccountColor(account.getProfile().getColor());
        } else if (accountNameView != null) {
            accountNameView.setVisibility(View.GONE);
        }
    }

    @Nullable
    public Supplier<ReaderHeaderNames> populate(final Message message, final LegacyAccount account, boolean showStar,
        boolean showAccountIndicator) {
        return populate(message, account, showStar, showAccountIndicator, true);
    }

    @Nullable
    public Supplier<ReaderHeaderNames> populate(final Message message, final LegacyAccount account, boolean showStar,
        boolean showAccountIndicator, boolean selected) {
        senderPhotoSelected = selected;
        bindAccountIndicator(account, showAccountIndicator);

        DisplayMessageListSettings settings = messageListPreferencesManager.getConfig();
        Address[] fromAddresses = message.getFrom();
        Address fromAddress = fromAddresses.length > 0 ? fromAddresses[0] : null;

        boundSender = fromAddress;
        showSenderAvatar = settings.isShowContactPicture();
        bindSenderAvatar();

        DisplayRecipientsExtractor extractor = new DisplayRecipientsExtractor(recipientFormatter,
            recipientNamesView.getMaxNumberOfRecipientNames());
        DisplayRecipientAddresses recipients = extractor.selectDisplayRecipients(message, account);
        bindNames(new ReaderHeaderNames(
            messageHelper.getSenderDisplayName(fromAddress, false),
            extractor.format(recipients, account, false)
        ));

        if (showStar) {
            starView.setVisibility(View.VISIBLE);
            boolean starred = message.isSet(Flag.FLAGGED);
            starView.setSelected(starred);
            starView.setContentDescription(getContext().getString(starred ? R.string.unflag_action : R.string.flag_action));
        } else {
            starView.setVisibility(View.GONE);
        }

        if (message.getSentDate() != null) {
            dateView.setVisibility(View.VISIBLE);
            dateView.setText(
                relativeDateTimeFormatter.formatDate(
                    message.getSentDate().getTime(),
                    MessageListDateTimeFormat.Contextual
                )
            );
        } else {
            dateView.setVisibility(View.GONE);
        }

        setReplyActions(message, account);

        setVisibility(View.VISIBLE);
        if (!allowsContactNames(settings)) {
            return null;
        }
        return () -> new ReaderHeaderNames(
            messageHelper.getSenderDisplayName(fromAddress),
            extractor.format(recipients, account, true)
        );
    }

    public boolean allowsContactNames() {
        return allowsContactNames(messageListPreferencesManager.getConfig());
    }

    private boolean allowsContactNames(DisplayMessageListSettings settings) {
        return settings.isShowContactName() && settings.isShowCorrespondentNames();
    }

    public void bindNames(ReaderHeaderNames names) {
        bindSenderText(names.getSender());
        DisplayRecipients displayRecipients = names.getRecipients();
        if (!displayRecipients.equals(boundRecipientNames)) {
            recipientNamesView.setRecipients(displayRecipients.getRecipientNames(),
                displayRecipients.getNumberOfRecipients());
            boundRecipientNames = displayRecipients;
        }
    }

    public void clearRecipientNames() {
        if (boundRecipientNames == null) return;
        boundRecipientNames = null;
        recipientNamesView.setRecipients(Collections.emptyList(), 0);
    }

    private void setReplyActions(Message message, LegacyAccount account) {
        ReplyActions replyActions = replyActionStrategy.getReplyActions(account, message);
        this.replyActions = replyActions;

        setDefaultReplyAction(replyActions.getDefaultAction());
    }

    private void setDefaultReplyAction(ReplyAction defaultAction) {
        if (defaultAction == null || senderInToolbar) {
            menuPrimaryActionView.setVisibility(View.GONE);
        } else {
            int replyIconResource = getReplyImageResource(defaultAction);
            menuPrimaryActionView.setImageResource(replyIconResource);

            String replyActionName = getReplyActionName(defaultAction);
            TooltipCompat.setTooltipText(menuPrimaryActionView, replyActionName);

            menuPrimaryActionView.setVisibility(View.VISIBLE);
        }
    }

    public void setSenderInToolbar(boolean enabled) {
        if (senderInToolbar == enabled) return;
        senderInToolbar = enabled;
        this.<NativeReaderParticipantsLayout>findViewById(R.id.participants_container).setFullscreenMetadata(enabled);
        fromView.setVisibility(enabled ? View.GONE : View.VISIBLE);
        fromAddressView.setVisibility(!enabled && fromAddressView.length() > 0 ? View.VISIBLE : View.GONE);
        View participants = findViewById(R.id.participants_container);
        if (!enabled && isAttachedToWindow()) reverbChrome.showPaneControls();
        participants.setClickable(!enabled);
        participants.setFocusable(!enabled);
        menuOverflowView.setVisibility(enabled ? View.GONE : View.VISIBLE);
        setDefaultReplyAction(replyActions == null ? null : replyActions.getDefaultAction());
        if (enabled) closeOverflowMenu();
        bindSenderAvatar();
    }

    @NonNull
    public View senderHeading() {
        if (senderHeading == null) {
            senderHeading = new ReaderSenderHeading(getContext(),
                view -> messageHeaderClickListener.onParticipantsContainerClick());
            senderHeading.bindSender(fromView.getText(), fromAddressView.getText());
            bindSenderAvatar();
        }
        return senderHeading;
    }

    @NonNull
    public List<ReplyAction> readerReplyActions() {
        if (replyActions == null) return Collections.emptyList();
        List<ReplyAction> actions = new ArrayList<>(replyActions.getAdditionalActions());
        if (replyActions.getDefaultAction() != null) actions.add(0, replyActions.getDefaultAction());
        return actions;
    }

    public void bindIndexedSender(@Nullable Address address, @Nullable CharSequence indexedName,
        boolean selected, boolean fullscreen) {
        boundSender = address;
        showSenderAvatar = messageListPreferencesManager.getConfig().isShowContactPicture();
        senderPhotoSelected = selected;
        if (senderInToolbar == fullscreen) bindSenderAvatar();
        else setSenderInToolbar(fullscreen);
        CharSequence sender = indexedName != null ? indexedName : messageHelper.getSenderDisplayName(address, false);
        bindSenderText(sender);
    }

    private void bindSenderText(CharSequence sender) {
        String mailbox = boundSender == null ? "" : boundSender.getAddress();
        if (mailbox == null) mailbox = "";
        if (!mailbox.isEmpty() && (android.text.TextUtils.isEmpty(sender) ||
                mailbox.equalsIgnoreCase(sender.toString().trim()))) {
            sender = getResources().getText(R.string.message_details_from_section_title);
        }
        String subtitle = mailbox;
        fromAddressView.setText(subtitle);
        fromAddressView.setVisibility(!senderInToolbar && !subtitle.isEmpty() ? View.VISIBLE : View.GONE);
        if (!android.text.TextUtils.equals(fromView.getText(), sender)) fromView.setText(sender);
        if (senderHeading != null) senderHeading.bindSender(sender, subtitle);
    }

    public void setSenderPhotoSelected(boolean selected) {
        if (senderPhotoSelected == selected) return;
        senderPhotoSelected = selected;
        bindSenderAvatar();
    }

    private void bindSenderAvatar() {
        contactPictureView.setVisibility(!senderInToolbar && showSenderAvatar ? View.VISIBLE : View.GONE);
        if (senderHeading != null) {
            senderHeading.showAvatar(senderInToolbar && showSenderAvatar);
        }
        NativeContactAvatarView target = senderInToolbar
            ? (senderHeading == null ? null : senderHeading.getAvatar())
            : contactPictureView;
        if (target != contactPictureView || !showSenderAvatar) contactPictureView.setImageDrawable(null);
        if (senderHeading != null && (target != senderHeading.getAvatar() || !showSenderAvatar)) {
            senderHeading.getAvatar().setImageDrawable(null);
        }
        if (!showSenderAvatar || target == null) return;
        if (boundSender != null) {
            if (senderPhotoSelected) ContactPicture.getContactPictureLoader().setReaderContactPicture(target, boundSender);
            else ContactPicture.getContactPictureLoader().setReaderMonogram(target, boundSender);
        } else {
            target.setImageResource(Icons.Outlined.AccountCircle);
        }
    }

    @DrawableRes
    private int getReplyImageResource(@NonNull ReplyAction replyAction) {
        switch (replyAction) {
            case REPLY: {
                return Icons.Outlined.Reply;
            }
            case REPLY_ALL: {
                return Icons.Outlined.ReplyAll;
            }
            default: {
                throw new IllegalStateException("Unknown reply action: " + replyAction);
            }
        }
    }

    @NonNull
    private String getReplyActionName(@NonNull ReplyAction replyAction) {
        Context context = getContext();
        switch (replyAction) {
            case REPLY: {
                return context.getString(R.string.reply_action);
            }
            case REPLY_ALL: {
                return context.getString(R.string.reply_all_action);
            }
            default: {
                throw new IllegalStateException("Unknown reply action: " + replyAction);
            }
        }
    }

    public void setSubject(@NonNull String subject) {
        if (!TextUtils.equals(subjectView.getText(), subject)) {
            subjectView.setText(subject);
        }
    }

    public void hideCryptoStatus() {
        cryptoStatusIcon.setVisibility(View.GONE);
    }

    public void setCryptoStatusLoading() {
        setCryptoDisplayStatus(MessageCryptoDisplayStatus.LOADING);
    }

    public void setCryptoStatusDisabled() {
        setCryptoDisplayStatus(MessageCryptoDisplayStatus.DISABLED);
    }

    public void setCryptoStatus(MessageCryptoDisplayStatus displayStatus) {
        setCryptoDisplayStatus(displayStatus);
    }

    private void setCryptoDisplayStatus(MessageCryptoDisplayStatus displayStatus) {
        int color = ThemeUtils.getStyledColor(getContext(), displayStatus.getColorAttr());
        cryptoStatusIcon.setEnabled(displayStatus.isEnabled());
        cryptoStatusIcon.setVisibility(View.VISIBLE);
        cryptoStatusIcon.setImageResource(displayStatus.getStatusIconRes());
        cryptoStatusIcon.setColorFilter(color);
    }

    public void setMessageHeaderClickListener(MessageHeaderClickListener messageHeaderClickListener) {
        this.messageHeaderClickListener = messageHeaderClickListener;
    }

    public void setAttachmentSummary(@NonNull String summaryText, @NonNull String viewButtonText) {
        if (attachmentSummaryContainer == null) {
            ViewStub stub = findViewById(R.id.reader_attachment_summary_stub);
            attachmentSummaryContainer = (ViewGroup) stub.inflate();
            attachmentSummaryContainer.setOnClickListener(this);
            attachmentSummaryText = attachmentSummaryContainer.findViewById(R.id.attachment_summary_text);
            viewAllAttachmentsButton = attachmentSummaryContainer.findViewById(R.id.view_all_attachments);
            viewAllAttachmentsButton.setOnClickListener(this);
            reverbChrome.bindAttachmentSummary(attachmentSummaryContainer);
        }
        attachmentSummaryText.setText(summaryText);
        viewAllAttachmentsButton.setText(viewButtonText);
        attachmentSummaryContainer.setVisibility(View.VISIBLE);
    }

    public void hideAttachmentSummary() {
        if (attachmentSummaryContainer != null) attachmentSummaryContainer.setVisibility(View.GONE);
    }
}
