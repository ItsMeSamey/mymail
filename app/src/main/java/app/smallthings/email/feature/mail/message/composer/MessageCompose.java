package app.smallthings.email.legacy.activity;


import java.io.File;
import app.smallthings.email.legacy.fragment.NativeLegacyDialogSheet;
import app.smallthings.email.legacy.view.RecipientSelectView;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.IntentSender.SendIntentException;
import android.content.pm.ActivityInfo;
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
import androidx.appcompat.app.ActionBar;
import androidx.core.content.IntentCompat;
import androidx.core.os.BundleCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import com.bumptech.glide.Glide;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import app.smallthings.email.legacy.activity.compose.MessageComposeInAppNotificationFragment;
import app.smallthings.email.legacy.activity.listener.RecipientExpanderListener;
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity;
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsFragment;
import app.smallthings.email.legacy.activity.account.identity.LegacyIdentitySignatureWebViewConfigurator;
import app.smallthings.email.core.android.account.AccountDefaultsProvider;
import app.smallthings.email.core.android.account.LegacyAccount;
import app.smallthings.email.core.android.account.LegacyAccountManager;
import app.smallthings.email.legacy.CoreResourceProvider;
import app.smallthings.email.feature.account.AccountIdFactory;
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailMenu;
import app.smallthings.email.legacy.ui.compose.NativeComposerIdentityDropdown;
import app.smallthings.email.legacy.ui.compose.NativeComposerToolbar;
import app.smallthings.email.legacy.view.NativeMessageBodyView;
import app.smallthings.email.core.android.webkit.WebViewConfig;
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
import app.smallthings.email.compat.legacy.message.controller.MessageReference;
import app.smallthings.email.legacy.controller.MessagingController;
import app.smallthings.email.compat.legacy.message.controller.MessagingListener;
import app.smallthings.email.compat.legacy.message.controller.SimpleMessagingListener;
import app.smallthings.email.legacy.fragment.ProgressDialogFragment;
import app.smallthings.email.legacy.fragment.ProgressDialogFragment.CancelListener;
import app.smallthings.email.legacy.helper.Contacts;
import app.smallthings.email.legacy.helper.CrLfConverter;
import app.smallthings.email.legacy.helper.IdentityHelper;
import app.smallthings.email.legacy.helper.MailTo;
import app.smallthings.email.legacy.helper.ReplyToParser;
import app.smallthings.email.legacy.helper.SimpleTextWatcher;
import app.smallthings.email.legacy.mail.internet.MimeUtility;
import app.smallthings.email.core.android.network.ConnectivityManager;
import app.smallthings.email.core.common.mail.Flag;
import app.smallthings.email.legacy.mail.Message;
import app.smallthings.email.legacy.mail.Message.RecipientType;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mail.internet.MimeHeader;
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
import org.smallthingz.ui.MailComposerForm.QuoteMode;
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
import app.smallthings.email.backend.ComposerNavigation;
import app.smallthings.email.backend.ComposerFields;
import android.widget.TextView;
import app.smallthings.email.core.android.contact.ContactIntentHelper;
import app.smallthings.email.core.featureflag.FeatureFlagProvider;
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey;
import net.thunderbird.components.core.outcome.OutcomeKt;
import app.smallthings.email.core.preference.GeneralSettingsManager;
import app.smallthings.email.feature.mail.message.composer.dialog.SentFolderNotFoundConfirmationDialogFragmentFactory;
import app.smallthings.email.feature.notification.api.command.outcome.CommandExecutionFailed;
import app.smallthings.email.feature.notification.api.content.NotificationFactoryCoroutineCompat;
import app.smallthings.email.feature.notification.api.content.SentFolderNotFoundNotification;
import app.smallthings.email.feature.notification.api.dismisser.NotificationDismisser;
import app.smallthings.email.feature.notification.api.dismisser.compat.NotificationDismisserCompat;
import org.smallthingz.ui.NativeComposer;
import org.smallthingz.ui.NativeComposer.Mode;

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
    CancelListener, OnFocusChangeListener,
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

    // These launch masks are also the wire tags returned by ComposerNavigation.activityOwnerV1.
    private static final int REQUEST_MASK_RECIPIENT_PRESENTER = (1 << 8);
    private static final int REQUEST_MASK_LOADER_HELPER = (1 << 9);
    private static final int REQUEST_MASK_ATTACHMENT_PRESENTER = (1 << 10);
    private static final int REQUEST_MASK_MESSAGE_BUILDER = (1 << 11);


    private final MessageLoaderHelperFactory messageLoaderHelperFactory = DI.get(MessageLoaderHelperFactory.class);
    private final DefaultFolderProvider defaultFolderProvider = DI.get(DefaultFolderProvider.class);
    private final MessagingController messagingController = DI.get(MessagingController.class);
    private final LegacyAccountManager accountManager = DI.get(LegacyAccountManager.class);
    private final GetDefaultAccountId getDefaultAccountId = DI.get(GetDefaultAccountId.class);
    private final GeneralSettingsManager generalSettingsManager = DI.get(GeneralSettingsManager.class);
    private final LegacyIdentitySignatureWebViewConfigurator signaturePreview =
            DI.get(LegacyIdentitySignatureWebViewConfigurator.class);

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
    // One published Rust source snapshot. Android retains the source payload and loader.
    private int sourceState;
    private NativeLegacyDialogSheet sourceRecovery;

    private boolean isReply() {
        return relatedFlag == Flag.ANSWERED;
    }

    private void focusInitialEditor(RecipientMvpView recipientMvpView) {
        boolean toAdded = !recipientMvpView.getToRecipients().isEmpty();
        boolean hasSubject = subjectView.length() != 0;
        switch (NativeComposer.editorFocus(toAdded, hasSubject)) {
            case TO: recipientMvpView.requestFocusOnToField(); break;
            case SUBJECT: subjectView.requestFocus(); break;
            case BODY: messageContentView.requestFocus(); break;
        }
    }

    private int initialSourcePlan(@Nullable String intentAction, boolean external, @Nullable Bundle saved) {
        // Explicit wire values, independent of the platform library's Mode ordinals.
        int requested = switch (intentAction == null ? "" : intentAction) {
            case ACTION_COMPOSE -> 0;
            case ACTION_REPLY -> 1;
            case ACTION_REPLY_ALL -> 2;
            case ACTION_FORWARD -> 3;
            case ACTION_FORWARD_AS_ATTACHMENT -> 4;
            case ACTION_EDIT_DRAFT -> 5;
            default -> -1;
        };
        if (!external && requested < 0) Log.w(TAG, "MessageCompose was started with an unsupported action");
        int plan = ComposerNavigation.sourceBeginV1(requested, external,
                saved != null && saved.getBoolean(STATE_KEY_SOURCE_MESSAGE_PROCED), saved != null,
                saved != null && saved.containsKey("composeSourceFailed"),
                saved != null && saved.getBoolean("composeSourceFailed"),
                saved != null && saved.getBoolean("continuedWithoutSource"));
        sourceState = plan & ~ComposerNavigation.LOAD;
        action = switch (plan & ComposerNavigation.MODE_MASK) {
            case 0 -> Mode.COMPOSE;
            case 1 -> Mode.REPLY;
            case 2 -> Mode.REPLY_ALL;
            case 3 -> Mode.FORWARD;
            case 4 -> Mode.FORWARD_AS_ATTACHMENT;
            case 5 -> Mode.EDIT_DRAFT;
            default -> throw new IllegalStateException("Unknown editor mode");
        };
        return plan;
    }

    private boolean requiresMessageSource() {
        return relatedFlag != null;
    }

    private boolean sourcePending(boolean interactive) {
        if ((sourceState & ComposerNavigation.SOURCE_PENDING) == 0) return false;
        if (interactive) {
            if ((sourceState & ComposerNavigation.RECOVER) != 0) showSourceRecovery();
            else Toast.makeText(this, R.string.status_loading_more, Toast.LENGTH_SHORT).show();
        }
        return true;
    }

    private MessageLoaderCallbacks messageLoaderCallbacks;
    private MessageViewInfo currentMessageViewInfo;

    private RecipientPresenter recipientPresenter;
    private MessageBuilder currentMessageBuilder;
    private ReplyToPresenter replyToPresenter;
    private static final String STATE_EDITED_SINCE_BUILD = "editedSinceBuild";
    // The Rust owner accepts only editor facts. The Android callback holds IDs and receipts.
    private int editorProgress;

    private boolean editorHas(int flags) { return (editorProgress & flags) == flags; }

    private void applyEditorProgress(int event, int value) {
        editorProgress = ComposerNavigation.editorProgressV1(editorProgress, event, value);
    }

    private Long draftMessageId = null;

    private Mode action;

    private boolean requestReadReceipt = AccountDefaultsProvider.DEFAULT_MESSAGE_READ_RECEIPT;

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

    // Never cache across async completions, rotation, or a deferred sheet callback.
    private int editorAccess() {
        return ComposerNavigation.access(hasPendingWrite(), isDraftInitializationPending());
    }

    private boolean admitExitOrDiscard() {
        int access = editorAccess();
        if (access == ComposerNavigation.EXIT_ONLY) finish();
        return access == ComposerNavigation.EDITABLE;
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

        ContextThemeWrapper themeContext = new ContextThemeWrapper(this, getThemeManager().getAppThemeResourceId());

        LayoutInflater themedLayoutInflater = LayoutInflater.from(themeContext);
        contentContainer.setLayoutInflater(themedLayoutInflater);
        composeContent = contentContainer.inflate();

        initializeActionBar();

        // on api level 15, setContentView() shows the progress bar for some reason...
        setProgressBarIndeterminateVisibility(false);

        final Intent intent = getIntent();
        if (savedInstanceState != null && savedInstanceState.getBoolean("continuedWithoutSource")) {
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
            applyEditorProgress(ComposerNavigation.EDITOR_CLOSE, savedInstanceState.getBoolean(STATE_FINISH_AFTER_SAVE) ? 1 : 0);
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
            applyEditorProgress(ComposerNavigation.EDITOR_DIRTY_CHANGE, 0);
            finish();
            return;
        }

        initializeInAppNotificationFragment();

        identityDropdown = new NativeComposerIdentityDropdown(
                findViewById(R.id.identity_dropdown), findViewById(R.id.identity_label), findViewById(R.id.identity),
                accountManager, this::canChooseIdentity, this::onAccountChosen);

        ReplyToView replyToView = new ReplyToView(this);
        replyToPresenter = new ReplyToPresenter(replyToView);

        RecipientMvpView recipientMvpView = new RecipientMvpView(this);
        messageLoaderCallbacks = new MessageComposeMessageLoaderCallback(recipientMvpView);
        ComposePgpInlineDecider composePgpInlineDecider = new ComposePgpInlineDecider();
        ComposePgpEnableByDefaultDecider composePgpEnableByDefaultDecider = new ComposePgpEnableByDefaultDecider();

        OpenPgpApiManager openPgpApiManager = new OpenPgpApiManager(getApplicationContext(), this);
        recipientPresenter = new RecipientPresenter(getApplicationContext(), getSupportLoaderManager(),
                openPgpApiManager, recipientMvpView, account, composePgpInlineDecider, composePgpEnableByDefaultDecider,
                AutocryptStatusInteractor.Companion.getInstance(), new ReplyToParser());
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
                markEdited();
            }
        };

        TextWatcher signTextWatcher = new SimpleTextWatcher() {
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                markEdited();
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

        quotedMessagePresenter.showOrHideQuotedText(QuoteMode.NONE);

        subjectView.setOnFocusChangeListener(this);
        messageContentView.setOnFocusChangeListener(this);

        IntentData intentData = indentDataMapper.initFromIntent(intent);

        if (intentData.getMailToUri() != null) {
            Uri uri = intentData.getMailToUri();
            if (MailTo.isMailTo(uri)) {
                MailTo mailTo = MailTo.parse(uri);
                if (mailTo != null) initializeFromMailto(mailTo);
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

        boolean external = intentData.getStartedByExternalIntent();
        int plan = initialSourcePlan(intent.getAction(), external, savedInstanceState);
        if ((plan & ComposerNavigation.ANSWERED) != 0) relatedFlag = Flag.ANSWERED;
        if ((plan & ComposerNavigation.FORWARDED) != 0) relatedFlag = Flag.FORWARDED;
        if (external) applyEditorProgress(ComposerNavigation.EDITOR_DIRTY_CHANGE, 1);

        // Let Android restore the active editor, selection and IME on recreation.
        if (savedInstanceState == null && action == Mode.COMPOSE) {
            focusInitialEditor(recipientMvpView);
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
        updateSignature();
        signatureView.addTextChangedListener(signTextWatcher);

        updateFrom();
        if (action != Mode.EDIT_DRAFT || savedInstanceState == null) {
            replyToPresenter.setIdentity(identity);
        }

        if (isDraftInitializationPending()) {
            composeContent.setVisibility(View.INVISIBLE);
        }

        if ((plan & ComposerNavigation.LOAD) != 0) startSourceLoad(intent);

        updateMessageFormat();

        // Set font size of input controls
        int fontSize = LegacyMail.getFontSizes().getMessageComposeInput();
        replyToView.setFontSizes(LegacyMail.getFontSizes(), fontSize);
        recipientMvpView.setFontSizes(LegacyMail.getFontSizes(), fontSize);
        quotedMessageMvpView.setFontSizes(LegacyMail.getFontSizes(), fontSize);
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

        if ((sourceState & ComposerNavigation.METADATA) != 0) {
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
        if ((sourceState & ComposerNavigation.SOURCE_CAN_RECOVER) == 0 || isFinishing() || isDestroyed()) return;
        if (messageLoaderHelper != null) {
            messageLoaderHelper.retireFailedComposeSource();
            messageLoaderHelper = null;
        }
        if (which == android.content.DialogInterface.BUTTON_POSITIVE) {
            int next = ComposerNavigation.sourceTransitionV1(sourceState, ComposerNavigation.SOURCE_RETRY);
            if (next == sourceState) return;
            sourceState = next;
            startSourceLoad(getIntent());
        } else if (which == android.content.DialogInterface.BUTTON_NEGATIVE) {
            continueWithoutSource();
        }
    }

    private void continueWithoutSource() {
        int next = ComposerNavigation.sourceTransitionV1(sourceState, ComposerNavigation.SOURCE_CONTINUE);
        if (next == sourceState) return;
        attachmentPresenter.attachmentProgressDialogCancelled();
        sourceState = next;
        action = Mode.COMPOSE;
        relatedMessageReference = null;
        relatedFlag = null;
        repliedToMessageId = null;
        referencedMessageIds = null;
        currentMessageViewInfo = null;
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
        quotedMessagePresenter.showOrHideQuotedText(QuoteMode.NONE);
        for (app.smallthings.email.legacy.activity.misc.Attachment part : attachmentPresenter.createAttachmentList()) {
            if (part.isInternalAttachment()) attachmentPresenter.onClickRemoveAttachment(part.uri);
        }
        markEdited();
        updateMessageFormat();
        invalidateOptionsMenu();
    }

    private boolean isDraftInitializationPending() {
        return (sourceState & ComposerNavigation.SOURCE_DRAFT_PENDING) != 0;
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
        checkToSaveDraftImplicitly(isPausingOnConfigurationChange, isInSubActivity);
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
        outState.putBoolean("composeSourceFailed", (sourceState & ComposerNavigation.RECOVER) != 0);
        outState.putBoolean("continuedWithoutSource", (sourceState & ComposerNavigation.SOURCE_CONTINUED) != 0);
        outState.putString("composeSession", composerSession);
        outState.putString("composeAction", composerAction);
        outState.putString("composeDraftRevision", draftRevision);

        if (account != null) outState.putString(STATE_COMPOSE_ACCOUNT, account.getId().toString());
        if (previousDraft != null) {
            outState.putString(STATE_OLD_DRAFT_ACCOUNT, previousDraft.account.toString());
            outState.putLong(STATE_OLD_DRAFT_ID, previousDraft.id);
        }
        outState.putBoolean(STATE_FINISH_AFTER_SAVE, editorHas(ComposerNavigation.EDITOR_CLOSE_AFTER_SAVE));
        outState.putBoolean(STATE_KEY_SOURCE_MESSAGE_PROCED, (sourceState & ComposerNavigation.SOURCE_PROCESSED) != 0);
        if (draftMessageId != null) {
            outState.putLong(STATE_KEY_DRAFT_ID, draftMessageId);
        }
        outState.putParcelable(STATE_IDENTITY, identity);
        outState.putBoolean(STATE_DRAFT_IDENTITY_SNAPSHOT, draftIdentitySnapshot);
        outState.putBoolean(STATE_IDENTITY_CHANGED, identityChanged);
        outState.putString(STATE_IN_REPLY_TO, repliedToMessageId);
        outState.putString(STATE_REFERENCES, referencedMessageIds);
        outState.putBoolean(STATE_KEY_READ_RECEIPT, requestReadReceipt);
        outState.putBoolean(STATE_KEY_CHANGES_MADE_SINCE_LAST_SAVE, editorHas(ComposerNavigation.EDITOR_DIRTY));
        outState.putBoolean(STATE_EDITED_SINCE_BUILD, editorHas(ComposerNavigation.EDITOR_EDITED));
        outState.putBoolean(STATE_ALREADY_NOTIFIED_USER_OF_EMPTY_SUBJECT, editorHas(ComposerNavigation.EDITOR_SUBJECT_WARNED));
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
        Identity restoredIdentity = BundleCompat.getParcelable(savedInstanceState, STATE_IDENTITY, Identity.class);
        if (restoredIdentity == null) {
            restoredIdentity = identity;
        }
        if (action == Mode.EDIT_DRAFT) {
            // Bind the saved identity before the view hierarchy restores the edited recipient tokens.
            replyToPresenter.setIdentity(restoredIdentity);
        }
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
        identity = restoredIdentity;
        draftIdentitySnapshot = savedInstanceState.getBoolean(STATE_DRAFT_IDENTITY_SNAPSHOT, action == Mode.EDIT_DRAFT);
        identityChanged = savedInstanceState.getBoolean(STATE_IDENTITY_CHANGED);
        repliedToMessageId = savedInstanceState.getString(STATE_IN_REPLY_TO);
        referencedMessageIds = savedInstanceState.getString(STATE_REFERENCES);
        applyEditorProgress(ComposerNavigation.EDITOR_RESTORE,
                (savedInstanceState.getBoolean(STATE_KEY_CHANGES_MADE_SINCE_LAST_SAVE) ? ComposerNavigation.EDITOR_DIRTY : 0)
                | (savedInstanceState.getBoolean(STATE_EDITED_SINCE_BUILD) ? ComposerNavigation.EDITOR_EDITED : 0)
                | (savedInstanceState.getBoolean(STATE_ALREADY_NOTIFIED_USER_OF_EMPTY_SUBJECT) ? ComposerNavigation.EDITOR_SUBJECT_WARNED : 0));
        final List<Integer> activeInAppNotifications = savedInstanceState
                .getIntegerArrayList(STATE_ACTIVE_IN_APP_NOTIFICATIONS);
        if (activeInAppNotifications != null && !activeInAppNotifications.isEmpty()) {
            this.activeInAppNotifications.addAll(activeInAppNotifications);
        }

        updateFrom();

        updateMessageFormat();
    }

    private void setTitle() {
        setTitle(titleResource(action));
    }

    @androidx.annotation.StringRes
    static int titleResource(Mode mode) {
        return switch (NativeComposer.isAvailable() ? NativeComposer.title(mode) : mode) {
            case COMPOSE, EDIT_DRAFT -> R.string.compose_title_compose;
            case REPLY -> R.string.compose_title_reply;
            case REPLY_ALL -> R.string.compose_title_reply_all;
            case FORWARD -> R.string.compose_title_forward;
            case FORWARD_AS_ATTACHMENT -> R.string.compose_title_forward_as_attachment;
        };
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

        builder.setThreadHeaders(MimeUtility.unfold(subjectView.getText().toString()),
                        requestReadReceipt, repliedToMessageId, referencedMessageIds)
                .setSentDate(new Date())
                .setHideTimeZone(privacyAccount.isHideTimeZone())
                .setUserAgent(privacyAccount.isHideUserAgent() ? null
                        : DI.get(CoreResourceProvider.class).userAgent(privacyAccount))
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
        int checked = ComposerNavigation.editorProgressV1(editorProgress, ComposerNavigation.EDITOR_CHECK_SUBJECT,
                subjectView.getText().length());
        if (checked != editorProgress) {
            Toast.makeText(this, R.string.empty_subject, Toast.LENGTH_LONG).show();
            editorProgress = checked;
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
        if (editorAccess() != ComposerNavigation.EDITABLE) return;
        if (sourcePending(true) || recipientPresenter.hasUnresolvedDraftRecipients(isReply(), true)) return;
        if (!account.hasDraftsFolder()) {
            Toast.makeText(this, R.string.compose_error_no_draft_folder, Toast.LENGTH_SHORT).show();
            return;
        }

        if (attachmentPresenter.checkOkForSendingOrDraftSaving(WaitingAction.SAVE)) {
            return;
        }

        performSaveAfterChecks(true);
    }

    private void checkToSaveDraftImplicitly() {
        checkToSaveDraftImplicitly(false, false);
    }

    private void checkToSaveDraftImplicitly(boolean changingConfiguration, boolean inSubActivity) {
        if (!ComposerNavigation.autosave(changingConfiguration, inSubActivity,
                currentMessageBuilder != null, hasPendingWrite(), editorHas(ComposerNavigation.EDITOR_DIRTY), account != null,
                isDraftInitializationPending(), account != null && account.hasDraftsFolder(),
                attachmentPresenter == null || attachmentPresenter.hasMissingDraftParts())) return;

        // This can register a waiter. Do not run it on a rejected snapshot.
        if (attachmentPresenter.deferImplicitSaveIfNeeded()) return;

        performSaveAfterChecks(false);
    }

    private void performSaveAfterChecks(boolean close) {
        if (hasPendingWrite() || sourcePending(false) || recipientPresenter.hasUnresolvedDraftRecipients(isReply(), false)) return;
        applyEditorProgress(ComposerNavigation.EDITOR_START_SAVE, close ? 1 : 0);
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
        if (!admitExitOrDiscard()) return;
        if (draftMessageId != null) {
            messagingController.deleteDraft(account.getId(), draftMessageId);
        }
        internalMessageHandler.sendEmptyMessage(MSG_DISCARDED_DRAFT);
        finishWithoutChanges();
    }

    private void finishWithoutChanges() {
        draftMessageId = null;
        applyEditorProgress(ComposerNavigation.EDITOR_DIRTY_CHANGE, 0);

        if (editorHas(ComposerNavigation.EDITOR_NAVIGATE_UP)) {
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

    @Nullable
    public String contactPickerOwner(LegacyAccount owner) {
        return owner != null && owner == account && !isFinishing() && !isDestroyed()
                ? composerSession : null;
    }

    public void showContactPicker(int requestCode) {
        requestCode |= REQUEST_MASK_RECIPIENT_PRESENTER;
        isInSubActivity = true;
        startActivityForResult(ContactIntentHelper.getContactPickerIntent(), requestCode);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        isInSubActivity = false;

        int owner = ComposerNavigation.activityOwnerV1(requestCode, REQUEST_IMAGE_CAPTURE, resultCode == Activity.RESULT_OK);
        int local = requestCode ^ owner;
        switch (owner) {
            case REQUEST_MASK_MESSAGE_BUILDER -> {
                if (currentMessageBuilder == null) {
                    Log.e(TAG, "Got a message builder activity result for no message builder, " +
                            "this is an illegal state!");
                    return;
                }
                if (!isSending()) showEncryptedMessageProgressIndicatorIfNeeded();
                currentMessageBuilder.onActivityResult(local, resultCode, data, this);
            }
            case REQUEST_MASK_RECIPIENT_PRESENTER -> recipientPresenter.onActivityResult(local, resultCode, data);
            case REQUEST_MASK_LOADER_HELPER -> messageLoaderHelper.onActivityResult(local, resultCode, data);
            case REQUEST_MASK_ATTACHMENT_PRESENTER -> attachmentPresenter.onActivityResult(resultCode, local, data);
            case ComposerNavigation.CAPTURE -> {
                Uri captured = cameraCaptureHandler.getCapturedImageUri();
                if (captured == null) {
                    Toast.makeText(this, R.string.camera_capture_lost, Toast.LENGTH_LONG).show();
                    return;
                }
                attachmentPresenter.onActivityResult(resultCode, REQUEST_CODE_ATTACHMENT_URI, new Intent().setData(captured));
            }
            default -> super.onActivityResult(requestCode, resultCode, data);
        }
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
        return editorAccess() == ComposerNavigation.EDITABLE && !isFinishing() && !isDestroyed() && hasWindowFocus();
    }

    private void onAccountChosen(LegacyAccount account, Identity identity) {
        if (editorAccess() != ComposerNavigation.EDITABLE) return;
        int plan = ComposerNavigation.senderChange(this.account.getId().equals(account.getId()),
                action == Mode.EDIT_DRAFT, editorHas(ComposerNavigation.EDITOR_DIRTY), draftMessageId != null,
                previousDraft != null, previousDraft != null && previousDraft.account.equals(account.getId()));
        if ((plan & ComposerNavigation.SWITCH_ACCOUNT) != 0) {
            if ((plan & ComposerNavigation.DETACH_REFERENCE) != 0) relatedMessageReference = null;
            if ((plan & ComposerNavigation.PARK_ACTIVE) != 0) {
                previousDraft = new DraftKey(this.account.getId(), draftMessageId);
            }
            draftMessageId = null;
            this.account = account;
            if ((plan & ComposerNavigation.RECOVER_PREVIOUS) != 0) {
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
        }
        switchToIdentity(identity);
        if ((plan & ComposerNavigation.REPLACE_DRAFT) != 0) checkToSaveDraftImplicitly();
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
        markEdited();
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
        updateSignature(ComposerNavigation.senderPresentation(false, false, false, false,
                identity.getSignatureUse(), identity.getSignatureIsHtml(), identity.getSignature() != null));
    }

    private void updateSignature(int plan) {
        boolean enabled = (plan & ComposerNavigation.USE_SIGNATURE) != 0;
        boolean preview = (plan & ComposerNavigation.PREVIEW_SIGNATURE) != 0;
        // The EditText holds the raw outgoing value even when the WebView is visible.
        // Disabling signatures must not clear that value or fire an edit callback.
        String signature = enabled ? CrLfConverter.toLf(identity.getSignature()) : null;
        if (enabled) signatureView.setText(signature);
        signatureView.setVisibility(enabled && !preview ? View.VISIBLE : View.GONE);
        if (preview) {
            WebViewConfig appearance = signaturePreview.buildWebConfig();
            signatureHtmlPreview.configure(appearance);
            signatureHtmlPreview.displaySignature(signaturePreview.buildSignatureHtmlPreviewText(signature, appearance));
        }
        signatureHtmlPreview.setVisibility(preview ? View.VISIBLE : View.GONE);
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
        markEdited();
    }

    @Override
    public void onAttachmentRemoved() {
        markEdited();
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
        int access = editorAccess();
        if (access == ComposerNavigation.BLOCKED) return true;
        int id = item.getItemId();
        if (access != ComposerNavigation.EDITABLE && id != android.R.id.home) return true;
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

        if (isFinishing() || isDestroyed() || recipientPresenter == null) {
            return false;
        }

        getMenuInflater().inflate(R.menu.message_compose_option, menu);

        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        // A queued framework callback can prepare an empty menu after creation was
        // declined while finishing. Do not update presenters or native UI on exit.
        if (isFinishing() || isDestroyed() || recipientPresenter == null) {
            return false;
        }
        super.onPrepareOptionsMenu(menu);

        if (!recipientPresenter.bindNativeMenu(menu, editorAccess() != ComposerNavigation.EDITABLE)) {
            return false;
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
        if (!admitExitOrDiscard()) return;
        applyEditorProgress(ComposerNavigation.EDITOR_EXIT_DIRECTION, shouldNavigateUp ? 1 : 0);

        boolean unsaved = hasUnsavedContent();
        int route = ComposerNavigation.exitRoute(unsaved, account != null && account.hasDraftsFolder(),
                draftMessageId != null, action == Mode.EDIT_DRAFT, shouldNavigateUp);
        switch (route) {
            case ComposerNavigation.SAVE_OR_DISCARD:
                showDraftDecision(ComposerDraftDialog.Kind.SAVE_OR_DISCARD);
                break;
            case ComposerNavigation.WITHOUT_FOLDER:
                showDraftDecision(ComposerDraftDialog.Kind.DISCARD_WITHOUT_DRAFT_FOLDER);
                break;
            case ComposerNavigation.DISCARD_NEW:
                if (draftMessageId == null) onDiscard();
                break;
            case ComposerNavigation.DEFAULT_FOLDER:
                openDefaultFolder();
                break;
            case ComposerNavigation.FINISH:
                finish();
                break;
            default:
                throw new IllegalStateException("Invalid composer exit route");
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

    private boolean hasUnsavedContent() {
        // Restoration can publish a clean baseline before the editor is bound.
        boolean dirty = editorHas(ComposerNavigation.EDITOR_DIRTY);
        int result = ComposerNavigation.content(dirty, dirty && messageContentView.length() != 0,
                dirty && subjectView.length() != 0, dirty && attachmentPresenter.hasVisibleAttachments());
        return switch (result) {
            case ComposerNavigation.EMPTY -> false;
            case ComposerNavigation.PRESENT -> true;
            case ComposerNavigation.INSPECT_ADDRESSES ->
                    !recipientPresenter.getToAddresses().isEmpty() ||
                    !recipientPresenter.getCcAddresses().isEmpty() ||
                    !recipientPresenter.getBccAddresses().isEmpty() ||
                    replyToPresenter.hasNonDefaultAddresses();
            default -> throw new IllegalStateException("Invalid draft content disposition");
        };
    }

    public void onProgressCancel(ProgressDialogFragment fragment) {
        attachmentPresenter.attachmentProgressDialogCancelled();
    }

    private void showDraftDecision(ComposerDraftDialog.Kind kind) {
        if (account == null || isFinishing() || isDestroyed() || isDraftInitializationPending()) {
            return;
        }
        ComposerDraftDialog.open(getSupportFragmentManager(), kind, account.getId().toString(), draftMessageId,
                editorHas(ComposerNavigation.EDITOR_NAVIGATE_UP));
    }

    @Override
    public void onDraftDecision(ComposerDraftDialog.Decision decision, String expectedAccount, Long expectedDraft,
            boolean navigateUp) {
        if (account == null || isFinishing() || isDestroyed() || isDraftInitializationPending() ||
                !account.getId().toString().equals(expectedAccount) || !Objects.equals(draftMessageId, expectedDraft)) {
            return;
        }
        applyEditorProgress(ComposerNavigation.EDITOR_EXIT_DIRECTION, navigateUp ? 1 : 0);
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
        markEdited();
    }

    private void markEdited() {
        // Once dirty and edited, further keystrokes do not cross JNI.
        if (!editorHas(ComposerNavigation.EDITOR_DIRTY | ComposerNavigation.EDITOR_EDITED)) applyEditorProgress(ComposerNavigation.EDITOR_MARK_EDITED, 0);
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
    private void processSourceMessage(MessageViewInfo info) {
        boolean keepSourceEdits = requiresMessageSource() && hasUnsavedContent();
        try {
            switch (action) {
                case REPLY, REPLY_ALL -> projectSource(info, true);
                case FORWARD, FORWARD_AS_ATTACHMENT -> projectSource(info, false);
                case EDIT_DRAFT -> processDraftMessage(info);
                default -> Log.w(TAG, "processSourceMessage() called with unsupported action");
            }
        } catch (MessagingException e) {
            Log.e(TAG, e, "Error while processing source message: ");
            if (requiresMessageSource()) {
                sourceState = ComposerNavigation.sourceTransitionV1(sourceState, ComposerNavigation.SOURCE_FAIL);
                Toast.makeText(this, R.string.status_invalid_id_error, Toast.LENGTH_SHORT).show();
                return;
            }
            if (action == Mode.EDIT_DRAFT) {
                failInitialDraftLoad();
                return;
            }
        }

        sourceState = ComposerNavigation.sourceTransitionV1(sourceState, ComposerNavigation.SOURCE_APPLY);
        closeSourceRecovery();
        applyEditorProgress(ComposerNavigation.EDITOR_DIRTY_CHANGE, keepSourceEdits ? 1 : 0);
        updateMessageFormat();
    }

    private void projectSource(MessageViewInfo info, boolean reply) throws MessagingException {
        Message message = info.message;
        String parent = message.getMessageId();
        int plan = ComposerNavigation.sourceHeaders(reply, subjectView.length() == 0,
                info.subject != null, !TextUtils.isEmpty(parent));
        if ((plan & ComposerNavigation.SEED_SUBJECT) != 0) {
            subjectView.setText(ComposerFields.subject(info.subject, !reply));
        }
        if (reply) recipientPresenter.initFromReplyToMessage(message, action == Mode.REPLY_ALL);
        if ((plan & ComposerNavigation.USE_PARENT) != 0) {
            repliedToMessageId = parent;
            referencedMessageIds = parent;
            if ((plan & ComposerNavigation.EXTEND_CHAIN) != 0) {
                String[] fields = message.getReferences();
                if (fields != null && fields.length > 0) {
                    // Keep the raw UTF-16 field order. MimeMessage owns final folding.
                    StringBuilder chain = new StringBuilder();
                    for (String field : fields) chain.append(field);
                    referencedMessageIds = chain.append(' ').append(parent).toString();
                }
            }
        }
        if (reply) {
            quotedMessagePresenter.initFromReplyToMessage(info, action);
            if (isReply()) setIdentityFromMessage(message);
            return;
        }
        if (action == Mode.FORWARD_AS_ATTACHMENT) {
            attachmentPresenter.processMessageToForwardAsAttachment(info);
        } else {
            quotedMessagePresenter.processMessageToForward(info);
            attachmentPresenter.processMessageToForward(info);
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
        String[] headers = messageViewInfo.message.getHeader(LegacyMail.IDENTITY_HEADER);
        if (headers.length == 0) headers = messageViewInfo.rootPart.getHeader(LegacyMail.IDENTITY_HEADER);
        String header = headers.length == 0 ? null : headers[0];
        Map<IdentityField, String> fields = IdentityHeaderParser.parse(header);
        quotedMessagePresenter.processDraftMessage(messageViewInfo, fields,
                () -> bindDraftEnvelope(messageViewInfo, header == null, fields));
        if (messageViewInfo.message instanceof LocalMessage local &&
                !messageViewInfo.isMessageIncomplete && messageViewInfo.attachments != null) {
            for (CryptoResultAnnotation result = messageViewInfo.cryptoResultAnnotation; result != null;
                    result = result.getEncapsulatedResult()) {
                if (result.getErrorType() != CryptoResultAnnotation.CryptoError.OPENPGP_OK) return;
            }
            draftRevision = local.getLoadedDraftRevision();
        }
    }

    private void bindDraftEnvelope(MessageViewInfo messageViewInfo, boolean missingHeader,
            Map<IdentityField, String> k9identity) {
        currentMessageViewInfo = messageViewInfo;
        Message message = messageViewInfo.message;
        draftRevision = null;
        draftMessageId = messagingController.getId(message);
        checkPreviousSend();
        subjectView.setText(messageViewInfo.subject);

        recipientPresenter.initFromDraftMessage(message);

        // Edit as New shares this loader with Drafts. Only restore an outgoing request from our draft folder.
        if (relatedMessageReference != null && account.getId().equals(relatedMessageReference.getAccountId()) &&
                Objects.equals(account.getDraftsFolderId(), relatedMessageReference.getFolderId())) {
            requestReadReceipt = message.getHeader(MimeHeader.HEADER_DISPOSITION_NOTIFICATION_TO).length != 0 ||
                    message.getHeader(MimeHeader.HEADER_X_CONFIRM_READING_TO).length != 0 ||
                    message.getHeader(MimeHeader.HEADER_RETURN_RECEIPT_TO).length != 0;
        }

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

        if ((sourceState & ComposerNavigation.SOURCE_PROCESSED) == 0) {
            attachmentPresenter.processDraftMessage(messageViewInfo);
        }

        // A present but empty header is still a draft, not permission to use its From.
        Identity sender = missingHeader ? IdentityHelper.getSenderIdentityFromMessage(account, message) : null;
        Identity fallback = sender != null ? sender : identity;
        boolean signature = k9identity.containsKey(IdentityField.SIGNATURE);
        int plan = ComposerNavigation.senderPresentation(
                k9identity.containsKey(IdentityField.NAME), k9identity.containsKey(IdentityField.EMAIL), signature,
                Boolean.parseBoolean(k9identity.get(IdentityField.SIGNATURE_IS_HTML)),
                !signature && message instanceof LocalMessage local && local.getFolder().getSignatureUse(),
                fallback.getSignatureIsHtml(), fallback.getSignature() != null);
        signatureChanged |= (plan & ComposerNavigation.SIGNATURE_EDIT) != 0;
        identityChanged |= (plan & ComposerNavigation.SENDER_EDIT) != 0;
        if (k9identity.containsKey(IdentityField.ORIGINAL_MESSAGE)) {
            MessageReference reference = MessageReference.parse(k9identity.get(IdentityField.ORIGINAL_MESSAGE));
            relatedMessageReference = reference != null && accountManager.findById(reference.getAccountId()) != null
                    ? reference : null;
        }

        // Only sender and signature fields are draft-owned. Reply-To loads independently.
        identity = new Identity(null, k9identity.getOrDefault(IdentityField.NAME, fallback.getName()),
                k9identity.getOrDefault(IdentityField.EMAIL, fallback.getEmail()),
                k9identity.getOrDefault(IdentityField.SIGNATURE, fallback.getSignature()),
                (plan & ComposerNavigation.USE_SIGNATURE) != 0, (plan & ComposerNavigation.HTML_SIGNATURE) != 0, null);
        draftIdentitySnapshot = true;
        updateSignature(plan);
        updateFrom();
        replyToPresenter.setIdentity(identity);
        replyToPresenter.initFromDraftMessage(message);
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

    public void updateMessageFormat() {
        currentMessageFormat = ComposerNavigation.plainText(quotedMessagePresenter.includeQuotedText(),
                quotedMessagePresenter.isForcePlainText(), recipientPresenter.isForceTextMessageFormat())
                ? SimpleMessageFormat.TEXT : SimpleMessageFormat.HTML;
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
            showQueueProgress();
            pendingSave.start(this, editorHas(ComposerNavigation.EDITOR_CLOSE_AFTER_SAVE));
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
    public boolean ownsWrite(SaveMessageTask ticket) { return pendingSave == ticket; }

    @Override
    public boolean editedSinceBuild() { return editorHas(ComposerNavigation.EDITOR_EDITED); }

    @Override
    public void onDraftSaved(SaveMessageTask ticket, Long savedId, int effect) {
        if (!ownsWrite(ticket)) return;
        pendingSave = null;
        applyEditorProgress(ComposerNavigation.EDITOR_CLOSE, 0);
        dismissQueueProgress();
        setProgressBarIndeterminateVisibility(false);
        if (effect == ComposerNavigation.WRITE_RETRY) {
            applyEditorProgress(ComposerNavigation.EDITOR_DRAFT_RECEIPT, effect);
            Toast.makeText(this, R.string.message_compose_draft_save_failed, Toast.LENGTH_LONG).show();
            return;
        }

        draftRevision = ticket.getRevision();
        draftMessageId = savedId;
        applyEditorProgress(ComposerNavigation.EDITOR_DRAFT_RECEIPT, effect);
        releasePreviousDraft();
        Toast.makeText(this, R.string.message_saved_toast, Toast.LENGTH_LONG).show();
        if (effect == ComposerNavigation.WRITE_CLOSE) finish();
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
            applyEditorProgress(ComposerNavigation.EDITOR_DIRTY_CHANGE, 0);
            finish();
        } else {
            applyEditorProgress(ComposerNavigation.EDITOR_DIRTY_CHANGE, 1);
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

    public void loadLocalMessageForDisplay(MessageViewInfo messageViewInfo, Mode action) {
        applySource(messageViewInfo, action, true);
    }

    private int applySource(MessageViewInfo info, Mode mode, boolean editQuote) {
        int effect = ComposerNavigation.sourceDeliveryV2(sourceState, editQuote, true, info.isMessageIncomplete, info.hasDecodedDraftAttachmentList);
        switch (effect) {
            case ComposerNavigation.CLOSE_DRAFT -> failInitialDraftLoad();
            case ComposerNavigation.REJECT_DRAFT_ATTACHMENTS -> attachmentPresenter.onCompleteMessageDownloadFailed();
            case ComposerNavigation.REFRESH_DRAFT_ATTACHMENTS -> attachmentPresenter.processDraftMessage(info);
            case ComposerNavigation.INITIALIZE_SOURCE -> {
                if (action != Mode.EDIT_DRAFT) currentMessageViewInfo = info;
                processSourceMessage(info);
            }
            case ComposerNavigation.REFRESH_QUOTE -> {
                currentMessageViewInfo = info;
                try {
                    quotedMessagePresenter.populateUIWithQuotedMessage(info, true, mode);
                } catch (MessagingException e) {
                    quotedMessagePresenter.showOrHideQuotedText(QuoteMode.HIDE);
                    Log.e(TAG, e, "Could not re-process source message; deleting quoted text to be safe.");
                }
                updateMessageFormat();
            }
            default -> throw new IllegalStateException("Unknown source delivery");
        }
        return effect;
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
            sourceLoadFailed(R.string.status_invalid_id_error, false);
        }

        private void sourceLoadFailed(int reason, boolean download) {
            // A download posts progress-off before closing even an incomplete draft.
            if (download) internalMessageHandler.sendEmptyMessage(MSG_PROGRESS_OFF);
            switch (ComposerNavigation.sourceDeliveryV2(sourceState, false, false, false, false)) {
                case ComposerNavigation.CLOSE_DRAFT -> {
                    failInitialDraftLoad();
                    return;
                }
                case ComposerNavigation.RECOVER_SOURCE_FAILURE ->
                        sourceState = ComposerNavigation.sourceTransitionV1(sourceState, ComposerNavigation.SOURCE_FAIL);
                case ComposerNavigation.REPORT_SOURCE_FAILURE -> {}
                default -> throw new IllegalStateException("Unknown source failure");
            }
            if (!download) internalMessageHandler.sendEmptyMessage(MSG_PROGRESS_OFF);
            Toast.makeText(MessageCompose.this, reason, Toast.LENGTH_LONG).show();
            attachmentPresenter.onCompleteMessageDownloadFailed();
        }

        @Override
        public void onMessageViewInfoLoadFinished(MessageViewInfo messageViewInfo) {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            internalMessageHandler.sendEmptyMessage(MSG_PROGRESS_OFF);

            int effect = applySource(messageViewInfo, action, false);
            if (effect == ComposerNavigation.REJECT_DRAFT_ATTACHMENTS || effect == ComposerNavigation.CLOSE_DRAFT) return;

            if (isFinishing() || isDestroyed() || isDraftInitializationPending()) {
                return;
            }
            composeContent.setVisibility(View.VISIBLE);
            invalidateOptionsMenu();

            if (effect == ComposerNavigation.INITIALIZE_SOURCE) focusInitialEditor(recipientMvpView);
        }

        @Override
        public void onMessageViewInfoLoadFailed(MessageViewInfo messageViewInfo) {
            sourceLoadFailed(R.string.status_loading_error, false);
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
            runOnUiThread(() -> sourceLoadFailed(R.string.status_invalid_id_error, true));
        }

        @Override
        public void onDownloadErrorNetworkError() {
            runOnUiThread(() -> sourceLoadFailed(R.string.status_network_error, true));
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
            NativeComposer.AttachmentRow row = NativeComposer.attachment(metadata, complete, image);
            if (row.named) {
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
            progressBar.setVisibility(row.loading ? View.VISIBLE : View.GONE);
            ImageView preview = view.findViewById(R.id.attachment_preview);
            preview.setVisibility(row.preview ? View.VISIBLE : View.GONE);
            ImageView type = view.findViewById(R.id.attachment_type);
            type.setImageResource(row.preview ? R.drawable.ic_image : R.drawable.ic_draft);
            if (row.preview) {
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
                MessageCompose.this.performSaveAfterChecks(true);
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
}
