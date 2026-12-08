package app.smallthings.email.legacy.activity;


import java.io.File;
import app.smallthings.email.legacy.fragment.NativeLegacyDialogSheet;
import app.smallthings.email.legacy.view.RecipientSelectView;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.IntentSender.SendIntentException;
import android.content.pm.ActivityInfo;
import android.graphics.Typeface;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Parcelable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.View.OnClickListener;
import android.view.View.OnFocusChangeListener;
import android.view.ViewStub;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.Toast;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.smallthings.email.legacy.activity.compose.ComposeRecoveryDialog;
import app.smallthings.email.legacy.mailstore.ComposeAction;
import java.util.UUID;
import androidx.annotation.StringRes;
import androidx.appcompat.app.ActionBar;
import androidx.core.content.IntentCompat;
import androidx.core.os.BundleCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons;
import com.bumptech.glide.Glide;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import app.smallthings.email.legacy.activity.compose.MessageComposeInAppNotificationFragment;
import app.smallthings.email.legacy.activity.listener.RecipientExpanderListener;
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity;
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsFragment;
import app.smallthings.email.legacy.message.html.DisplayHtml;
import app.smallthings.email.core.android.account.LegacyAccount;
import app.smallthings.email.core.android.account.LegacyAccountManager;
import app.smallthings.email.legacy.CoreResourceProvider;
import app.smallthings.email.feature.account.AccountIdFactory;
import app.smallthings.email.feature.mail.message.composer.signature.HtmlSignatureSanitizer;
import app.smallthings.email.legacy.ui.helper.DisplayHtmlUiFactory;
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailMenu;
import app.smallthings.email.legacy.ui.compose.NativeComposerIdentityDropdown;
import app.smallthings.email.legacy.ui.compose.NativeComposerToolbar;
import app.smallthings.email.legacy.ui.identity.IdentityFormatter;
import app.smallthings.email.legacy.view.NativeMessageBodyView;
import app.smallthings.email.legacy.view.WebViewConfigProvider;
import kotlin.Unit;
import app.smallthings.email.feature.account.AccountId;
import app.smallthings.email.feature.account.usecase.GetDefaultAccountId;
import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.core.android.account.Identity;
import app.smallthings.email.legacy.LegacyMail;
import app.smallthings.email.legacy.activity.MessageLoaderHelper.MessageLoaderCallbacks;
import app.smallthings.email.legacy.activity.compose.AttachmentPresenter;
import app.smallthings.email.legacy.activity.compose.AttachmentPresenter.AttachmentMvpView;
import app.smallthings.email.legacy.activity.compose.AttachmentPresenter.WaitingAction;
import app.smallthings.email.compat.core.android.common.camera.CameraCaptureHandler;
import app.smallthings.email.legacy.activity.compose.ComposeCryptoStatus;
import app.smallthings.email.legacy.activity.compose.ComposeCryptoStatus.SendErrorState;
import app.smallthings.email.legacy.activity.compose.PgpEnabledErrorDialog.OnOpenPgpDisableListener;
import app.smallthings.email.legacy.activity.compose.PgpInlineDialog.OnOpenPgpInlineChangeListener;
import app.smallthings.email.legacy.activity.compose.PgpSignOnlyDialog.OnOpenPgpSignOnlyChangeListener;
import app.smallthings.email.legacy.activity.compose.RecipientMvpView;
import app.smallthings.email.legacy.activity.compose.RecipientPresenter;
import app.smallthings.email.legacy.activity.compose.ReplyToPresenter;
import app.smallthings.email.legacy.activity.compose.ReplyToView;
import app.smallthings.email.legacy.activity.compose.SaveMessageTask;
import app.smallthings.email.legacy.activity.misc.Attachment;
import app.smallthings.email.legacy.autocrypt.AutocryptDraftStateHeaderParser;
import app.smallthings.email.compat.legacy.message.controller.MessageReference;
import app.smallthings.email.legacy.controller.MessagingController;
import app.smallthings.email.compat.legacy.message.controller.MessagingListener;
import app.smallthings.email.compat.legacy.message.controller.SimpleMessagingListener;
import app.smallthings.email.legacy.fragment.AttachmentDownloadDialogFragment;
import app.smallthings.email.legacy.fragment.AttachmentDownloadDialogFragment.AttachmentDownloadCancelListener;
import app.smallthings.email.legacy.fragment.ProgressDialogFragment;
import app.smallthings.email.legacy.fragment.ProgressDialogFragment.CancelListener;
import app.smallthings.email.legacy.helper.Contacts;
import app.smallthings.email.legacy.helper.CrLfConverter;
import app.smallthings.email.legacy.helper.IdentityHelper;
import app.smallthings.email.legacy.helper.MailTo;
import app.smallthings.email.legacy.helper.ReplyToParser;
import app.smallthings.email.legacy.helper.SimpleTextWatcher;
import app.smallthings.email.legacy.helper.Utility;
import app.smallthings.email.core.android.network.ConnectivityManager;
import app.smallthings.email.core.common.mail.Flag;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.legacy.mail.Message.RecipientType;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.internet.MimeMessage;
import app.smallthings.email.legacy.mailstore.CryptoResultAnnotation;
import app.smallthings.email.legacy.mailstore.LocalMessage;
import app.smallthings.email.legacy.mailstore.MessageViewInfo;
import app.smallthings.email.legacy.message.AutocryptStatusInteractor;
import app.smallthings.email.legacy.message.ComposePgpEnableByDefaultDecider;
import app.smallthings.email.legacy.message.ComposePgpInlineDecider;
import app.smallthings.email.legacy.message.IdentityField;
import app.smallthings.email.legacy.message.IdentityHeaderParser;
import app.smallthings.email.legacy.message.MessageBuilder;
import app.smallthings.email.legacy.message.PgpMessageBuilder;
import app.smallthings.email.legacy.message.QuotedTextMode;
import app.smallthings.email.legacy.message.SimpleMessageBuilder;
import app.smallthings.email.legacy.message.SimpleMessageFormat;
import app.smallthings.email.android.R;
import app.smallthings.email.legacy.ui.base.BaseActivity;
import app.smallthings.email.legacy.ui.compose.IntentData;
import app.smallthings.email.legacy.ui.compose.IntentDataMapper;
import app.smallthings.email.legacy.ui.compose.QuotedMessageMvpView;
import app.smallthings.email.legacy.ui.compose.QuotedMessagePresenter;
import app.smallthings.email.legacy.ui.compose.WrapUriTextWatcher;
import app.smallthings.email.legacy.ui.helper.SizeFormatter;
import app.smallthings.email.legacy.ui.messagelist.DefaultFolderProvider;
import app.smallthings.email.legacy.ui.compose.ComposerDraftDialog;
import android.widget.TextView;
import app.smallthings.email.core.android.account.MessageFormat;
import app.smallthings.email.core.android.contact.ContactIntentHelper;
import app.smallthings.email.core.featureflag.FeatureFlagProvider;
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey;
import net.thunderbird.components.core.outcome.OutcomeKt;
import app.smallthings.email.core.preference.GeneralSettingsManager;
import app.smallthings.email.core.ui.theme.manager.ThemeManager;
import app.smallthings.email.feature.mail.message.composer.dialog.SentFolderNotFoundConfirmationDialogFragmentFactory;
import app.smallthings.email.feature.notification.api.command.outcome.CommandExecutionFailed;
import app.smallthings.email.feature.notification.api.content.NotificationFactoryCoroutineCompat;
import app.smallthings.email.feature.notification.api.content.SentFolderNotFoundNotification;
import app.smallthings.email.feature.notification.api.dismisser.NotificationDismisser;
import app.smallthings.email.feature.notification.api.dismisser.compat.NotificationDismisserCompat;
import org.smallthingz.ui.NativeComposer;

import app.smallthings.email.feature.notification.api.sender.NotificationSender;
import app.smallthings.email.feature.notification.api.sender.compat.NotificationSenderCompat;
import app.smallthings.email.feature.search.legacy.LocalMessageSearch;
import org.openintents.openpgp.OpenPgpApiManager;
import org.openintents.openpgp.util.OpenPgpIntentStarter;
import app.smallthings.email.legacy.logging.Log;
import static app.smallthings.email.legacy.activity.compose.AttachmentPresenter.REQUEST_CODE_ATTACHMENT_URI;
import static app.smallthings.email.compat.core.android.common.camera.CameraCaptureHandler.CAMERA_PERMISSION_REQUEST_CODE;
import static app.smallthings.email.compat.core.android.common.camera.CameraCaptureHandler.REQUEST_IMAGE_CAPTURE;
import static app.smallthings.email.feature.mail.message.composer.dialog.SentFolderNotFoundConfirmationDialogFragmentFactory.ACCOUNT_UUID_ARG;
import static app.smallthings.email.feature.mail.message.composer.dialog.SentFolderNotFoundConfirmationDialogFragmentFactory.RESULT_CODE_ASSIGN_SENT_FOLDER_REQUEST_KEY;
import static app.smallthings.email.feature.mail.message.composer.dialog.SentFolderNotFoundConfirmationDialogFragmentFactory.RESULT_CODE_SEND_AND_DELETE_REQUEST_KEY;
import static app.smallthings.email.feature.notification.api.content.SentFolderNotFoundNotificationKt.SentFolderNotFoundNotification;


@SuppressWarnings("deprecation")
public class MessageCompose extends BaseActivity implements
    CancelListener, AttachmentDownloadCancelListener, OnFocusChangeListener,
    OnOpenPgpInlineChangeListener, OnOpenPgpSignOnlyChangeListener, MessageBuilder.Callback, SaveMessageTask.Callback,
    AttachmentPresenter.AttachmentsChangedListener, OnOpenPgpDisableListener, ComposerDraftDialog.Listener {

    private static final String TAG = "MessageCompose";

    public static final String ACTION_COMPOSE = "app.smallthings.email.legacy.intent.action.COMPOSE";
    public static final String ACTION_REPLY = "app.smallthings.email.legacy.intent.action.REPLY";
    public static final String ACTION_REPLY_ALL = "app.smallthings.email.legacy.intent.action.REPLY_ALL";
    public static final String ACTION_FORWARD = "app.smallthings.email.legacy.intent.action.FORWARD";
    public static final String ACTION_FORWARD_AS_ATTACHMENT = "app.smallthings.email.legacy.intent.action.FORWARD_AS_ATTACHMENT";
    public static final String ACTION_EDIT_DRAFT = "app.smallthings.email.legacy.intent.action.EDIT_DRAFT";
    public static final String ACTION_AUTOCRYPT_PEER = "org.autocrypt.PEER_ACTION";

    public static final String EXTRA_ACCOUNT = "account";
    public static final String EXTRA_MESSAGE_REFERENCE = "message_reference";
    public static final String EXTRA_MESSAGE_DECRYPTION_RESULT = "message_decryption_result";

    private static final String STATE_KEY_SOURCE_MESSAGE_PROCED =
            "app.smallthings.email.legacy.activity.MessageCompose.stateKeySourceMessageProced";
    private static final String STATE_KEY_DRAFT_ID = "app.smallthings.email.legacy.activity.MessageCompose.draftId";
    private static final String STATE_IDENTITY_CHANGED =
            "app.smallthings.email.legacy.activity.MessageCompose.identityChanged";
    private static final String STATE_DRAFT_IDENTITY_SNAPSHOT = "draftIdentitySnapshot";
    private static final String STATE_IDENTITY =
            "app.smallthings.email.legacy.activity.MessageCompose.identity";
    private static final String STATE_IN_REPLY_TO = "app.smallthings.email.legacy.activity.MessageCompose.inReplyTo";
    private static final String STATE_REFERENCES = "app.smallthings.email.legacy.activity.MessageCompose.references";
    private static final String STATE_KEY_READ_RECEIPT = "app.smallthings.email.legacy.activity.MessageCompose.messageReadReceipt";
    private static final String STATE_KEY_CHANGES_MADE_SINCE_LAST_SAVE = "app.smallthings.email.legacy.activity.MessageCompose.changesMadeSinceLastSave";
    private static final String STATE_ALREADY_NOTIFIED_USER_OF_EMPTY_SUBJECT = "alreadyNotifiedUserOfEmptySubject";
    private static final String STATE_ACTIVE_IN_APP_NOTIFICATIONS =
            "app.smallthings.email.legacy.activity.MessageCompose.activeInAppNotifications";

    private static final String FRAGMENT_WAITING_FOR_ATTACHMENT = "waitingForAttachment";
    private static final String FRAGMENT_ENCRYPTING_MESSAGE = "encryptingMessage";

    private static final int MSG_PROGRESS_ON = 1;
    private static final int MSG_PROGRESS_OFF = 2;
    private static final String STATE_COMPOSE_ACCOUNT = "composeAccount";
    private static final String STATE_OLD_DRAFT_ACCOUNT = "previousDraftAccount";
    private static final String STATE_OLD_DRAFT_ID = "previousDraftId";
    private static final String STATE_FINISH_AFTER_SAVE = "finishAfterSave";
    private static final int MSG_DISCARDED_DRAFT = 5;

    private static final int REQUEST_CODE_MASK = 0xFFFF0000;
    private static final int REQUEST_MASK_RECIPIENT_PRESENTER = (1 << 8);
    private static final int REQUEST_MASK_LOADER_HELPER = (1 << 9);
    private static final int REQUEST_MASK_ATTACHMENT_PRESENTER = (1 << 10);
    private static final int REQUEST_MASK_MESSAGE_BUILDER = (1 << 11);



    /**
     * Regular expression to remove the first localized "Re:" prefix in subjects.
     *
     * Currently:
     * - "Aw:" (german: abbreviation for "Antwort")
     */
    private static final Pattern PREFIX = Pattern.compile("^AW[:\\s]\\s*", Pattern.CASE_INSENSITIVE);

    private final MessageLoaderHelperFactory messageLoaderHelperFactory = DI.get(MessageLoaderHelperFactory.class);
    private final DefaultFolderProvider defaultFolderProvider = DI.get(DefaultFolderProvider.class);
    private final MessagingController messagingController = DI.get(MessagingController.class);
    private final LegacyAccountManager accountManager = DI.get(LegacyAccountManager.class);
    private final GetDefaultAccountId getDefaultAccountId = DI.get(GetDefaultAccountId.class);
    private final GeneralSettingsManager generalSettingsManager = DI.get(GeneralSettingsManager.class);
    private final WebViewConfigProvider webViewConfigProvider = DI.get(WebViewConfigProvider.class);
    private final DisplayHtml displayHtml = DI.get(DisplayHtmlUiFactory.class).createForMessageCompose();
    private final HtmlSignatureSanitizer htmlSignatureSanitizer = DI.get(HtmlSignatureSanitizer.class);

    private final IntentDataMapper indentDataMapper = DI.get(IntentDataMapper.class);

    private final Contacts contacts = DI.get(Contacts.class);

    private final CameraCaptureHandler cameraCaptureHandler = DI.get(CameraCaptureHandler.class);
    private final FeatureFlagProvider featureFlagProvider = DI.get(FeatureFlagProvider.class);
    private final NotificationSender notificationSender = DI.get(NotificationSender.class);
    private final NotificationSenderCompat notificationSenderCompat = new NotificationSenderCompat(notificationSender);
    private final NotificationDismisser notificationDismisser = DI.get(NotificationDismisser.class);
    private final ConnectivityManager connectivityManager = DI.get(ConnectivityManager.class);

    private final NotificationDismisserCompat notificationDismisserCompat =
        new NotificationDismisserCompat(notificationDismisser);
    private final SentFolderNotFoundConfirmationDialogFragmentFactory sentFolderNotFoundDialogFragmentFactory =
        DI.get(SentFolderNotFoundConfirmationDialogFragmentFactory.class);

    private final Set<Integer> activeInAppNotifications = new HashSet<>();

    private QuotedMessagePresenter quotedMessagePresenter;
    private MessageLoaderHelper messageLoaderHelper;
    private AttachmentPresenter attachmentPresenter;
    private SizeFormatter sizeFormatter;

    /**
     * The account used for message composition.
     */
    private LegacyAccount account;
    private Identity identity;
    private boolean draftIdentitySnapshot;
    private boolean identityChanged = false;
    private boolean signatureChanged = false;

    // relates to the message being replied to, forwarded, or edited TODO split up?
    private MessageReference relatedMessageReference;
    private Flag relatedFlag = null;
    /**
     * Indicates that the source message has been processed at least once and should not
     * be processed on any subsequent loads. This protects us from adding attachments that
     * have already been added from the restore of the view state.
     */
    private boolean relatedMessageProcessed = false;
    private boolean sourceFailed;
    private boolean continuedWithoutSource;
    private NativeLegacyDialogSheet sourceRecovery;

    private boolean isReply() {
        return action == Action.REPLY || action == Action.REPLY_ALL;
    }

    private void focusInitialEditor(RecipientMvpView recipientMvpView) {
        boolean toAdded = !recipientMvpView.getToRecipients().isEmpty();
        boolean hasSubject = subjectView.length() != 0;
        NativeComposer.Focus field = NativeComposer.isAvailable()
                ? NativeComposer.editorFocus(toAdded, hasSubject)
                : !toAdded ? NativeComposer.Focus.TO : !hasSubject ? NativeComposer.Focus.SUBJECT : NativeComposer.Focus.BODY;
        switch (field) {
            case TO: recipientMvpView.requestFocusOnToField(); break;
            case SUBJECT: subjectView.requestFocus(); break;
            case BODY: messageContentView.requestFocus(); break;
        }
    }

    private boolean requiresMessageSource() {
        return isReply() || action == Action.FORWARD || action == Action.FORWARD_AS_ATTACHMENT;
    }

    private boolean sourcePending(boolean interactive) {
        if (!requiresMessageSource() || relatedMessageProcessed) return false;
        if (interactive) {
            if (sourceFailed) showSourceRecovery();
            else Toast.makeText(this, R.string.status_loading_more, Toast.LENGTH_SHORT).show();
        }
        return true;
    }

    private MessageLoaderCallbacks messageLoaderCallbacks;
    private MessageViewInfo currentMessageViewInfo;

    private RecipientPresenter recipientPresenter;
    private MessageBuilder currentMessageBuilder;
    private ReplyToPresenter replyToPresenter;
    private boolean finishAfterDraftSaved;
    private boolean alreadyNotifiedUserOfEmptySubject = false;
    private boolean changesMadeSinceLastSave = false;

    private Long draftMessageId = null;

    private Action action;

    private boolean requestReadReceipt = false;

    private NativeComposerIdentityDropdown identityDropdown;
    private EditText subjectView;
    private EditText signatureView;
    private NativeMessageBodyView signatureHtmlPreview;
    private EditText messageContentView;
    private View composeContent;
    private LinearLayout attachmentsView;

    private String referencedMessageIds;
    private String repliedToMessageId;

    // The currently used message format.
    private SimpleMessageFormat currentMessageFormat;

    private boolean isInSubActivity = false;

    private boolean navigateUp;

    private static final String FRAGMENT_QUEUEING_MESSAGE = "queueingMessage";
    private String composerSession = UUID.randomUUID().toString();
    private String composerAction;
    private String draftRevision;
    private ComposeRecoveryDialog recovery;
    private SendPreparation buildingSend;
    private SendMessageTask pendingSend;
    private SaveMessageTask pendingSave;
    private DraftKey previousDraft;

    private boolean hasPendingWrite() {
        return currentMessageBuilder != null || pendingSave != null || isSending();
    }

    private boolean isSending() {
        return buildingSend != null || pendingSend != null;
    }
    private NativeMailMenu nativeAttachmentMenu;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            composerSession = savedInstanceState.getString("composeSession", composerSession);
            composerAction = savedInstanceState.getString("composeAction");
            draftRevision = savedInstanceState.getString("composeDraftRevision");
        }
        cameraCaptureHandler.restoreInstanceState(savedInstanceState);

        setLayout(R.layout.message_compose);
        ViewStub contentContainer = findViewById(R.id.message_compose_content);

        sizeFormatter = new SizeFormatter(getResources());

        ThemeManager themeManager = getThemeManager();
        int messageComposeThemeResourceId = themeManager.getMessageComposeThemeResourceId();
        ContextThemeWrapper themeContext = new ContextThemeWrapper(this, messageComposeThemeResourceId);

        LayoutInflater themedLayoutInflater = LayoutInflater.from(themeContext);
        contentContainer.setLayoutInflater(themedLayoutInflater);
        composeContent = contentContainer.inflate();

        initializeActionBar();

        // on api level 15, setContentView() shows the progress bar for some reason...
        setProgressBarIndeterminateVisibility(false);

        final Intent intent = getIntent();
        if (savedInstanceState != null && savedInstanceState.getBoolean("continuedWithoutSource")) {
            continuedWithoutSource = true;
            intent.setAction(ACTION_COMPOSE).removeExtra(EXTRA_MESSAGE_REFERENCE);
            intent.putExtra(EXTRA_ACCOUNT, savedInstanceState.getString(STATE_COMPOSE_ACCOUNT));
        }
        fetchAccount(intent);
        if (savedInstanceState != null && savedInstanceState.containsKey(STATE_COMPOSE_ACCOUNT)) {
            AccountId restored = AccountIdFactory.INSTANCE.of(savedInstanceState.getString(STATE_COMPOSE_ACCOUNT));
            account = accountManager.findById(restored);
            if (account == null) {
                Toast.makeText(this, R.string.status_invalid_id_error, Toast.LENGTH_LONG).show();
                finish();
                return;
            }
            if (ACTION_EDIT_DRAFT.equals(intent.getAction()) && relatedMessageReference != null &&
                    !relatedMessageReference.getAccountId().equals(restored)) {
                relatedMessageReference = null;
            }
            if (savedInstanceState.containsKey(STATE_OLD_DRAFT_ACCOUNT)) {
                previousDraft = new DraftKey(AccountIdFactory.INSTANCE.of(savedInstanceState.getString(STATE_OLD_DRAFT_ACCOUNT)),
                        savedInstanceState.getLong(STATE_OLD_DRAFT_ID));
            }
            finishAfterDraftSaved = savedInstanceState.getBoolean(STATE_FINISH_AFTER_SAVE);
        }

        if (account == null) {
            AccountId defaultAccountId = getDefaultAccountId.invoke();
            if (defaultAccountId != null) {
                account = accountManager.findById(defaultAccountId);
            }
        }

        if (account == null) {
            /*
             * There are no accounts set up. This should not have happened. Prompt the
             * user to set up an account as an acceptable bailout.
             */
            MessageHomeActivity.launch(this);
            changesMadeSinceLastSave = false;
            finish();
            return;
        }

        initializeInAppNotificationFragment();

        identityDropdown = new NativeComposerIdentityDropdown(
                findViewById(R.id.identity_dropdown), findViewById(R.id.identity_label), findViewById(R.id.identity),
                accountManager, DI.get(IdentityFormatter.class), this::canChooseIdentity, this::onAccountChosen);

        ReplyToView replyToView = new ReplyToView(this);
        replyToPresenter = new ReplyToPresenter(replyToView);

        RecipientMvpView recipientMvpView = new RecipientMvpView(this);
        messageLoaderCallbacks = new MessageComposeMessageLoaderCallback(recipientMvpView);
        ComposePgpInlineDecider composePgpInlineDecider = new ComposePgpInlineDecider();
        ComposePgpEnableByDefaultDecider composePgpEnableByDefaultDecider = new ComposePgpEnableByDefaultDecider();

        OpenPgpApiManager openPgpApiManager = new OpenPgpApiManager(getApplicationContext(), this);
        recipientPresenter = new RecipientPresenter(getApplicationContext(), getSupportLoaderManager(),
                openPgpApiManager, recipientMvpView, account, composePgpInlineDecider, composePgpEnableByDefaultDecider,
                AutocryptStatusInteractor.Companion.getInstance(), new ReplyToParser(),
                DI.get(AutocryptDraftStateHeaderParser.class));
        recipientPresenter.asyncUpdateCryptoStatus();


        subjectView = findViewById(R.id.subject);
        subjectView.getInputExtras(true).putBoolean("allowEmoji", true);
        applyIncognitoKeyboardSetting(subjectView);

        EditText upperSignature = findViewById(R.id.upper_signature);
        EditText lowerSignature = findViewById(R.id.lower_signature);
        applyIncognitoKeyboardSetting(upperSignature);
        applyIncognitoKeyboardSetting(lowerSignature);
        final NativeMessageBodyView upperSignaturePreview = findViewById(R.id.upper_signature_html_preview);
        final NativeMessageBodyView lowerSignaturePreview = findViewById(R.id.lower_signature_html_preview);


        QuotedMessageMvpView quotedMessageMvpView = new QuotedMessageMvpView(this);
        quotedMessagePresenter = new QuotedMessagePresenter(this, quotedMessageMvpView, account);
        attachmentPresenter = new AttachmentPresenter(getApplicationContext(), attachmentMvpView,
                getSupportLoaderManager(), this);

        messageContentView = findViewById(R.id.message_content);
        messageContentView.getInputExtras(true).putBoolean("allowEmoji", true);
        applyIncognitoKeyboardSetting(messageContentView);

        attachmentsView = findViewById(R.id.attachments);

        TextWatcher draftNeedsChangingTextWatcher = new SimpleTextWatcher() {
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                changesMadeSinceLastSave = true;
            }
        };

        TextWatcher signTextWatcher = new SimpleTextWatcher() {
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                changesMadeSinceLastSave = true;
                signatureChanged = true;
            }
        };

        replyToView.addTextChangedListener(draftNeedsChangingTextWatcher);
        recipientMvpView.addTextChangedListener(draftNeedsChangingTextWatcher);
        quotedMessageMvpView.addTextChangedListener(draftNeedsChangingTextWatcher);
        quotedMessageMvpView.addTextChangedListener(new WrapUriTextWatcher());

        subjectView.addTextChangedListener(draftNeedsChangingTextWatcher);
        subjectView.addTextChangedListener(
            new RecipientExpanderListener(
                recipientPresenter::isRecipientExpanderExpanded,
                this::triggerNonRecipientFieldFocused
            )
        );

        messageContentView.addTextChangedListener(draftNeedsChangingTextWatcher);
        messageContentView.addTextChangedListener(new WrapUriTextWatcher());
        messageContentView.addTextChangedListener(
            new RecipientExpanderListener(
                recipientPresenter::isRecipientExpanderExpanded,
                this::triggerNonRecipientFieldFocused
            )
        );

        /*
         * We set this to invisible by default. Other methods will turn it back on if it's
         * needed.
         */

        quotedMessagePresenter.showOrHideQuotedText(QuotedTextMode.NONE);

        subjectView.setOnFocusChangeListener(this);
        messageContentView.setOnFocusChangeListener(this);

        if (savedInstanceState != null) {
            /*
             * This data gets used in onCreate, so grab it here instead of onRestoreInstanceState
             */
            relatedMessageProcessed = savedInstanceState.getBoolean(STATE_KEY_SOURCE_MESSAGE_PROCED, false);
        }

        IntentData intentData = indentDataMapper.initFromIntent(intent);

        if (intentData.getMailToUri() != null) {
            Uri uri = intentData.getMailToUri();
            if (MailTo.isMailTo(uri)) {
                MailTo mailTo = MailTo.parse(uri);
                initializeFromMailto(mailTo);
            }
        }

        if (intentData.getExtraText() != null && messageContentView.getText().length() == 0) {
            messageContentView.setText(CrLfConverter.toLf(intentData.getExtraText()));
        }

        String intentType = intentData.getIntentType();
        // Restored state owns the current attachments, including any files the user removed.
        if (savedInstanceState == null && intentType != null) {
            for (Uri uri : intentData.getExtraStream()) {
                attachmentPresenter.addExternalAttachment(uri, intentType);
            }
        }


        if (intentData.getSubject() != null && subjectView.getText().length() == 0) {
            subjectView.setText(intentData.getSubject());
        }

        if (intentData.getShouldInitFromSendOrViewIntent()) {
            recipientPresenter.initFromSendOrViewIntent(intent);
        }

        if (intentData.getTrustId() != null) {
            recipientPresenter.initFromTrustIdAction(intentData.getTrustId());
        }

        if (intentData.getStartedByExternalIntent()) {
            action = Action.COMPOSE;
            changesMadeSinceLastSave = true;
        } else {
            String action = intent.getAction();
            if (ACTION_COMPOSE.equals(action)) {
                this.action = Action.COMPOSE;
            } else if (ACTION_REPLY.equals(action)) {
                this.action = Action.REPLY;
            } else if (ACTION_REPLY_ALL.equals(action)) {
                this.action = Action.REPLY_ALL;
            } else if (ACTION_FORWARD.equals(action)) {
                this.action = Action.FORWARD;
            } else if (ACTION_FORWARD_AS_ATTACHMENT.equals(action)) {
                this.action = Action.FORWARD_AS_ATTACHMENT;
            } else if (ACTION_EDIT_DRAFT.equals(action)) {
                this.action = Action.EDIT_DRAFT;
            } else {
                // This shouldn't happen
                Log.w(TAG, "MessageCompose was started with an unsupported action");
                this.action = Action.COMPOSE;
            }
        }

        // Let Android restore the active editor, selection and IME on recreation.
        if (savedInstanceState == null && action == Action.COMPOSE) {
            focusInitialEditor(recipientMvpView);
        }

        if (savedInstanceState != null && requiresMessageSource()) {
            // Older Activities could mark a source processed before its recipient loaders finished.
            sourceFailed = savedInstanceState.getBoolean("composeSourceFailed") ||
                    (relatedMessageProcessed && !savedInstanceState.containsKey("composeSourceFailed"));
            if (sourceFailed) relatedMessageProcessed = false;
        }
        if (identity == null) {
            identity = account.getIdentity(0);
        }

        if (account.isSignatureBeforeQuotedText()) {
            signatureView = upperSignature;
            signatureHtmlPreview = upperSignaturePreview;
            lowerSignature.setVisibility(View.GONE);
            lowerSignaturePreview.setVisibility(View.GONE);
        } else {
            signatureView = lowerSignature;
            signatureHtmlPreview = lowerSignaturePreview;
            upperSignature.setVisibility(View.GONE);
            upperSignaturePreview.setVisibility(View.GONE);
        }
        signatureHtmlPreview.configure(webViewConfigProvider.createForMessageCompose());
        updateSignature();
        signatureView.addTextChangedListener(signTextWatcher);

        if (!identity.getSignatureUse()) {
            signatureView.setVisibility(View.GONE);
            signatureHtmlPreview.setVisibility(View.GONE);
        }

        requestReadReceipt = account.isMessageReadReceipt();

        updateFrom();
        replyToPresenter.setIdentity(identity);

        if (isDraftInitializationPending()) {
            composeContent.setVisibility(View.INVISIBLE);
        }

        if (!relatedMessageProcessed) {
            if (action == Action.REPLY || action == Action.REPLY_ALL ||
                    action == Action.FORWARD || action == Action.FORWARD_AS_ATTACHMENT) {
                if (!sourceFailed) startSourceLoad(intent);
            }
        }

        if (action == Action.REPLY || action == Action.REPLY_ALL) {
            relatedFlag = Flag.ANSWERED;
        } else if (action == Action.FORWARD || action == Action.FORWARD_AS_ATTACHMENT) {
            relatedFlag = Flag.FORWARDED;
        }

        updateMessageFormat();

        // Set font size of input controls
        int fontSize = LegacyMail.getFontSizes().getMessageComposeInput();
        replyToView.setFontSizes(LegacyMail.getFontSizes(), fontSize);
        recipientMvpView.setFontSizes(LegacyMail.getFontSizes(), fontSize);
        quotedMessageMvpView.setFontSizes(LegacyMail.getFontSizes(), fontSize);
        if(generalSettingsManager.getConfig().getDisplay().getVisualSettings().isUseMessageViewFixedWidthFont())
            messageContentView.setTypeface(Typeface.MONOSPACE);
        LegacyMail.getFontSizes().setViewTextSize(messageContentView, fontSize);
        LegacyMail.getFontSizes().setViewTextSize(signatureView, fontSize);


        updateMessageFormat();

        setTitle();

        Object retained = getLastCustomNonConfigurationInstance();
        if (retained instanceof SendMessageTask) {
            pendingSend = (SendMessageTask) retained;
        } else if (retained instanceof SaveMessageTask) {
            pendingSave = (SaveMessageTask) retained;
        } else if (retained instanceof SendPreparation) {
            buildingSend = (SendPreparation) retained;
            currentMessageBuilder = buildingSend.builder;
        } else {
            currentMessageBuilder = (MessageBuilder) retained;
        }
        recovery = new ComposeRecoveryDialog(this, messagingController, id -> {
            if (id.equals(composerAction)) composerAction = null;
            return Unit.INSTANCE;
        });
        setupSentFolderNotFoundDialogResults();

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (identityDropdown != null && identityDropdown.dismiss()) {
                    return;
                }
                this.setEnabled(false);
                prepareToFinish(false);
                if (!isFinishing()) {
                    setEnabled(true);
                }
            }
        });
    }

    @Override
    protected void onPostCreate(Bundle savedInstanceState) {
        super.onPostCreate(savedInstanceState);
        if (isFinishing()) {
            return;
        }
        recipientPresenter.startAlwaysBccLookup();

        if (pendingSend != null) {
            pendingSend.attach(this);
        } else if (pendingSave != null) {
            pendingSave.attach(this);
        }
        // A queued builder result is delivered synchronously. Restore draft ID and editor state first.
        if (currentMessageBuilder != null) {
            if (failInitialDraftLoad()) {
                return;
            }
            setProgressBarIndeterminateVisibility(true);
            if (buildingSend != null && !buildingSend.started) buildingSend.attach(this);
            else currentMessageBuilder.reattachCallback(this);
        }

        if (isFinishing() || !isDraftInitializationPending()) {
            return;
        }
        if (relatedMessageReference == null) {
            failInitialDraftLoad();
            return;
        }

        messageLoaderHelper = messageLoaderHelperFactory.createForMessageCompose(this,
                getSupportLoaderManager(), getSupportFragmentManager(), messageLoaderCallbacks);
        Parcelable cachedDecryptionResult = IntentCompat.getParcelableExtra(
                getIntent(), EXTRA_MESSAGE_DECRYPTION_RESULT, Parcelable.class);
        internalMessageHandler.sendEmptyMessage(MSG_PROGRESS_ON);
        messageLoaderHelper.asyncStartOrResumeLoadingMessage(
                relatedMessageReference, cachedDecryptionResult, true);
    }

    private void startSourceLoad(Intent intent) {
        messageLoaderHelper = messageLoaderHelperFactory.createForMessageCompose(this,
                getSupportLoaderManager(), getSupportFragmentManager(), messageLoaderCallbacks);
        internalMessageHandler.sendEmptyMessage(MSG_PROGRESS_ON);

        if (action == Action.FORWARD_AS_ATTACHMENT) {
            messageLoaderHelper.asyncStartOrResumeLoadingMessageMetadata(relatedMessageReference);
        } else {
            Parcelable cachedDecryptionResult = IntentCompat.getParcelableExtra(
                intent,
                EXTRA_MESSAGE_DECRYPTION_RESULT,
                Parcelable.class
            );
            messageLoaderHelper.asyncStartOrResumeLoadingMessage(
                    relatedMessageReference, cachedDecryptionResult);
        }
    }

    private void closeSourceRecovery() {
        NativeLegacyDialogSheet sheet = sourceRecovery;
        sourceRecovery = null;
        if (sheet != null) {
            sheet.getDialog().dismiss();
            sheet.close();
        }
    }

    private void showSourceRecovery() {
        if (sourceRecovery != null || isFinishing() || isDestroyed()) return;
        sourceRecovery = NativeLegacyDialogSheet.confirmation(this,
                getString(R.string.compose_source_unavailable), getString(R.string.compose_source_recovery_details),
                getString(R.string.messageview_decrypt_retry), getString(R.string.compose_continue_as_new), this::resolveSourceRecovery, this::closeSourceRecovery);
        sourceRecovery.getDialog().show();
        sourceRecovery.setOwnerResumed(true);
    }

    private void resolveSourceRecovery(int which) {
        if (sourceRecovery == null) return;
        closeSourceRecovery();
        if (!sourceFailed || !requiresMessageSource() || isFinishing() || isDestroyed()) return;
        if (messageLoaderHelper != null) {
            messageLoaderHelper.retireFailedComposeSource();
            messageLoaderHelper = null;
        }
        if (which == android.content.DialogInterface.BUTTON_POSITIVE) {
            sourceFailed = false;
            startSourceLoad(getIntent());
        } else if (which == android.content.DialogInterface.BUTTON_NEGATIVE) {
            continueWithoutSource();
        }
    }

    private void continueWithoutSource() {
        attachmentPresenter.attachmentProgressDialogCancelled();
        continuedWithoutSource = true;
        action = Action.COMPOSE;
        relatedMessageReference = null;
        relatedFlag = null;
        repliedToMessageId = null;
        referencedMessageIds = null;
        currentMessageViewInfo = null;
        relatedMessageProcessed = true;
        sourceFailed = false;
        getIntent().setAction(ACTION_COMPOSE).removeExtra(EXTRA_MESSAGE_REFERENCE);
        getIntent().putExtra(EXTRA_ACCOUNT, account.getId().toString());
        for (int fieldId : new int[]{R.id.to, R.id.cc}) {
            RecipientSelectView field = findViewById(fieldId);
            for (RecipientSelectView.Recipient recipient : new ArrayList<>(field.getObjects())) {
                field.removeObjectSync(recipient);
            }
        }
        recipientPresenter.requireExplicitDestination();
        QuotedMessageMvpView quote = new QuotedMessageMvpView(this);
        quote.setQuotedText("");
        quotedMessagePresenter = new QuotedMessagePresenter(this, quote, account);
        quotedMessagePresenter.showOrHideQuotedText(QuotedTextMode.NONE);
        for (app.smallthings.email.legacy.activity.misc.Attachment part : attachmentPresenter.createAttachmentList()) {
            if (part.isInternalAttachment()) attachmentPresenter.onClickRemoveAttachment(part.uri);
        }
        changesMadeSinceLastSave = true;
        updateMessageFormat();
        invalidateOptionsMenu();
    }

    private boolean isDraftInitializationPending() {
        return action == Action.EDIT_DRAFT && !relatedMessageProcessed;
    }

    private boolean failInitialDraftLoad() {
        if (!isDraftInitializationPending()) {
            return false;
        }
        if (!isFinishing() && !isDestroyed()) {
            internalMessageHandler.sendEmptyMessage(MSG_PROGRESS_OFF);
            Toast.makeText(this, R.string.message_compose_draft_load_failed, Toast.LENGTH_LONG).show();
            finish();
        }
        return true;
    }

    private void setupSentFolderNotFoundDialogResults() {
        getSupportFragmentManager().setFragmentResultListener(
            RESULT_CODE_ASSIGN_SENT_FOLDER_REQUEST_KEY,
            this,
            (requestKey, result) -> {
                if (RESULT_CODE_ASSIGN_SENT_FOLDER_REQUEST_KEY.equals(requestKey)) {
                    final String accountUuid = result.getString(ACCOUNT_UUID_ARG);
                    AccountSettingsActivity.start(this,
                        Objects.requireNonNull(accountUuid),
                        AccountSettingsFragment.PREFERENCE_FOLDERS);
                }
            }
        );
        getSupportFragmentManager().setFragmentResultListener(
            RESULT_CODE_SEND_AND_DELETE_REQUEST_KEY,
            this,
            (requestKey, result) -> {
                if (RESULT_CODE_SEND_AND_DELETE_REQUEST_KEY.equals(requestKey)) {
                    String confirmedAccountUuid = result.getString(ACCOUNT_UUID_ARG);
                    if (confirmedAccountUuid != null) {
                        performSendAfterChecks(confirmedAccountUuid);
                    }
                }
            }
        );
    }

    private void fetchAccount(Intent intent) {
        String messageReferenceString = intent.getStringExtra(EXTRA_MESSAGE_REFERENCE);
        relatedMessageReference = MessageReference.parse(messageReferenceString);

        AccountId accountId = null;
        if (relatedMessageReference != null) {
            accountId = relatedMessageReference.getAccountId();
        } else {
            String accountUuid = intent.getStringExtra(EXTRA_ACCOUNT);
            if (accountUuid != null) {
                accountId = AccountIdFactory.INSTANCE.of(accountUuid);
            }
        }

        if (accountId != null) {
            account = accountManager.findById(accountId);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        attachmentPresenter.onResume();
        messagingController.addListener(messagingListener);

        if (account == null) {
            fetchAccount(getIntent());
        }
        if (account != null && identity != null && identityDropdown != null) {
            updateFrom();
        }

        dismissActiveInAppNotifications();
        triggerIfNeededSentFolderNotFoundInAppNotification();
    }

    private void triggerIfNeededSentFolderNotFoundInAppNotification() {
        if (account != null && account.isUploadSentMessages() && !account.hasSentFolder()) {
            final SentFolderNotFoundNotification notification = NotificationFactoryCoroutineCompat.create(
                continuation -> SentFolderNotFoundNotification(account.getId(), continuation)
            );
            notificationSenderCompat.send(notification, outcome -> {
                OutcomeKt.handle(
                    outcome,
                    success -> {
                        activeInAppNotifications.add(success.getRawNotificationId());
                        return Unit.INSTANCE;
                    },
                    failure -> {
                        final Throwable throwable = failure instanceof CommandExecutionFailed<?>
                            ? ((CommandExecutionFailed<?>) failure).getThrowable()
                            : null;
                        Log.e(TAG, throwable, "Failed to send in-app notification. Failure = " + failure);
                        return Unit.INSTANCE;
                    });
            });
        }
    }

    private void dismissActiveInAppNotifications() {
        for (Integer notificationId : activeInAppNotifications) {
            notificationDismisserCompat.dismiss(
                notificationId,
                outcome -> {
                    OutcomeKt.handle(
                        outcome,
                        success -> {
                            activeInAppNotifications.remove(success.getRawNotificationId());
                            return Unit.INSTANCE;
                        },
                        failure -> {
                            final Throwable throwable = failure instanceof CommandExecutionFailed<?>
                                ? ((CommandExecutionFailed<?>) failure).getThrowable()
                                : null;
                            Log.e(TAG, throwable, "Failed to dismiss in-app notification. Failure = " + failure);
                            return Unit.INSTANCE;
                        }
                    );
                });
        }
    }

    @Override
    protected void onDestroy() {
        if (attachmentPresenter != null) attachmentPresenter.attachmentProgressDialogCancelled();
        if (recipientPresenter != null) recipientPresenter.close();
        if (buildingSend != null) {
            buildingSend.detach(this);
            if (!isChangingConfigurations()) ComposeRecoveryDialog.relinquish(buildingSend.action);
        }
        if (pendingSend != null) pendingSend.detach(this);
        if (pendingSave != null) pendingSave.detach(this);
        if (messageLoaderHelper != null) {
            if (isChangingConfigurations()) {
                messageLoaderHelper.onDestroyChangingConfigurations();
            } else {
                messageLoaderHelper.onDestroy();
            }
        }
        cancelComposerUiInput();
        if (identityDropdown != null) identityDropdown.close();
        NativeComposerToolbar toolbar = findViewById(app.smallthings.email.android.R.id.toolbar);
        if (toolbar != null) toolbar.close();
        super.onDestroy();
    }

    @Override
    public void onPause() {
        super.onPause();
        closeSourceRecovery();
        if (recovery != null) recovery.close();
        cancelComposerUiInput();
        messagingController.removeListener(messagingListener);

        boolean isPausingOnConfigurationChange = isChangingConfigurations() ||
                (getChangingConfigurations() & ActivityInfo.CONFIG_ORIENTATION) == ActivityInfo.CONFIG_ORIENTATION;
        boolean isCurrentlyBuildingMessage = currentMessageBuilder != null;

        if (isPausingOnConfigurationChange || isCurrentlyBuildingMessage || hasPendingWrite() || isInSubActivity) {
            return;
        }

        checkToSaveDraftImplicitly();
    }

    /**
     * The framework handles most of the fields, but we need to handle stuff that we
     * dynamically show and hide:
     * Attachment list,
     * Cc field,
     * Bcc field,
     * Quoted text,
     */
    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("composeSourceFailed", sourceFailed);
        outState.putBoolean("continuedWithoutSource", continuedWithoutSource);
        outState.putString("composeSession", composerSession);
        outState.putString("composeAction", composerAction);
        outState.putString("composeDraftRevision", draftRevision);

        if (account != null) outState.putString(STATE_COMPOSE_ACCOUNT, account.getId().toString());
        if (previousDraft != null) {
            outState.putString(STATE_OLD_DRAFT_ACCOUNT, previousDraft.account.toString());
            outState.putLong(STATE_OLD_DRAFT_ID, previousDraft.id);
        }
        outState.putBoolean(STATE_FINISH_AFTER_SAVE, finishAfterDraftSaved);
        outState.putBoolean(STATE_KEY_SOURCE_MESSAGE_PROCED, relatedMessageProcessed);
        if (draftMessageId != null) {
            outState.putLong(STATE_KEY_DRAFT_ID, draftMessageId);
        }
        outState.putParcelable(STATE_IDENTITY, identity);
        outState.putBoolean(STATE_DRAFT_IDENTITY_SNAPSHOT, draftIdentitySnapshot);
        outState.putBoolean(STATE_IDENTITY_CHANGED, identityChanged);
        outState.putString(STATE_IN_REPLY_TO, repliedToMessageId);
        outState.putString(STATE_REFERENCES, referencedMessageIds);
        outState.putBoolean(STATE_KEY_READ_RECEIPT, requestReadReceipt);
        outState.putBoolean(STATE_KEY_CHANGES_MADE_SINCE_LAST_SAVE, changesMadeSinceLastSave);
        outState.putBoolean(STATE_ALREADY_NOTIFIED_USER_OF_EMPTY_SUBJECT, alreadyNotifiedUserOfEmptySubject);
        outState.putIntegerArrayList(STATE_ACTIVE_IN_APP_NOTIFICATIONS, new ArrayList<>(activeInAppNotifications));

        replyToPresenter.onSaveInstanceState(outState);
        recipientPresenter.onSaveInstanceState(outState);
        quotedMessagePresenter.onSaveInstanceState(outState);
        attachmentPresenter.onSaveInstanceState(outState);
        cameraCaptureHandler.saveInstanceState(outState);
    }

    @Override
    public Object onRetainCustomNonConfigurationInstance() {
        if (pendingSend != null) {
            pendingSend.detach(this);
            return pendingSend;
        }
        if (pendingSave != null) {
            pendingSave.detach(this);
            return pendingSave;
        }
        if (buildingSend != null) buildingSend.detach(this);
        if (currentMessageBuilder != null && (buildingSend == null || buildingSend.started)) {
            currentMessageBuilder.detachCallback();
        }
        return buildingSend != null ? buildingSend : currentMessageBuilder;
    }

    @Override
    protected void onRestoreInstanceState(@NonNull Bundle savedInstanceState) {
        super.onRestoreInstanceState(savedInstanceState);

        attachmentsView.removeAllViews();

        requestReadReceipt = savedInstanceState.getBoolean(STATE_KEY_READ_RECEIPT);

        replyToPresenter.onRestoreInstanceState(savedInstanceState);
        recipientPresenter.onRestoreInstanceState(savedInstanceState);
        quotedMessagePresenter.onRestoreInstanceState(savedInstanceState);
        attachmentPresenter.onRestoreInstanceState(savedInstanceState);

        if (savedInstanceState.containsKey(STATE_KEY_DRAFT_ID)) {
            draftMessageId = savedInstanceState.getLong(STATE_KEY_DRAFT_ID);
        } else {
            draftMessageId = null;
        }
        identity = BundleCompat.getParcelable(savedInstanceState, STATE_IDENTITY, Identity.class);
        draftIdentitySnapshot = savedInstanceState.getBoolean(STATE_DRAFT_IDENTITY_SNAPSHOT, action == Action.EDIT_DRAFT);
        identityChanged = savedInstanceState.getBoolean(STATE_IDENTITY_CHANGED);
        repliedToMessageId = savedInstanceState.getString(STATE_IN_REPLY_TO);
        referencedMessageIds = savedInstanceState.getString(STATE_REFERENCES);
        changesMadeSinceLastSave = savedInstanceState.getBoolean(STATE_KEY_CHANGES_MADE_SINCE_LAST_SAVE);
        alreadyNotifiedUserOfEmptySubject = savedInstanceState.getBoolean(STATE_ALREADY_NOTIFIED_USER_OF_EMPTY_SUBJECT);
        final List<Integer> activeInAppNotifications = savedInstanceState
                .getIntegerArrayList(STATE_ACTIVE_IN_APP_NOTIFICATIONS);
        if (activeInAppNotifications != null && !activeInAppNotifications.isEmpty()) {
            this.activeInAppNotifications.addAll(activeInAppNotifications);
        }

        updateFrom();

        updateMessageFormat();
    }

    private void setTitle() {
        Action heading = action;
        if (NativeComposer.isAvailable()) {
            NativeComposer.Mode mode = NativeComposer.Mode.valueOf(action.name());
            heading = Action.valueOf(NativeComposer.title(mode).name());
        }
        setTitle(heading.getTitleResource());
    }

    @Nullable
    private MessageBuilder createMessageBuilder(boolean isDraft) {
        if (account == null || isDraftInitializationPending()) {
            return null;
        }
        final LegacyAccount privacyAccount = accountManager.findById(account.getId());
        if (privacyAccount == null) {
            return null;
        }
        quotedMessagePresenter.onSwitchAccount(privacyAccount);
        MessageBuilder builder;

        ComposeCryptoStatus cryptoStatus = recipientPresenter.getCurrentCachedCryptoStatus();
        if (cryptoStatus == null) {
            Log.w(TAG, "Couldn't retrieve crypto status; not creating MessageBuilder!");
            return null;
        }

        boolean shouldUsePgpMessageBuilder = cryptoStatus.isOpenPgpConfigured();
        if (shouldUsePgpMessageBuilder) {
            SendErrorState maybeSendErrorState = cryptoStatus.getBuildErrorStateOrNull(isDraft);
            if (maybeSendErrorState != null) {
                recipientPresenter.showPgpSendError(maybeSendErrorState);
                return null;
            }

            PgpMessageBuilder pgpBuilder = PgpMessageBuilder.newInstance();
            recipientPresenter.builderSetProperties(pgpBuilder, cryptoStatus);
            builder = pgpBuilder;
        } else {
            builder = SimpleMessageBuilder.newInstance();
            recipientPresenter.builderSetProperties(builder);
        }

        builder.setSubject(Utility.stripNewLines(subjectView.getText().toString()))
                .setSentDate(new Date())
                .setHideTimeZone(privacyAccount.isHideTimeZone())
                .setUserAgent(privacyAccount.isHideUserAgent() ? null
                        : DI.get(CoreResourceProvider.class).userAgent(privacyAccount))
                .setInReplyTo(repliedToMessageId)
                .setReferences(referencedMessageIds)
                .setRequestReadReceipt(requestReadReceipt)
                .setIdentity(identity)
                .setReplyTo(replyToPresenter.getAddresses())
                .setMessageFormat(currentMessageFormat)
                .setText(CrLfConverter.toCrLf(messageContentView.getText()))
                .setAttachments(attachmentPresenter.getAttachments())
                .setInlineAttachments(attachmentPresenter.getInlineAttachments())
                .setSignature(CrLfConverter.toCrLf(signatureView.getText()))
                .setSignatureBeforeQuotedText(account.isSignatureBeforeQuotedText())
                .setIdentityChanged(identityChanged)
                .setSignatureChanged(signatureChanged)
                .setCursorPosition(messageContentView.getSelectionStart())
                .setMessageReference(relatedMessageReference)
                .setDraft(isDraft)
                .setIsPgpInlineEnabled(cryptoStatus.isPgpInlineModeEnabled());

        if (!quotedMessagePresenter.builderSetProperties(builder)) {
            return null;
        }

        return builder;
    }

    private void checkToSendMessage() {
        if (hasPendingWrite() || isDraftInitializationPending() || sourcePending(true)) {
            return;
        }
        if (subjectView.getText().length() == 0 && !alreadyNotifiedUserOfEmptySubject) {
            Toast.makeText(this, R.string.empty_subject, Toast.LENGTH_LONG).show();
            alreadyNotifiedUserOfEmptySubject = true;
            return;
        }

        if (replyToPresenter.isNotReadyForSending()) {
            return;
        }

        if (recipientPresenter.checkRecipientsOkForSending()) {
            return;
        }

        if (attachmentPresenter.checkOkForSendingOrDraftSaving(WaitingAction.SEND)) {
            return;
        }

        performSendAfterChecks();
    }

    private void checkToSaveDraftAndSave() {
        if (hasPendingWrite() || isDraftInitializationPending()) {
            return;
        }
        if (sourcePending(true) || recipientPresenter.hasUnresolvedDraftRecipients(action == Action.REPLY || action == Action.REPLY_ALL, true)) return;
        if (!account.hasDraftsFolder()) {
            Toast.makeText(this, R.string.compose_error_no_draft_folder, Toast.LENGTH_SHORT).show();
            return;
        }

        if (attachmentPresenter.checkOkForSendingOrDraftSaving(WaitingAction.SAVE)) {
            return;
        }

        finishAfterDraftSaved = true;
        performSaveAfterChecks();
    }

    private void checkToSaveDraftImplicitly() {
        if (hasPendingWrite() || account == null || isDraftInitializationPending()) {
            return;
        }
        if (!account.hasDraftsFolder()) {
            return;
        }

        if (!changesMadeSinceLastSave) {
            return;
        }

        if (attachmentPresenter.hasMissingDraftParts() || attachmentPresenter.deferImplicitSaveIfNeeded()) {
            // Saving now would remove the parts that were not downloaded from the server.
            return;
        }

        finishAfterDraftSaved = false;
        performSaveAfterChecks();
    }

    private void performSaveAfterChecks() {
        if (hasPendingWrite() || sourcePending(false) || recipientPresenter.hasUnresolvedDraftRecipients(action == Action.REPLY || action == Action.REPLY_ALL, false)) return;
        currentMessageBuilder = createMessageBuilder(true);
        if (currentMessageBuilder != null) {
            setProgressBarIndeterminateVisibility(true);
            showQueueProgress();
            currentMessageBuilder.buildAsync(this);
        }
    }

    public void performSendAfterChecks() {
        performSendAfterChecks(null);
    }

    private void performSendAfterChecks(String confirmedAccountUuid) {
        if (account == null || isDraftInitializationPending()) {
            return;
        }
        if (hasPendingWrite()) return;

        if (sourcePending(true) || recipientPresenter.hasUnresolvedRecipients(true)) return;
        if (confirmedAccountUuid != null && !account.getId().toString().equals(confirmedAccountUuid)) return;
        AccountId expected = account.getId();
        recovery.check(expected, composerAction, draftMessageId, composerSession, () -> account != null && expected.equals(account.getId()) &&
                !hasPendingWrite() && !isFinishing(), () -> beginCheckedSend(confirmedAccountUuid));
    }

    private void beginCheckedSend(String confirmedAccountUuid) {
        if (hasPendingWrite() || account == null || isDraftInitializationPending()) return;
        if (sourcePending(true) || recipientPresenter.hasUnresolvedRecipients(true)) return;
        if (confirmedAccountUuid != null && !account.getId().toString().equals(confirmedAccountUuid)) return;

        if (confirmedAccountUuid == null && account.isUploadSentMessages() && !account.hasSentFolder()) {
            sentFolderNotFoundDialogFragmentFactory.show(account.getId().toString(), getSupportFragmentManager());
            return;
        }

        if (!connectivityManager.isNetworkAvailable()) {
            Toast.makeText(this, R.string.no_network_message_will_be_sent_later_toast, Toast.LENGTH_LONG).show();
        }

        currentMessageBuilder = createMessageBuilder(false);
        if (currentMessageBuilder != null) {
            composerAction = UUID.randomUUID().toString();
            buildingSend = new SendPreparation(currentMessageBuilder, account.getId(), draftMessageId,
                    relatedMessageReference, relatedFlag, composerSession, composerAction, draftRevision, messagingController);
            setProgressBarIndeterminateVisibility(true);
            showQueueProgress();
            ComposeRecoveryDialog.claim(composerAction);
            buildingSend.attach(this);
            buildingSend.execute();
        }
    }

    private void showEncryptedMessageProgressIndicatorIfNeeded() {
        ComposeCryptoStatus cryptoStatus = recipientPresenter.getCurrentCachedCryptoStatus();
        boolean hasAttachments = !attachmentPresenter.getAttachments().isEmpty();
        if (cryptoStatus == null || !cryptoStatus.isEncryptionEnabled() || !hasAttachments) {
            return;
        }

        FragmentManager fragmentManager = getSupportFragmentManager();
        if (fragmentManager.findFragmentByTag(FRAGMENT_ENCRYPTING_MESSAGE) != null) {
            return;
        }

        ProgressDialogFragment fragment = ProgressDialogFragment.Companion.newInstance(
                getString(R.string.fetching_attachment_dialog_title_send),
                getString(R.string.message_compose_encrypting_message));
        fragment.setCancelable(false);
        fragment.show(fragmentManager, FRAGMENT_ENCRYPTING_MESSAGE);
    }

    private void dismissEncryptedMessageProgressIndicator() {
        Fragment fragment = getSupportFragmentManager().findFragmentByTag(FRAGMENT_ENCRYPTING_MESSAGE);
        if (fragment instanceof ProgressDialogFragment) {
            ((ProgressDialogFragment) fragment).dismiss();
        }
    }

    private void onDiscard() {
        if (hasPendingWrite()) return;
        if (isDraftInitializationPending()) {
            finish();
            return;
        }
        if (draftMessageId != null) {
            messagingController.deleteDraft(account.getId(), draftMessageId);
        }
        internalMessageHandler.sendEmptyMessage(MSG_DISCARDED_DRAFT);
        finishWithoutChanges();
    }

    private void finishWithoutChanges() {
        draftMessageId = null;
        changesMadeSinceLastSave = false;

        if (navigateUp) {
            openDefaultFolder();
        } else {
            finish();
        }
    }

    private void onReadReceipt() {
        CharSequence txt;
        if (!requestReadReceipt) {
            txt = getString(R.string.read_receipt_enabled);
            requestReadReceipt = true;
        } else {
            txt = getString(R.string.read_receipt_disabled);
            requestReadReceipt = false;
        }
        Context context = getApplicationContext();
        Toast toast = Toast.makeText(context, txt, Toast.LENGTH_SHORT);
        toast.show();
    }

    public void showContactPicker(int requestCode) {
        requestCode |= REQUEST_MASK_RECIPIENT_PRESENTER;
        isInSubActivity = true;
        startActivityForResult(ContactIntentHelper.getContactPickerIntent(), requestCode);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        isInSubActivity = false;

        // Only if none of the high 16 bits are set it might be one of our request codes
        if ((requestCode & REQUEST_CODE_MASK) == 0) {
            if ((requestCode & REQUEST_MASK_MESSAGE_BUILDER) == REQUEST_MASK_MESSAGE_BUILDER) {
                requestCode ^= REQUEST_MASK_MESSAGE_BUILDER;
                if (currentMessageBuilder == null) {
                    Log.e(TAG, "Got a message builder activity result for no message builder, " +
                            "this is an illegal state!");
                    return;
                }
                if (!isSending()) showEncryptedMessageProgressIndicatorIfNeeded();
                currentMessageBuilder.onActivityResult(requestCode, resultCode, data, this);
                return;
            }

            if ((requestCode & REQUEST_MASK_RECIPIENT_PRESENTER) == REQUEST_MASK_RECIPIENT_PRESENTER) {
                requestCode ^= REQUEST_MASK_RECIPIENT_PRESENTER;
                recipientPresenter.onActivityResult(requestCode, resultCode, data);
                return;
            }

            if ((requestCode & REQUEST_MASK_LOADER_HELPER) == REQUEST_MASK_LOADER_HELPER) {
                requestCode ^= REQUEST_MASK_LOADER_HELPER;
                messageLoaderHelper.onActivityResult(requestCode, resultCode, data);
                return;
            }

            if ((requestCode & REQUEST_MASK_ATTACHMENT_PRESENTER) == REQUEST_MASK_ATTACHMENT_PRESENTER) {
                requestCode ^= REQUEST_MASK_ATTACHMENT_PRESENTER;
                attachmentPresenter.onActivityResult(resultCode, requestCode, data);
                return;
            }

            if (requestCode == REQUEST_IMAGE_CAPTURE && resultCode == Activity.RESULT_OK) {
                final Uri capturedImageUri = cameraCaptureHandler.getCapturedImageUri();
                if (capturedImageUri == null) {
                    Toast.makeText(this, R.string.camera_capture_lost, Toast.LENGTH_LONG).show();
                    return;
                }
                Intent intent = new Intent();
                intent.setData(capturedImageUri);
                attachmentPresenter.onActivityResult(resultCode, REQUEST_CODE_ATTACHMENT_URI, intent);
                return;
            }
        }

        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == CAMERA_PERMISSION_REQUEST_CODE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                cameraCaptureHandler.openCamera(this);
            } else {
                Toast.makeText(this,R.string.camera_permission_denied,Toast.LENGTH_LONG).show();
            }
        }
    }


    private boolean canChooseIdentity() {
        return !hasPendingWrite() && !isFinishing() && !isDestroyed() && hasWindowFocus() && !isDraftInitializationPending();
    }

    private void onAccountChosen(LegacyAccount account, Identity identity) {
        if (hasPendingWrite()) return;
        if (isDraftInitializationPending()) {
            return;
        }
        if (!this.account.getId().equals(account.getId())) {
            Log.v(TAG, "Switching account from %s to %s", this.account.getId(), account.getId());

            // on draft edit, make sure we don't keep previous message UID
            if (action == Action.EDIT_DRAFT) {
                relatedMessageReference = null;
            }

            boolean needsReplacement = changesMadeSinceLastSave || draftMessageId != null || previousDraft != null;
            if (draftMessageId != null) {
                previousDraft = new DraftKey(this.account.getId(), draftMessageId);
            }
            draftMessageId = null;
            this.account = account;
            if (previousDraft != null && previousDraft.account.equals(account.getId())) {
                draftMessageId = previousDraft.id;
                previousDraft = null;
            }

            dismissActiveInAppNotifications();
            triggerIfNeededSentFolderNotFoundInAppNotification();

            // Show CC/BCC text input field when switching to an account that always wants them
            // displayed.
            // Please note that we're not hiding the fields if the user switches back to an account
            // that doesn't have this setting checked.
            recipientPresenter.onSwitchAccount(this.account);
            quotedMessagePresenter.onSwitchAccount(this.account);

            switchToIdentity(identity);
            if (needsReplacement) checkToSaveDraftImplicitly();
            return;
        }

        switchToIdentity(identity);
    }

    private void showPopupMenu(View view) {
        PopupMenu popup = new PopupMenu(this, view);
        MenuInflater inflater = popup.getMenuInflater();
        inflater.inflate(R.menu.message_attachment_option, popup.getMenu());
        popup.getMenu().findItem(R.id.open_camera).setVisible(cameraCaptureHandler.canLaunchCamera(this));
        popup.setOnMenuItemClickListener(item -> {
            int itemId = item.getItemId();
            if (itemId == R.id.open_camera) {
                if(!cameraCaptureHandler.hasCameraPermission(this)){
                    cameraCaptureHandler.requestCameraPermission(this);
                }else {
                    cameraCaptureHandler.openCamera(this);
                }
                return true;
            } else if (itemId == R.id.attach_file) {
                attachmentPresenter.onClickAddAttachment(recipientPresenter);
                return true;
            }
            return false;
        });
        if (nativeAttachmentMenu != null) nativeAttachmentMenu.close();
        nativeAttachmentMenu = new NativeMailMenu(view, popup.getMenu());
        nativeAttachmentMenu.show();
    }

    private void switchToIdentity(Identity identity) {
        this.identity = identity;
        draftIdentitySnapshot = false;
        identityChanged = true;
        changesMadeSinceLastSave = true;
        updateFrom();
        updateSignature();
        updateMessageFormat();
        replyToPresenter.setIdentity(identity);
        recipientPresenter.onSwitchIdentity();
    }

    private void applyIncognitoKeyboardSetting(EditText editText) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }

        boolean incognitoKeyboardEnabled = generalSettingsManager.getConfig().getPrivacy().isIncognitoKeyboardEnabled();
        int imeOptions = editText.getImeOptions();
        if (incognitoKeyboardEnabled) {
            editText.setImeOptions(imeOptions | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        } else {
            editText.setImeOptions(imeOptions & ~EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        }
    }

    private void updateFrom() {
        identityDropdown.bind(account, identity, draftIdentitySnapshot);
    }

    private void updateSignature() {
        if (identity.getSignatureUse()) {
            String signature = CrLfConverter.toLf(identity.getSignature());
            signatureView.setText(signature);
            // The plain EditText can't render HTML, so for HTML signatures we hide it and
            // show a rendered preview in a WebView instead. The EditText still holds the
            // raw HTML so signatureView.getText() continues to feed the outgoing message.
            if (identity.getSignatureIsHtml() && signature != null) {
                signatureView.setVisibility(View.GONE);
                final String sanitizedSignature = htmlSignatureSanitizer.sanitize(signature);
                final String document = displayHtml.wrapMessageContent(sanitizedSignature);
                signatureHtmlPreview.displaySignature(document);
                signatureHtmlPreview.setVisibility(View.VISIBLE);
            } else {
                signatureHtmlPreview.setVisibility(View.GONE);
                signatureView.setVisibility(View.VISIBLE);
            }
        } else {
            signatureView.setVisibility(View.GONE);
            signatureHtmlPreview.setVisibility(View.GONE);
        }
    }

    @Override
    public void onFocusChange(View v, boolean hasFocus) {
        int id = v.getId();
        if (id == R.id.message_content || id == R.id.subject) {
            if (hasFocus) {
                triggerNonRecipientFieldFocused();
            }
        }
    }

    // return Unit to allow this::triggerNonRecipientFieldFocused usage with () -> Unit
    private Unit triggerNonRecipientFieldFocused() {
        replyToPresenter.onNonRecipientFieldFocused();
        recipientPresenter.onNonRecipientFieldFocused();
        return Unit.INSTANCE;
    }

    @Override
    public void onOpenPgpInlineChange(boolean enabled) {
        recipientPresenter.onCryptoPgpInlineChanged(enabled);
    }

    @Override
    public void onOpenPgpSignOnlyChange(boolean enabled) {
        recipientPresenter.onCryptoPgpSignOnlyDisabled();
    }

    @Override
    public void onOpenPgpClickDisable() {
        recipientPresenter.onCryptoPgpClickDisable();
    }

    @Override
    public void onAttachmentAdded() {
        changesMadeSinceLastSave = true;
    }

    @Override
    public void onAttachmentRemoved() {
        changesMadeSinceLastSave = true;
    }

    private void askBeforeDiscard() {
        final boolean isConfirmDiscardMessage = generalSettingsManager.getConfig().getInteraction()
            .isConfirmDiscardMessage();
        if (isConfirmDiscardMessage) {
            showDraftDecision(ComposerDraftDialog.Kind.CONFIRM_DISCARD);
        } else {
            onDiscard();
        }
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (hasPendingWrite()) return true;
        int id = item.getItemId();
        if (isDraftInitializationPending() && id != android.R.id.home) {
            return true;
        }
        if (id == android.R.id.home) {
            prepareToFinish(true);
        } else if (id == R.id.send) {
            checkToSendMessage();
        } else if (id == R.id.save) {
            checkToSaveDraftAndSave();
        } else if (id == R.id.discard) {
            askBeforeDiscard();
        } else if (id == R.id.add_from_contacts) {
            recipientPresenter.onMenuAddFromContacts();
        } else if (id == R.id.openpgp_encrypt_disable) {
            recipientPresenter.onMenuToggleEncryption();
            updateMessageFormat();
        } else if (id == R.id.openpgp_encrypt_enable) {
            recipientPresenter.onMenuToggleEncryption();
            updateMessageFormat();
        } else if (id == R.id.openpgp_inline_enable) {
            recipientPresenter.onMenuSetPgpInline(true);
            updateMessageFormat();
        } else if (id == R.id.openpgp_inline_disable) {
            recipientPresenter.onMenuSetPgpInline(false);
            updateMessageFormat();
        } else if (id == R.id.openpgp_sign_only) {
            recipientPresenter.onMenuSetSignOnly(true);
        } else if (id == R.id.openpgp_sign_only_disable) {
            recipientPresenter.onMenuSetSignOnly(false);
        } else if (id == R.id.add_attachment) {
            View attachmentMenuAnchor = findViewById(app.smallthings.email.android.R.id.toolbar).findViewById(R.id.add_attachment);
            showPopupMenu(attachmentMenuAnchor);
        } else if (id == R.id.read_receipt) {
            onReadReceipt();
        } else {
            return super.onOptionsItemSelected(item);
        }
        return true;
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        super.onCreateOptionsMenu(menu);

        if (isFinishing()) {
            return false;
        }

        getMenuInflater().inflate(R.menu.message_compose_option, menu);

        // Disable the 'Save' menu option if Drafts folder is set to -NONE-
        if (!account.hasDraftsFolder()) {
            menu.findItem(R.id.save).setEnabled(false);
        }

        bindNativeComposerMenu(menu);
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        // A queued framework callback can prepare an empty menu after creation was
        // declined while finishing. Do not update presenters or native UI on exit.
        if (isFinishing() || isDestroyed()) {
            return false;
        }
        super.onPrepareOptionsMenu(menu);

        boolean projected = recipientPresenter.bindNativeMenu(menu, isDraftInitializationPending() || hasPendingWrite());
        if (!projected) recipientPresenter.onPrepareOptionsMenu(menu);
        if (!projected && isDraftInitializationPending()) {
            for (int index = 0; index < menu.size(); index++) {
                menu.getItem(index).setEnabled(false);
            }
        }

        bindNativeComposerMenu(menu);
        return true;
    }


    private void bindNativeComposerMenu(Menu menu) {
        NativeComposerToolbar toolbar = findViewById(app.smallthings.email.android.R.id.toolbar);
        if (toolbar != null) toolbar.bindMenu(menu);
        if (nativeAttachmentMenu != null) nativeAttachmentMenu.rebind();
    }

    private void cancelComposerUiInput() {
        if (identityDropdown != null) identityDropdown.dismiss();
        if (nativeAttachmentMenu != null) {
            nativeAttachmentMenu.close();
            nativeAttachmentMenu = null;
        }
        NativeComposerToolbar toolbar = findViewById(app.smallthings.email.android.R.id.toolbar);
        if (toolbar != null) toolbar.cancelPendingNativeInput();
    }


    private void prepareToFinish(boolean shouldNavigateUp) {
        if (hasPendingWrite()) return;
        if (isDraftInitializationPending()) {
            finish();
            return;
        }
        navigateUp = shouldNavigateUp;

        if (changesMadeSinceLastSave && draftIsNotEmpty()) {
            if (!account.hasDraftsFolder()) {
                showDraftDecision(ComposerDraftDialog.Kind.DISCARD_WITHOUT_DRAFT_FOLDER);
            } else {
                showDraftDecision(ComposerDraftDialog.Kind.SAVE_OR_DISCARD);
            }
        } else {
            // Check if editing an existing draft.
            if (draftMessageId == null) {
                onDiscard();
            } else {
                if (navigateUp && this.action != Action.EDIT_DRAFT) {
                    openDefaultFolder();
                } else {
                    finish();
                }
            }
        }
    }

    private void openDefaultFolder() {
        long folderId = defaultFolderProvider.getDefaultFolder(account.getId());
        LocalMessageSearch search = new LocalMessageSearch();
        search.addAccountId(account.getId());
        search.addAllowedFolder(folderId);
        MessageHomeActivity.actionDisplaySearch(this, search, false, true);
        finish();
    }

    private boolean draftIsNotEmpty() {
        if (messageContentView.getText().length() != 0) {
            return true;
        }
        if (!attachmentPresenter.createAttachmentList().isEmpty()) {
            return true;
        }
        return subjectView.getText().length() != 0 ||
                !recipientPresenter.getToAddresses().isEmpty() ||
                !recipientPresenter.getCcAddresses().isEmpty() ||
                !recipientPresenter.getBccAddresses().isEmpty();
    }

    @Override
    public void onProgressCancel(AttachmentDownloadDialogFragment fragment) {
        attachmentPresenter.attachmentProgressDialogCancelled();
    }

    public void onProgressCancel(ProgressDialogFragment fragment) {
        attachmentPresenter.attachmentProgressDialogCancelled();
    }

    private void showDraftDecision(ComposerDraftDialog.Kind kind) {
        if (account == null || isFinishing() || isDestroyed() || isDraftInitializationPending()) {
            return;
        }
        ComposerDraftDialog.open(getSupportFragmentManager(), kind, account.getId().toString(), draftMessageId, navigateUp);
    }

    @Override
    public void onDraftDecision(ComposerDraftDialog.Decision decision, String expectedAccount, Long expectedDraft,
            boolean navigateUp) {
        if (account == null || isFinishing() || isDestroyed() || isDraftInitializationPending() ||
                !account.getId().toString().equals(expectedAccount) || !Objects.equals(draftMessageId, expectedDraft)) {
            return;
        }
        this.navigateUp = navigateUp;
        switch (decision) {
            case SAVE:
                checkToSaveDraftAndSave();
                break;
            case KEEP_SAVED_DRAFT:
                finishWithoutChanges();
                break;
            case DISCARD:
                onDiscard();
                break;
            case DISCARD_WITH_NOTICE:
                Toast.makeText(this, R.string.message_discarded_toast, Toast.LENGTH_LONG).show();
                onDiscard();
                break;
        }
    }

    public void saveDraftEventually() {
        changesMadeSinceLastSave = true;
    }

    public void loadQuotedTextForEdit() {
        if (relatedMessageReference == null) { // shouldn't happen...
            throw new IllegalStateException("tried to edit quoted message with no referenced message");
        }

        if (currentMessageViewInfo != null) {
            loadLocalMessageForDisplay(currentMessageViewInfo, action);
        }
    }

    /**
     * Pull out the parts of the now loaded source message and apply them to the new message
     * depending on the type of message being composed.
     *
     * @param messageViewInfo
     *         The source message used to populate the various text fields.
     */
    private boolean processSourceMessage(MessageViewInfo messageViewInfo) {
        boolean keepSourceEdits = requiresMessageSource() && changesMadeSinceLastSave && draftIsNotEmpty();
        try {
            switch (action) {
                case REPLY:
                case REPLY_ALL: {
                    processMessageToReplyTo(messageViewInfo);
                    break;
                }
                case FORWARD: {
                    processMessageToForward(messageViewInfo, false);
                    break;
                }
                case FORWARD_AS_ATTACHMENT: {
                    processMessageToForward(messageViewInfo, true);
                    break;
                }
                case EDIT_DRAFT: {
                    processDraftMessage(messageViewInfo);
                    break;
                }
                default: {
                    Log.w(TAG, "processSourceMessage() called with unsupported action");
                    break;
                }
            }
        } catch (MessagingException e) {
            /*
             * Let the user continue composing their message even if we have a problem processing
             * the source message. Log it as an error, though.
             */
            Log.e(TAG, e, "Error while processing source message: ");
            if (requiresMessageSource()) {
                sourceFailed = true;
                Toast.makeText(this, R.string.status_invalid_id_error, Toast.LENGTH_SHORT).show();
                return false;
            }
            if (action == Action.EDIT_DRAFT) {
                failInitialDraftLoad();
                return false;
            }
        }

        relatedMessageProcessed = true;
        sourceFailed = false;
        closeSourceRecovery();
        changesMadeSinceLastSave = keepSourceEdits;
        updateMessageFormat();
        return true;
    }

    private void processMessageToReplyTo(MessageViewInfo messageViewInfo) throws MessagingException {
        Message message = messageViewInfo.message;

        if (subjectView.length() == 0 && messageViewInfo.subject != null) {
            final String subject = PREFIX.matcher(messageViewInfo.subject).replaceFirst("");

            if (!subject.toLowerCase(Locale.US).startsWith("re:")) {
                subjectView.setText("Re: " + subject);
            } else {
                subjectView.setText(subject);
            }
        }

        /*
         * If a reply-to was included with the message use that, otherwise use the from
         * or sender address.
         */
        boolean isReplyAll = action == Action.REPLY_ALL;
        recipientPresenter.initFromReplyToMessage(message, isReplyAll);

        if (message.getMessageId() != null && message.getMessageId().length() > 0) {
            repliedToMessageId = message.getMessageId();

            String[] refs = message.getReferences();
            if (refs != null && refs.length > 0) {
                referencedMessageIds = TextUtils.join("", refs) + " " + repliedToMessageId;
            } else {
                referencedMessageIds = repliedToMessageId;
            }

        } else {
            Log.d(TAG, "could not get Message-ID.");
        }

        // Quote the message and setup the UI.
        quotedMessagePresenter.initFromReplyToMessage(messageViewInfo, action);

        if (action == Action.REPLY || action == Action.REPLY_ALL) {
            setIdentityFromMessage(message);
        }

    }

    private void processMessageToForward(MessageViewInfo messageViewInfo, boolean asAttachment) throws MessagingException {
        Message message = messageViewInfo.message;

        String subject = messageViewInfo.subject;
        if (subjectView.length() == 0) {
            if (subject != null && !subject.toLowerCase(Locale.US).startsWith("fwd:")) {
                subjectView.setText("Fwd: " + subject);
            } else {
                subjectView.setText(subject);
            }
        }

        // "Be Like Email" - on forwarded messages, set the message ID
        // of the forwarded message in the references and the reply to.  TB
        // only includes ID of the message being forwarded in the reference,
        // even if there are multiple references.
        if (!TextUtils.isEmpty(message.getMessageId())) {
            repliedToMessageId = message.getMessageId();
            referencedMessageIds = repliedToMessageId;
        } else {
            Log.d(TAG, "could not get Message-ID.");
        }

        // Quote the message and setup the UI.
        if (asAttachment) {
            attachmentPresenter.processMessageToForwardAsAttachment(messageViewInfo);
        } else {
            quotedMessagePresenter.processMessageToForward(messageViewInfo);
            attachmentPresenter.processMessageToForward(messageViewInfo);
        }
        setIdentityFromMessage(message);
    }

    private void setIdentityFromMessage(Message message) {
        Identity useIdentity = IdentityHelper.getRecipientIdentityFromMessage(account, message);
        Identity defaultIdentity = account.getIdentity(0);
        if (useIdentity != defaultIdentity) {
            switchToIdentity(useIdentity);
        }
    }

    private void processDraftMessage(MessageViewInfo messageViewInfo) throws MessagingException {
        Message message = messageViewInfo.message;
        draftRevision = null;
        draftMessageId = messagingController.getId(message);
        checkPreviousSend();
        subjectView.setText(messageViewInfo.subject);

        replyToPresenter.initFromDraftMessage(message);
        recipientPresenter.initFromDraftMessage(message);

        // Read In-Reply-To header from draft
        final String[] inReplyTo = message.getHeader("In-Reply-To");
        if (inReplyTo.length >= 1) {
            repliedToMessageId = inReplyTo[0];
        }

        // Read References header from draft
        final String[] references = message.getHeader("References");
        if (references.length >= 1) {
            referencedMessageIds = references[0];
        }

        if (!relatedMessageProcessed) {
            attachmentPresenter.processDraftMessage(messageViewInfo);
        }

        // Decode the identity header when loading a draft.
        // See buildIdentityHeader(TextBody) for a detailed description of the composition of this blob.
        Map<IdentityField, String> k9identity = new HashMap<>();
        String[] identityHeaders = message.getHeader(LegacyMail.IDENTITY_HEADER);
        if (identityHeaders.length == 0) {
            identityHeaders = messageViewInfo.rootPart.getHeader(LegacyMail.IDENTITY_HEADER);
        }

        if (identityHeaders.length > 0 && identityHeaders[0] != null) {
            k9identity = IdentityHeaderParser.parse(identityHeaders[0]);
        } else {
            // This message has no identity metadata because it wasn't saved as a draft. That's
            // true of any message we sent (including one stuck in the Outbox after a failed
            // send), and also of any message we received. Fall back to matching the message's
            // sender against the account's identities.
            Identity senderIdentity = IdentityHelper.getSenderIdentityFromMessage(account, message);
            if (senderIdentity != null) {
                identity = senderIdentity;
            }
        }

        Identity newIdentity = new Identity();
        if (k9identity.containsKey(IdentityField.SIGNATURE)) {
            final String signatureIsHtml = k9identity.get(IdentityField.SIGNATURE_IS_HTML);
            newIdentity = newIdentity
                    .withSignatureUse(true)
                    .withSignature(k9identity.get(IdentityField.SIGNATURE))
                    .withSignatureIsHtml(!"".equals(signatureIsHtml) && Boolean.parseBoolean(signatureIsHtml));
            signatureChanged = true;
        } else {
            if (message instanceof LocalMessage) {
                newIdentity = newIdentity.withSignatureUse(((LocalMessage) message).getFolder().getSignatureUse());
            }
            newIdentity = newIdentity
                    .withSignature(identity.getSignature())
                    .withSignatureIsHtml(identity.getSignatureIsHtml());
        }

        if (k9identity.containsKey(IdentityField.NAME)) {
            newIdentity = newIdentity.withName(k9identity.get(IdentityField.NAME));
            identityChanged = true;
        } else {
            newIdentity = newIdentity.withName(identity.getName());
        }

        if (k9identity.containsKey(IdentityField.EMAIL)) {
            newIdentity = newIdentity.withEmail(k9identity.get(IdentityField.EMAIL));
            identityChanged = true;
        } else {
            newIdentity = newIdentity.withEmail(identity.getEmail());
        }

        if (k9identity.containsKey(IdentityField.ORIGINAL_MESSAGE)) {
            relatedMessageReference = null;
            String originalMessage = k9identity.get(IdentityField.ORIGINAL_MESSAGE);
            MessageReference messageReference = MessageReference.parse(originalMessage);

            if (messageReference != null) {
                // Check if this is a valid account in our database
                LegacyAccount account = accountManager.findById(messageReference.getAccountId());
                if (account != null) {
                    relatedMessageReference = messageReference;
                }
            }
        }

        identity = newIdentity;
        draftIdentitySnapshot = true;

        updateSignature();
        updateFrom();
        replyToPresenter.setIdentity(identity);

        quotedMessagePresenter.processDraftMessage(messageViewInfo, k9identity);
        if (message instanceof LocalMessage && !messageViewInfo.isMessageIncomplete && messageViewInfo.attachments != null) {
            for (CryptoResultAnnotation result = messageViewInfo.cryptoResultAnnotation; result != null;
                    result = result.getEncapsulatedResult()) {
                if (result.getErrorType() != CryptoResultAnnotation.CryptoError.OPENPGP_OK) return;
            }
            draftRevision = ((LocalMessage) message).getLoadedDraftRevision();
        }
    }

    private static final class DraftKey {
        final AccountId account;
        final long id;
        DraftKey(AccountId account, long id) {
            this.account = account;
            this.id = id;
        }
    }

    private static final class SendPreparation extends AsyncTask<Void, Void, Boolean> {
        final String session;
        final String action;
        final String revision;
        final MessagingController mail;
        MessageCompose owner;
        Boolean ready;
        boolean started;

        void attach(MessageCompose target) {
            owner = target;
            if (ready == null || started || target.buildingSend != this) return;
            if (ready) {
                started = true;
                builder.buildAsync(target);
            } else {
                target.onMessageBuildCancel();
                Toast.makeText(target, R.string.compose_recovery_unavailable, Toast.LENGTH_LONG).show();
            }
        }

        void detach(MessageCompose previous) {
            if (owner == previous) owner = null;
        }

        @Override protected Boolean doInBackground(Void... ignored) {
            try {
                ComposeAction prepared = mail.prepareComposerSend(account, action, session, draftId, revision);
                return action.equals(prepared.getId()) && session.equals(prepared.getSession()) && "prepared".equals(prepared.getState());
            } catch (Exception e) {
                Log.w(TAG, e, "Could not prepare composer enqueue");
                return false;
            }
        }

        @Override protected void onPostExecute(Boolean result) {
            ready = result;
            if (owner != null) attach(owner);
        }

        final MessageBuilder builder;
        final AccountId account;
        final Long draftId;
        final MessageReference source;
        final Flag flag;

        SendPreparation(MessageBuilder builder, AccountId account, Long draftId, MessageReference source, Flag flag,
                String session, String action, String revision, MessagingController mail) {
            this.session = session;
            this.action = action;
            this.revision = revision;
            this.mail = mail;
            this.builder = builder;
            this.account = account;
            this.draftId = draftId;
            this.source = source;
            this.flag = flag;
        }
    }

    static class SendMessageTask extends AsyncTask<Void, Void, Boolean> {
        // Accessed only on the main thread; retain a completed result while the Activity is being recreated.
        private MessageCompose owner;
        private Boolean accepted;

        void attach(MessageCompose activity) {
            owner = activity;
            if (accepted != null) owner.onSendQueued(accepted);
        }

        void detach(MessageCompose activity) {
            if (owner == activity) owner = null;
        }

        @Override
        protected void onPostExecute(Boolean result) {
            ComposeRecoveryDialog.relinquish(action);
            accepted = result;
            if (owner != null) owner.onSendQueued(result);
        }


        final MessagingController messagingController;
        final AccountId account;
        final String session;
        final String action;
        final Contacts contacts;
        final Message message;
        final Long draftId;
        final String plaintextSubject;
        final MessageReference messageReference;
        final Flag flag;

        SendMessageTask(MessagingController messagingController, AccountId accountId, String session, String action,
                Contacts contacts, Message message, Long draftId, String plaintextSubject,
                MessageReference messageReference, Flag flag) {
            this.session = session;
            this.action = action;
            this.messagingController = messagingController;
            this.account = accountId;
            this.contacts = contacts;
            this.message = message;
            this.draftId = draftId;
            this.plaintextSubject = plaintextSubject;
            this.messageReference = messageReference;
            this.flag = flag;
        }

        @Override
        protected Boolean doInBackground(Void... params) {
            try {
                if (!messagingController.queueComposerSend(account, action, session, message, plaintextSubject)) return false;
            } catch (Exception e) {
                Log.w(TAG, e, "Could not verify local composer enqueue");
                return false;
            }
            try {
                contacts.markAsContacted(message.getRecipients(RecipientType.TO));
                contacts.markAsContacted(message.getRecipients(RecipientType.CC));
                contacts.markAsContacted(message.getRecipients(RecipientType.BCC));
            } catch (Exception e) {
                Log.e(TAG, e, "Failed to mark contact as contacted.");
            }

            try {
                addFlagToReferencedMessage();
            } catch (Exception e) {
                Log.w(TAG, e, "Unable to mark referenced message after queuing");
            }
            return true;
        }

        /**
         * Set the flag on the referenced message(indicated we replied / forwarded the message)
         **/
        private void addFlagToReferencedMessage() {
            if (messageReference != null && flag != null) {
                AccountId accountId = messageReference.getAccountId();
                long folderId = messageReference.getFolderId();
                String sourceMessageUid = messageReference.getUid();

                Log.d(TAG, "Setting referenced message (%d, %s) flag to %s", folderId, sourceMessageUid, flag);

                messagingController.setFlag(accountId, folderId, sourceMessageUid, flag, true);
            }
        }
    }

    /**
     * When we are launched with an intent that includes a mailto: URI, we can actually
     * gather quite a few of our message fields from it.
     *
     * @param mailTo
     *         The MailTo object we use to initialize message field
     */
    private void initializeFromMailto(MailTo mailTo) {
        recipientPresenter.initFromMailto(mailTo);

        String subject = mailTo.getSubject();
        if (subject != null && !subject.isEmpty()) {
            subjectView.setText(subject);
        }

        String inReplyTo = mailTo.getInReplyTo();
        if (inReplyTo != null) {
            repliedToMessageId = inReplyTo;
        }

        String body = mailTo.getBody();
        if (body != null && !body.isEmpty()) {
            messageContentView.setText(CrLfConverter.toLf(body));
        }
    }

    private void setCurrentMessageFormat(SimpleMessageFormat format) {
        // This method will later be used to enable/disable the rich text editing mode.

        currentMessageFormat = format;
    }

    public void updateMessageFormat() {
        MessageFormat origMessageFormat = account.getMessageFormat();
        SimpleMessageFormat messageFormat;
        if (origMessageFormat == MessageFormat.TEXT) {
            // The user wants to send text/plain messages. We don't override that choice under
            // any circumstances.
            messageFormat = SimpleMessageFormat.TEXT;
        } else if (quotedMessagePresenter.isForcePlainText()
                && quotedMessagePresenter.includeQuotedText()) {
            // Right now we send a text/plain-only message when the quoted text was edited, no
            // matter what the user selected for the message format.
            messageFormat = SimpleMessageFormat.TEXT;
        } else if (recipientPresenter.isForceTextMessageFormat()) {
            // Right now we only support PGP inline which doesn't play well with HTML. So force
            // plain text in those cases.
            messageFormat = SimpleMessageFormat.TEXT;
        } else if (origMessageFormat == MessageFormat.AUTO) {
            if (action == Action.COMPOSE || quotedMessagePresenter.isQuotedTextText() ||
                    !quotedMessagePresenter.includeQuotedText()) {
                // If the message format is set to "AUTO" we use text/plain whenever possible. That
                // is, when composing new messages and replying to or forwarding text/plain
                // messages.
                messageFormat = SimpleMessageFormat.TEXT;
            } else {
                messageFormat = SimpleMessageFormat.HTML;
            }
        } else {
            // In all other cases use HTML
            messageFormat = SimpleMessageFormat.HTML;
        }

        setCurrentMessageFormat(messageFormat);
    }

    @Override
    public void onMessageBuildSuccess(MimeMessage message, boolean isDraft) {
        if (isDraftInitializationPending()) {
            currentMessageBuilder = null;
            return;
        }
        dismissEncryptedMessageProgressIndicator();
        String plaintextSubject =
                (currentMessageBuilder instanceof PgpMessageBuilder) ? currentMessageBuilder.getSubject() : null;

        if (isDraft) {
            if (pendingSave != null || isSending()) return;
            currentMessageBuilder = null;
            pendingSave = new SaveMessageTask(messagingController, account.getId(), message, draftMessageId, plaintextSubject);
            pendingSave.attach(this);
            showQueueProgress();
            pendingSave.execute();
        } else {
            currentMessageBuilder = null;
            if (buildingSend == null || !buildingSend.started || pendingSend != null) return;
            pendingSend = new SendMessageTask(messagingController, buildingSend.account, buildingSend.session, buildingSend.action, contacts, message,
                    buildingSend.draftId, plaintextSubject, buildingSend.source, buildingSend.flag);
            buildingSend = null;
            pendingSend.attach(this);
            showQueueProgress();
            pendingSend.execute();
        }
    }

    @Override
    protected void onResumeFragments() {
        super.onResumeFragments();
        checkPreviousSend();
        if (hasPendingWrite()) {
            showQueueProgress();
        } else {
            dismissQueueProgress();
        }
    }

    private void checkPreviousSend() {
        if (!hasPendingWrite() && recovery != null && account != null && !isFinishing()) {
            AccountId expected = account.getId();
            recovery.check(expected, composerAction, draftMessageId, composerSession, () -> account != null && expected.equals(account.getId()) &&
                    !hasPendingWrite() && !isFinishing(), () -> {});
        }
    }

    private void showQueueProgress() {
        if (NativeComposer.isAvailable()) invalidateOptionsMenu();
        FragmentManager manager = getSupportFragmentManager();
        if (manager.isStateSaved() || manager.findFragmentByTag(FRAGMENT_QUEUEING_MESSAGE) != null) return;
        ComposeCryptoStatus cryptoStatus = recipientPresenter.getCurrentCachedCryptoStatus();
        boolean showEncryptionStatus = isSending() && buildingSend != null && cryptoStatus != null && cryptoStatus.isEncryptionEnabled()
                && !attachmentPresenter.getAttachments().isEmpty();
        ProgressDialogFragment progress = ProgressDialogFragment.Companion.newInstance(
                getString(isSending() ? R.string.fetching_attachment_dialog_title_send : R.string.fetching_attachment_dialog_title_save),
                showEncryptionStatus ? getString(R.string.message_compose_encrypting_message) : null);
        progress.setCancelable(false);
        progress.showNow(manager, FRAGMENT_QUEUEING_MESSAGE);
    }

    private void dismissQueueProgress() {
        if (NativeComposer.isAvailable()) invalidateOptionsMenu();
        Fragment progress = getSupportFragmentManager().findFragmentByTag(FRAGMENT_QUEUEING_MESSAGE);
        if (progress instanceof ProgressDialogFragment) {
            ((ProgressDialogFragment) progress).dismissAllowingStateLoss();
        }
    }

    @Override
    public void onDraftSaved(Long savedId) {
        if (savedId != null) draftRevision = pendingSave.getRevision();
        pendingSave.detach(this);
        pendingSave = null;
        dismissQueueProgress();
        setProgressBarIndeterminateVisibility(false);
        if (savedId == null) {
            changesMadeSinceLastSave = true;
            finishAfterDraftSaved = false;
            Toast.makeText(this, R.string.message_compose_draft_save_failed, Toast.LENGTH_LONG).show();
            return;
        }

        draftMessageId = savedId;
        changesMadeSinceLastSave = false;
        releasePreviousDraft();
        Toast.makeText(this, R.string.message_saved_toast, Toast.LENGTH_LONG).show();
        if (finishAfterDraftSaved) finish();
    }

    private void releasePreviousDraft() {
        DraftKey source = previousDraft;
        previousDraft = null;
        if (source == null || (source.account.equals(account.getId()) && Long.valueOf(source.id).equals(draftMessageId))) return;
        try {
            messagingController.deleteDraft(source.account, source.id);
        } catch (Exception e) {
            Log.w(TAG, e, "Unable to remove previous account draft after handoff");
        }
    }

    private void onSendQueued(boolean accepted) {
        final AccountId acceptedAccount = pendingSend.account;
        final String acceptedAction = pendingSend.action;
        pendingSend.detach(this);
        pendingSend = null;
        dismissQueueProgress();
        setProgressBarIndeterminateVisibility(false);
        if (accepted) {
            AsyncTask.execute(() -> {
                try {
                    messagingController.finishComposerSend(acceptedAccount, acceptedAction);
                } catch (Exception e) {
                    Log.w(TAG, e, "Queued message source cleanup needs reconciliation");
                }
            });
            // A different account's source has no revision proof in this transaction.
            previousDraft = null;
            draftMessageId = null;
            changesMadeSinceLastSave = false;
            finish();
        } else {
            changesMadeSinceLastSave = true;
            Toast.makeText(this, R.string.message_compose_queue_failed, Toast.LENGTH_LONG).show();
        }
    }

    private void retireBuild() {
        SendPreparation failed = buildingSend;
        if (failed != null) ComposeRecoveryDialog.relinquish(failed.action);
        if (failed != null && Boolean.TRUE.equals(failed.ready)) {
            AsyncTask.execute(() -> {
                try { messagingController.retireComposerSend(failed.account, failed.action, failed.session); }
                catch (Exception e) { Log.w(TAG, e, "Could not retire cancelled send attempt"); }
            });
        }
    }

    @Override
    public void onMessageBuildCancel() {
        dismissEncryptedMessageProgressIndicator();
        retireBuild();
        buildingSend = null;
        dismissQueueProgress();
        currentMessageBuilder = null;
        setProgressBarIndeterminateVisibility(false);
    }

    @Override
    public void onMessageBuildException(MessagingException me) {
        dismissEncryptedMessageProgressIndicator();
        Log.e(TAG, me, "Error sending message");
        Toast.makeText(MessageCompose.this,
                getString(R.string.send_failed_reason, me.getLocalizedMessage()), Toast.LENGTH_LONG).show();
        retireBuild();
        buildingSend = null;
        dismissQueueProgress();
        currentMessageBuilder = null;
        setProgressBarIndeterminateVisibility(false);
    }

    @Override
    public void onMessageBuildReturnPendingIntent(PendingIntent pendingIntent, int requestCode) {
        dismissEncryptedMessageProgressIndicator();
        requestCode |= REQUEST_MASK_MESSAGE_BUILDER;
        try {
            OpenPgpIntentStarter.startIntentSenderForResult(this, pendingIntent.getIntentSender(), requestCode);
        } catch (SendIntentException e) {
            Log.e(TAG, e, "Error starting pending intent from builder!");
            onMessageBuildCancel();
            Toast.makeText(this, R.string.send_failure_subject, Toast.LENGTH_LONG).show();
        }
    }

    public void launchUserInteractionPendingIntent(PendingIntent pendingIntent, int requestCode) {
        requestCode |= REQUEST_MASK_RECIPIENT_PRESENTER;
        try {
            OpenPgpIntentStarter.startIntentSenderForResult(this, pendingIntent.getIntentSender(), requestCode);
        } catch (SendIntentException e) {
            Log.e(TAG, e, "Error starting pending intent from builder!");
        }
    }

    public void loadLocalMessageForDisplay(MessageViewInfo messageViewInfo, Action action) {
        if (isDraftInitializationPending() &&
                (messageViewInfo.isMessageIncomplete || !messageViewInfo.hasDecodedDraftAttachmentList)) {
            failInitialDraftLoad();
            return;
        }
        currentMessageViewInfo = messageViewInfo;

        // We check to see if we've previously processed the source message since this
        // could be called when switching from HTML to text replies. If that happens, we
        // only want to update the UI with quoted text (which picks the appropriate
        // part).
        if (relatedMessageProcessed) {
            try {
                quotedMessagePresenter.populateUIWithQuotedMessage(messageViewInfo, true, action);
            } catch (MessagingException e) {
                // Hm, if we couldn't populate the UI after source reprocessing, let's just delete it?
                quotedMessagePresenter.showOrHideQuotedText(QuotedTextMode.HIDE);
                Log.e(TAG, e, "Could not re-process source message; deleting quoted text to be safe.");
            }
            updateMessageFormat();
        } else {
            if (!processSourceMessage(messageViewInfo)) {
                return;
            }
        }
    }

    private class MessageComposeMessageLoaderCallback implements MessageLoaderCallbacks {
        private final RecipientMvpView recipientMvpView;

        public MessageComposeMessageLoaderCallback(RecipientMvpView recipientMvpView) {
            this.recipientMvpView = recipientMvpView;
        }

        @Override
        public void onMessageDataLoadFinished(LocalMessage message) {
            // nothing to do here, we don't care about message headers
        }

        @Override
        public void onMessageDataLoadFailed() {
            if (failInitialDraftLoad()) {
                return;
            }
            if (requiresMessageSource() && !relatedMessageProcessed) sourceFailed = true;
            internalMessageHandler.sendEmptyMessage(MSG_PROGRESS_OFF);
            Toast.makeText(MessageCompose.this, R.string.status_invalid_id_error, Toast.LENGTH_LONG).show();
            attachmentPresenter.onCompleteMessageDownloadFailed();
        }

        @Override
        public void onMessageViewInfoLoadFinished(MessageViewInfo messageViewInfo) {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            internalMessageHandler.sendEmptyMessage(MSG_PROGRESS_OFF);

            // When a draft was incomplete, the attachment presenter asked for the complete message and we end up
            // here a second time. The draft is already in the editor, and loadLocalMessageForDisplay() would add it
            // once more as quoted text. So only the attachments that just arrived are picked up.
            boolean initializingEditor = !relatedMessageProcessed;
            if (relatedMessageProcessed && action == Action.EDIT_DRAFT) {
                if (!messageViewInfo.hasDecodedDraftAttachmentList) {
                    attachmentPresenter.onCompleteMessageDownloadFailed();
                    return;
                }
                attachmentPresenter.processDraftMessage(messageViewInfo);
            } else {
                loadLocalMessageForDisplay(messageViewInfo, action);
            }

            if (isFinishing() || isDestroyed() || isDraftInitializationPending()) {
                return;
            }
            composeContent.setVisibility(View.VISIBLE);
            invalidateOptionsMenu();

            if (!initializingEditor) return;

            focusInitialEditor(recipientMvpView);
        }

        @Override
        public void onMessageViewInfoLoadFailed(MessageViewInfo messageViewInfo) {
            if (failInitialDraftLoad()) {
                return;
            }
            if (requiresMessageSource() && !relatedMessageProcessed) sourceFailed = true;
            internalMessageHandler.sendEmptyMessage(MSG_PROGRESS_OFF);
            Toast.makeText(MessageCompose.this, R.string.status_loading_error, Toast.LENGTH_LONG).show();
            attachmentPresenter.onCompleteMessageDownloadFailed();
        }

        @Override
        public void setLoadingProgress(int current, int max) {
            // nvm - we don't have a progress bar
        }

        @Override
        public boolean startIntentSenderForMessageLoaderHelper(IntentSender intentSender, int requestCode)
                throws SendIntentException {
            requestCode |= REQUEST_MASK_LOADER_HELPER;
            OpenPgpIntentStarter.startIntentSenderForResult(MessageCompose.this, intentSender, requestCode);
            return true;
        }

        @Override
        public void onDownloadErrorMessageNotFound() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    internalMessageHandler.sendEmptyMessage(MSG_PROGRESS_OFF);
                    if (failInitialDraftLoad()) {
                        return;
                    }
                    if (requiresMessageSource() && !relatedMessageProcessed) sourceFailed = true;
                    Toast.makeText(MessageCompose.this, R.string.status_invalid_id_error, Toast.LENGTH_LONG).show();
                    attachmentPresenter.onCompleteMessageDownloadFailed();
                }
            });
        }

        @Override
        public void onDownloadErrorNetworkError() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    internalMessageHandler.sendEmptyMessage(MSG_PROGRESS_OFF);
                    if (failInitialDraftLoad()) {
                        return;
                    }
                    if (requiresMessageSource() && !relatedMessageProcessed) sourceFailed = true;
                    Toast.makeText(MessageCompose.this, R.string.status_network_error, Toast.LENGTH_LONG).show();
                    attachmentPresenter.onCompleteMessageDownloadFailed();
                }
            });
        }
    }

    private void initializeActionBar() {
        ActionBar actionBar = getSupportActionBar();
        actionBar.setDisplayHomeAsUpEnabled(true);
    }

    private void initializeInAppNotificationFragment() {
        if (featureFlagProvider
            .provide(GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS)
            .isDisabledOrUnavailable()) {
            return;
        }

        final List<LegacyAccount> accounts = accountManager.findAll();
        if (accounts.isEmpty()) {
            Log.w(TAG, "Can't initialize in-app notifications. No accounts were found.");
            return;
        }
        final FragmentManager fragmentManager = getSupportFragmentManager();
        final Fragment currentFragment = fragmentManager
            .findFragmentByTag(MessageComposeInAppNotificationFragment.FRAGMENT_TAG);

        if (currentFragment != null) {
            return;
        }

        final ArrayList<String> accountIds = new ArrayList<>();
        for (LegacyAccount legacyAccount : accounts) {
            accountIds.add(legacyAccount.getId().toString());
        }
        final MessageComposeInAppNotificationFragment inAppNotificationFragment =
            MessageComposeInAppNotificationFragment.newInstance(accountIds);
        fragmentManager
            .beginTransaction()
            .add(R.id.message_compose_in_app_notifications_container, inAppNotificationFragment,
                MessageComposeInAppNotificationFragment.FRAGMENT_TAG)
            .commit();
    }

    // TODO We miss callbacks for this listener if they happens while we are paused!
    public MessagingListener messagingListener = new SimpleMessagingListener() {

        @Override
        public void messageUidChanged(AccountId accountId, long folderId, String oldUid, String newUid) {
            if (relatedMessageReference == null) {
                return;
            }

            AccountId sourceAccountId = relatedMessageReference.getAccountId();
            long sourceFolderId = relatedMessageReference.getFolderId();
            String sourceMessageUid = relatedMessageReference.getUid();

            boolean changedMessageIsCurrent = accountId.equals(sourceAccountId) &&
                    folderId == sourceFolderId &&
                    oldUid.equals(sourceMessageUid);

            if (changedMessageIsCurrent) {
                relatedMessageReference = relatedMessageReference.withModifiedUid(newUid);
            }
        }

    };

    AttachmentMvpView attachmentMvpView = new AttachmentMvpView() {
        private HashMap<Uri, View> attachmentViews = new HashMap<>();

        @Override
        public void showWaitingForAttachmentDialog(WaitingAction waitingAction) {
            String title;

            switch (waitingAction) {
                case SEND: {
                    title = getString(R.string.fetching_attachment_dialog_title_send);
                    break;
                }
                case SAVE: {
                    title = getString(R.string.fetching_attachment_dialog_title_save);
                    break;
                }
                default: {
                    return;
                }
            }

            ProgressDialogFragment fragment = ProgressDialogFragment.Companion.newInstance(title,
                    getString(R.string.fetching_attachment_dialog_message));
            fragment.show(getSupportFragmentManager(), FRAGMENT_WAITING_FOR_ATTACHMENT);
        }

        @Override
        public void dismissWaitingForAttachmentDialog() {
            ProgressDialogFragment fragment = (ProgressDialogFragment)
                    getSupportFragmentManager().findFragmentByTag(FRAGMENT_WAITING_FOR_ATTACHMENT);

            if (fragment != null) {
                fragment.dismiss();
            }
        }

        @Override
        @SuppressLint("InlinedApi")
        public void showPickAttachmentDialog(int requestCode) {
            requestCode |= REQUEST_MASK_ATTACHMENT_PRESENTER;

            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            isInSubActivity = true;

            startActivityForResult(Intent.createChooser(i, null), requestCode);
        }

        @Override
        public void addAttachmentView(final Attachment attachment) {
            attachmentsView.setVisibility(View.VISIBLE);

            View view = getLayoutInflater().inflate(R.layout.message_compose_attachment, attachmentsView, false);
            attachmentViews.put(attachment.uri, view);

            View deleteButton = view.findViewById(R.id.attachment_delete);
            deleteButton.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View view) {
                    attachmentPresenter.onClickRemoveAttachment(attachment.uri);
                }
            });

            updateAttachmentView(attachment);
            attachmentsView.addView(view);
        }

        @Override
        public void updateAttachmentView(Attachment attachment) {
            View view = attachmentViews.get(attachment.uri);
            if (view == null) {
                throw new IllegalArgumentException();
            }

            TextView nameView = view.findViewById(R.id.attachment_name);
            boolean metadata = attachment.getState() != Attachment.LoadingState.URI_ONLY;
            boolean complete = attachment.getState() == Attachment.LoadingState.COMPLETE;
            boolean image = complete && attachment.isSupportedImage();
            NativeComposer.AttachmentRow row = NativeComposer.isAvailable()
                    ? NativeComposer.attachment(metadata, complete, image) : null;
            if (row != null ? row.named : metadata) {
                nameView.setText(attachment.getName());
            } else {
                nameView.setText(R.string.loading_attachment);
            }

            TextView sizeView = view.findViewById(R.id.attachment_size);
            if (attachment.getSize() != null && attachment.getSize() >= 0) {
                sizeView.setText(sizeFormatter.formatSize(attachment.getSize()));
            } else {
                sizeView.setText(null);
            }

            View progressBar = view.findViewById(R.id.progressBar);
            boolean loading = row != null ? row.loading : !complete;
            progressBar.setVisibility(loading ? View.VISIBLE : View.GONE);
            boolean previewVisible = row != null ? row.preview : image;
            ImageView preview = view.findViewById(R.id.attachment_preview);
            preview.setVisibility(previewVisible ? View.VISIBLE : View.GONE);
            ImageView type = view.findViewById(R.id.attachment_type);
            type.setImageResource(previewVisible ? Icons.Outlined.Image : R.drawable.ic_draft);
            if (previewVisible) {
                Glide.with(MessageCompose.this)
                        .load(new File(attachment.getFileName()))
                        .centerCrop()
                        .diskCacheStrategy(DiskCacheStrategy.NONE)
                        .into(preview);
            }
        }

        @Override
        public void removeAttachmentView(Attachment attachment) {
            View view = attachmentViews.get(attachment.uri);
            attachmentsView.removeView(view);
            attachmentViews.remove(attachment.uri);

            if (attachmentViews.isEmpty()) {
                attachmentsView.setVisibility(View.GONE);
            }
        }

        @Override
        public void performSendAfterChecks() {
            MessageCompose.this.performSendAfterChecks();
        }

        @Override
        public void performSaveAfterChecks(boolean explicitSave) {
            if (explicitSave) {
                finishAfterDraftSaved = true;
                MessageCompose.this.performSaveAfterChecks();
            } else {
                checkToSaveDraftImplicitly();
            }
        }

        @Override
        public void showAttachmentLoadFailure() {
            Toast.makeText(MessageCompose.this, R.string.message_compose_attachment_load_failed, Toast.LENGTH_LONG).show();
        }

        @Override
        public void showMissingAttachmentsPartialMessageWarning() {
            Toast.makeText(MessageCompose.this,
                    getString(R.string.message_compose_attachments_skipped_toast), Toast.LENGTH_LONG).show();
        }

        @Override
        public void showMissingAttachmentsPartialMessageForwardWarning() {
            Toast.makeText(MessageCompose.this,
                    getString(R.string.message_compose_attachments_forward_toast), Toast.LENGTH_LONG).show();
        }

        @Override
        public void downloadCompleteMessage() {
            if (messageLoaderHelper == null) {
                if (relatedMessageReference == null) {
                    return;
                }

                // After a configuration change the draft is already processed, so onCreate() created no loader.
                messageLoaderHelper = messageLoaderHelperFactory.createForMessageCompose(MessageCompose.this,
                        getSupportLoaderManager(), getSupportFragmentManager(), messageLoaderCallbacks);
                messageLoaderHelper.asyncStartOrResumeLoadingMessage(relatedMessageReference, null);
            }

            internalMessageHandler.sendEmptyMessage(MSG_PROGRESS_ON);
            messageLoaderHelper.downloadCompleteMessage();
        }
    };

    private Handler internalMessageHandler = new Handler() {
        @Override
        public void handleMessage(android.os.Message msg) {
            switch (msg.what) {
                case MSG_PROGRESS_ON:
                    setProgressBarIndeterminateVisibility(true);
                    break;
                case MSG_PROGRESS_OFF:
                    setProgressBarIndeterminateVisibility(false);
                    break;
                case MSG_DISCARDED_DRAFT:
                    Toast.makeText(
                            MessageCompose.this,
                            getString(R.string.message_discarded_toast),
                            Toast.LENGTH_LONG).show();
                    break;
                default:
                    super.handleMessage(msg);
                    break;
            }
        }
    };

    public enum Action {
        COMPOSE(R.string.compose_title_compose),
        REPLY(R.string.compose_title_reply),
        REPLY_ALL(R.string.compose_title_reply_all),
        FORWARD(R.string.compose_title_forward),
        FORWARD_AS_ATTACHMENT(R.string.compose_title_forward_as_attachment),
        EDIT_DRAFT(R.string.compose_title_compose);

        private final int titleResource;

        Action(@StringRes int titleResource) {
            this.titleResource = titleResource;
        }

        @StringRes
        public int getTitleResource() {
            return titleResource;
        }
    }
}
