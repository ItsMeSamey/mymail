# Add project specific ProGuard rules here.

# Release builds retain R8 mappings while shortening implementation names.

# Preserve the line number information for debugging stack traces.
-keepattributes SourceFile,LineNumberTable

# Library specific rules
-dontnote android.net.http.*
-dontnote org.apache.commons.codec.**
-dontnote org.apache.http.**
-dontnote com.squareup.moshi.**
-dontnote com.github.amlcurran.showcaseview.**
-dontnote de.cketti.safecontentresolver.**
-dontnote com.tokenautocomplete.**

-dontwarn okio.**
-dontwarn com.squareup.moshi.**

# Glide
-keep public class * extends com.bumptech.glide.module.AppGlideModule
-keep public class * extends com.bumptech.glide.module.LibraryGlideModule
-keep public enum com.bumptech.glide.load.ImageHeaderParser$** {
  **[] $VALUES;
  public *;
}

# Project specific rules
-dontnote app.smallthings.email.legacy.ui.messageview.**
-dontnote app.smallthings.email.legacy.view.**

-assumevalues class * extends android.view.View {
    boolean isInEditMode() return false;
}

-keep public class org.openintents.openpgp.**

-keepclassmembers class * extends androidx.appcompat.widget.SearchView {
    public <init>(android.content.Context);
}

-keep class app.smallthings.email.legacy.mail.oauth.XOAuth2Response { *; }

# okhttp rules
# see: https://github.com/square/okhttp/blob/master/okhttp/src/main/resources/META-INF/proguard/okhttp3.pro

# JSR 305 annotations are for embedding nullability information.
-dontwarn javax.annotation.**

# A resource is loaded with a relative path so the package of this class must be preserved.
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# Animal Sniffer compileOnly dependency to ensure APIs are compatible with older versions of Java.
-dontwarn org.codehaus.mojo.animal_sniffer.*

# OkHttp platform used only on JVM and when Conscrypt dependency is available.
-dontwarn okhttp3.internal.platform.ConscryptPlatform

-dontwarn kotlinx.serialization.KSerializer
-dontwarn kotlinx.serialization.Serializable
-dontwarn org.apache.http.client.methods.CloseableHttpResponse
-dontwarn org.slf4j.impl.StaticLoggerBinder

-keep,allowshrinking class com.tokenautocomplete.TokenCompleteTextView

# Durable queue records use stable enum names and the Rust codec's two JNI entry points.
-keep class app.smallthings.email.core.common.mail.Flag { *; }
-keep,allowoptimization class app.smallthings.email.legacy.controller.PendingCommandSerializer { native <methods>; }

# Historical Java saved-state scopes still require the original names and metadata.
-keep class app.smallthings.email.legacy.controller.IncomingMailboxScope { <fields>; }

# Java serialization invokes these private hooks to preserve the recipient photo URI.
-keepclassmembers class app.smallthings.email.legacy.view.RecipientSelectView$Recipient {
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
}

# Saved recipient tokens cross unminified-to-optimized app updates.
# Recipient pins the UID measured from prior-build ART serialization. Preserve
# its stored member shape, explicit UID and descriptor identities.
-keep,includedescriptorclasses class app.smallthings.email.legacy.view.RecipientSelectView$Recipient { *; }

# Address already declares serialVersionUID = 1L. Keep the serialized
# shape, UID and parse=false constructor used by the stored tuple adapter.
-keep class app.smallthings.email.legacy.mail.Address {
    private static final long serialVersionUID;
    private java.lang.String address;
    private java.lang.String personal;
    public <init>(java.lang.String,java.lang.String,boolean);
}
-keep,allowoptimization class app.smallthings.email.legacy.mail.AddressStorage { native <methods>; }

# The stored enum type and constant names must survive instead of becoming an int.
-keep enum app.smallthings.email.legacy.view.RecipientSelectView$RecipientCryptoStatus { *; }

# Parcel stores these concrete class names; Android's existing CREATOR rule
# preserves their creator fields. Their parcel implementation may still shrink
# unused members without changing the persisted class identity.
-keepnames class com.tokenautocomplete.TokenCompleteTextView$SavedState
-keepnames class com.tokenautocomplete.CharacterTokenizer

# WorkManager persists this class name and constructs it using the standard public constructor.
-keep,allowoptimization class app.smallthings.email.feature.mcp.runtime.McpOperationWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

-keep,allowoptimization class org.smallthingz.ui.NativeInboxRow { native <methods>; }
-keep,allowoptimization class app.smallthings.email.feature.mail.message.list.ui.component.organism.MessageRowHeader { native <methods>; }
-keep,allowoptimization class app.smallthings.email.feature.mail.message.list.ui.component.organism.InboxRebind { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.NativeMailChoice { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.NativeDateChoice { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.NativeChoiceWindow { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.MailServerFormPresentation { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.NativeSurfaceMaterial { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.NativeComposer { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.MailComposerForm { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.NativeMailNotification { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.NativeReaderHeader { native <methods>; int measureLabel(boolean,int); }
-keep,allowoptimization class org.smallthingz.ui.NativeUi { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.MailMessageDetails { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.MailAdaptivePanes { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.SettingsHome { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.FolderAssignments { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.NativeAccountMenu { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.NativeStorageOverview { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.NativeStorageCategory { native <methods>; }

-keep class org.smallthingz.ui.SettingsToggleRow { native <methods>; long measureChildSlot(int,int,int); }

-keep,allowoptimization class org.smallthingz.ui.NativeInspection { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.InspectionFooterGeometry { native <methods>; long measureAction(int,int,int); }
-keep,allowoptimization class app.smallthings.email.core.ui.dialog.InspectionActionSurface { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.NativeBoundedDialog { native <methods>; long measureSlot(int,int,int); }

-keep,allowoptimization class org.smallthingz.ui.NativeSettingsLabel { native <methods>; }
# Static grammar tables bind XML role and occurrence kind by their exact names.
-keep enum app.smallthings.email.legacy.preferences.XmlTag { *; }
-keep enum app.smallthings.email.legacy.preferences.BackupWire$Action { *; }
-keep,allowoptimization class app.smallthings.email.legacy.preferences.Settings { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.ui.settings.export.SettingsExportViewModel { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.preferences.XmlSettingsParser {
    native <methods>;
    private int next(java.lang.Object);
    private int probe(java.lang.Object,int);
    private java.lang.Object effect(int,java.lang.Object,int,java.lang.Object);
}
-keep,allowoptimization class app.smallthings.email.legacy.preferences.BackupEdits {
    long visit(int,java.lang.String,java.lang.String,int);
}
-keep,allowoptimization class app.smallthings.email.legacy.activity.ManageIdentities { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.activity.setup.CompositionEditorPolicy { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.ui.settings.general.SettingsSearchNative { native <methods>; }
-keep enum app.smallthings.email.core.android.account.MessageFormat { *; }
-keep enum app.smallthings.email.core.android.account.ShowPictures { *; }

-keep,allowoptimization class org.smallthingz.ui.SettingsActionRow { native <methods>; long measureSlot(int,int,int); }

-keep,allowoptimization class org.smallthingz.ui.NativeSemanticPalette { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.ToolbarIconAction { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.CircularProgressView { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.MaterialButtonNative { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.SettingsIntegerSlider { native <methods>; }

-keep,allowoptimization class app.smallthings.email.legacy.autocrypt.AutocryptGrammar { native <methods>; }
-keep,includedescriptorclasses,allowoptimization class app.smallthings.email.legacy.mail.internet.MimeParameterDecoder {
    native <methods>;
    static boolean supportsCharset(java.lang.String);
    static void fail(java.lang.String, int);
    static *** partContentType(...);
    static *** partMime(...);
    static *** partExtension(...);
    static *** partMatches(...);
    static *** partHasCid(...);
    static *** makeBasic(...);
    static *** makeView(...);
}
-keepnames class app.smallthings.email.legacy.mail.internet.MimeValue
-keepclassmembers class app.smallthings.email.legacy.mail.internet.MimeParameterDecoder {
    static java.lang.String decodeRun(java.lang.String, byte[]);
    static java.lang.String decodeWord(java.lang.String);
    static java.lang.String lowercase(java.lang.String);
    static app.smallthings.email.legacy.mail.internet.MimeValue project(java.lang.String, java.lang.String[], int, int);
}
-keep,allowoptimization class app.smallthings.email.legacy.mail.internet.FlowedMessageUtils { native <methods>; }
-keep class app.smallthings.email.legacy.mail.internet.MimeMultipart {
    native <methods>;
    private static void frame(java.io.OutputStream,java.util.Iterator,byte[],int,int,boolean);
}
-keep,allowoptimization class app.smallthings.email.legacy.mail.internet.MimeMessage { native <methods>; }
-keep class app.smallthings.email.legacy.mail.message.MessageHeaderParser {
    native <methods>;
    private void emitStored(app.smallthings.email.legacy.mail.message.MessageHeaderCollector,java.lang.String,byte[],int,int);
    private java.lang.String decodeStoredValue(byte[],int,int);
    private void emitStoredValue(app.smallthings.email.legacy.mail.message.MessageHeaderCollector,java.lang.String,byte[],int,int);
    private java.lang.String decodeStored(byte[],int,int);
}
-keepnames interface app.smallthings.email.legacy.mail.message.MessageHeaderCollector
-keep,allowoptimization class app.smallthings.email.feature.mcp.backend.MailTextPages { native <methods>; }
-keep,allowoptimization class app.smallthings.email.feature.mcp.backend.AttachmentSnapshotPolicy { native <methods>; }
-keep class app.smallthings.email.legacy.mail.internet.MimeMessage$WireBuilder {
    private java.io.InputStream openLeaf();
    private void leaf(java.lang.String,java.lang.String,java.io.InputStream);
    private void part(int,int,java.lang.String,java.lang.String,byte[],byte[]);
    private void header(java.lang.String,java.lang.String,byte[]);
}
-keep,allowoptimization class app.smallthings.email.legacy.message.IdentityHeaderBuilder { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.message.IdentityHeaderParser { native <methods>; }
-keep,allowoptimization interface app.smallthings.email.legacy.message.IdentityHeaderParser$DraftInput {
    java.lang.String readPart(int);
    long footer();
}
-keep,allowoptimization class app.smallthings.email.legacy.message.quote.ComposeQuote { native <methods>; }
-keep class app.smallthings.email.legacy.message.quote.InsertableHtmlContent { *; }
-keep enum app.smallthings.email.legacy.message.quote.InsertableHtmlContent$InsertionLocation { *; }
-keep,allowoptimization class app.smallthings.email.backend.ComposerNavigation { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.message.extractors.PreviewTextBackend { native <methods>; }
-keep,allowoptimization class app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormNative { native <methods>; }
-keep,allowoptimization enum app.smallthings.email.compat.feature.onboarding.Onboarding { native <methods>; }
-keep,allowoptimization class app.smallthings.email.compat.feature.account.setup.domain.AccountSetupPolicy { native <methods>; }
-keep,allowoptimization class app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersPolicy { native <methods>; }
-keep,allowoptimization class app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AutoDiscoveryPolicy { native <methods>; }
-keep,allowoptimization class app.smallthings.email.compat.autodiscovery.autoconfig.RealAutoconfigParser { native <methods>; }
-keep,allowoptimization class app.smallthings.email.backend.LaunchBackend { native <methods>; }
-keep,allowoptimization class app.smallthings.email.backend.ThreadHeaderBackend { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.mailstore.LockableDatabase { native <methods>; }
-keep,allowoptimization class app.smallthings.email.core.architecture.model.LegacyRowIdCodec { native <methods>; }
-keep,allowoptimization class app.smallthings.email.feature.search.sql.LocalQuery { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.mailstore.MessageListCache { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.notification.NotificationDataStore { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.notification.NotificationIds { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.notification.AndroidNotificationActions { native <methods>; }
-keep enum app.smallthings.email.feature.search.sql.FolderSql { *; }
-keep enum app.smallthings.email.compat.legacy.mailstore.FolderSetting { *; }
-keep enum app.smallthings.email.core.common.mail.LocalDownloadFlags { *; }
-keep,allowoptimization class app.smallthings.email.backend.MimeCatalogBackend { native <methods>; }
-keep,allowoptimization class app.smallthings.email.backend.StorageBackend { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.preferences.LegacyMailStoragePersister { native <methods>; }
-keep,allowoptimization class app.smallthings.email.backend.MailBackend { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.mail.store.pop3.Pop3Wire { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.mail.store.pop3.Pop3Folder { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.mail.store.pop3.Pop3Capabilities { native <methods>; }
-keep,allowoptimization class app.smallthings.email.backend.SmtpStatusBackend { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.controller.MessagingController { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.ui.messagelist.InboxSelection { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.ui.messagelist.InboxRefiling { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.ui.messagelist.InboxLoading { native <methods>; }
-keep,allowoptimization class app.smallthings.email.compat.feature.widget.message.list.MessageListLoader { native <methods>; }
-keep,allowoptimization class app.smallthings.email.compat.feature.widget.unread.UnreadWidgetConfigurationFragment { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.ui.settings.notificationactions.NotificationOrderNative { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.view.RecipientSelectView { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.ui.messagelist.MessageListLayoutManager { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.ui.messagelist.InboxSort { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.ui.messagelist.InboxRowIndex { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.ui.messageview.MessageReaderMailbox { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.ui.messageview.ReaderPagerWire { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.helper.Utility { native <methods>; }
-keep,allowoptimization class app.smallthings.email.backend.ComposerFields { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.activity.compose.RecipientLoader { native <methods>; }
-keep,includedescriptorclasses,allowoptimization class app.smallthings.email.legacy.helper.ReplyToParser { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.helper.ReplyToParser$Rows { private java.lang.String key(int,int,boolean); private void add(int,int,boolean); }
-keep,allowoptimization class app.smallthings.email.legacy.activity.compose.AttachmentPresenter { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.helper.MailTo { native <methods>; }
# SwipePolicy decodes each persisted enum name exactly once at startup.
-keep,allowoptimization class app.smallthings.email.legacy.ui.messagelist.InboxSwipeHost { native <methods>; }
-keep enum app.smallthings.email.core.common.action.SwipeAction { *; }
-keep,allowoptimization class app.smallthings.email.legacy.mail.filter.Base64 { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.mail.filter.SignSafeOutputStream { native <methods>; }
-keep,includedescriptorclasses,allowoptimization class app.smallthings.email.legacy.mail.internet.CharsetSupport {
    native <methods>;
    private static java.lang.String firstAuthor(app.smallthings.email.legacy.mail.Message);
    private static java.lang.String firstMailer(app.smallthings.email.legacy.mail.Message);
    private static boolean supports(java.lang.String,boolean);
    private static boolean numberedIso(java.lang.String);
    private static void fallback(java.lang.String,java.lang.String);
    private static java.io.InputStream isoStream(java.io.InputStream,byte[]);
    private static java.lang.String read(java.io.InputStream,byte[],java.lang.String);
}
-keep,allowoptimization class app.smallthings.email.legacy.mail.internet.MessageExtractor { native <methods>; }
-keep,includedescriptorclasses,allowoptimization class app.smallthings.email.legacy.mail.internet.DecoderUtil { native <methods>; private static java.lang.String fixCharset(java.lang.String,app.smallthings.email.legacy.mail.Message); private static java.lang.String platformText(java.lang.String,byte[]); }
-keep,allowoptimization class app.smallthings.email.legacy.mail.internet.MimeHeaderChecker { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.mail.internet.MimeHeaderEncoder { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.mail.internet.MimeParameterEncoder { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.view.AuthoredNewsletterTheme { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.view.ExtendedProjection { native <methods>; private boolean visit(java.lang.String,int); }
-keep,allowoptimization class app.smallthings.email.legacy.view.ReaderRaster { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.view.ReadableMessage { native <methods>; private void publish(java.lang.String,int,int); }
-keep,allowoptimization class app.smallthings.email.compat.html.cleaner.HtmlSanitizer { native <methods>; }
-keep,allowoptimization class app.smallthings.email.compat.html.cleaner.ReaderKeys { native <methods>; }
-keep,allowoptimization class app.smallthings.email.compat.html.cleaner.ProjectionRecord { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.mailstore.MessageViewInfoExtractor { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.message.html.HtmlConverter { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.message.html.UriMatcher { native <methods>; }
-keep,allowoptimization class app.smallthings.email.backend.FolderRoleBackend { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.backend.api.FolderDownloadPlan { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.view.ReaderSecurity { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.ui.message.ReaderLoad { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.ui.messageview.ReaderPresentation { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.mail.internet.TextBody { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.message.TextBodyBuilder { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.mailstore.ComposerJournalBackend { native <methods>; }
-keep,includedescriptorclasses,allowoptimization class app.smallthings.email.core.common.mail.MailboxNative { native <methods>; static *** parsed(...); static *** encoding(...); static void fail(java.lang.String,int,int); }
-keep,allowoptimization class app.smallthings.email.feature.mail.message.reader.ui.NativeMessageCapability { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.activity.IdentityEditorPolicy { native <methods>; }
-keep,allowoptimization class app.smallthings.email.core.common.action.SwipePolicy { native <methods>; }
