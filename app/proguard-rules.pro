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

# Moshi's EnumJsonAdapter uses Class.getField() to map JSON strings to enum constants.
# R8's enum optimization rewrites switch statements to use ordinals, making enum fields
# appear unused, which causes R8 to strip them. This rule preserves all enum constants
# so Moshi can deserialize them at runtime (e.g. via PendingCommandSerializer).
-keep class app.smallthings.email.core.common.mail.Flag { *; }

# Moshi uses reflection to read field types. R8 can rewrite List/Map to ArrayList/HashMap,
# which breaks Moshi's collection interface requirement.
-keep class app.smallthings.email.legacy.controller.MessagingControllerCommands$* { *; }


# A queued command contains this nested Moshi object. Both JSON and Java saved
# state use its descriptive fields, including the scope version.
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

# Address already declares serialVersionUID = 1L. Preserve only the serialized
# shape and explicit UID; unrelated address parsing/formatting methods may optimize.
-keep class app.smallthings.email.legacy.mail.Address {
    private static final long serialVersionUID;
    private java.lang.String address;
    private java.lang.String personal;
}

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

-keep,allowoptimization class org.smallthingz.ui.SettingsActionRow { native <methods>; long measureSlot(int,int,int); }

-keep,allowoptimization class org.smallthingz.ui.NativeSemanticPalette { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.ToolbarIconAction { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.CircularProgressView { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.MaterialButtonNative { native <methods>; }
-keep,allowoptimization class org.smallthingz.ui.SettingsIntegerSlider { native <methods>; }

-keep,allowoptimization class app.smallthings.email.legacy.mail.internet.MimeParameterDecoder { native <methods>; static boolean supportsCharset(java.lang.String); static void fail(java.lang.String, int); }
-keep,allowoptimization class app.smallthings.email.legacy.mail.internet.FlowedMessageUtils { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.message.quote.ComposeQuote { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.message.extractors.PreviewTextBackend { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.message.html.EmailSectionExtractor { native <methods>; }
-keep,allowoptimization class app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormNative { native <methods>; }
-keep,allowoptimization class app.smallthings.email.compat.feature.account.setup.domain.AccountSetupPolicy { native <methods>; }
-keep,allowoptimization class app.smallthings.email.backend.ThreadHeaderBackend { native <methods>; }
-keep,allowoptimization class app.smallthings.email.backend.MimeCatalogBackend { native <methods>; }
-keep,allowoptimization class app.smallthings.email.backend.StorageBackend { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.ui.messagelist.InboxSelection { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.ui.messagelist.InboxSort { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.ui.messagelist.InboxRowIndex { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.mail.filter.Base64 { native <methods>; }
-keep,includedescriptorclasses,allowoptimization class app.smallthings.email.legacy.mail.internet.DecoderUtil { native <methods>; private static java.lang.String fixCharset(java.lang.String,app.smallthings.email.legacy.mail.Message); private static java.lang.String platformText(java.lang.String,byte[]); private static byte[] unusualQuotedWord(java.lang.String); }
-keep,allowoptimization class app.smallthings.email.legacy.mail.internet.MimeHeaderEncoder { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.mail.internet.MimeParameterEncoder { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.view.AuthoredTextContrast { native <methods>; }
-keep,allowoptimization class app.smallthings.email.backend.FolderRoleBackend { native <methods>; }
-keep,allowoptimization class app.smallthings.email.legacy.backend.api.FolderDownloadPlan { native <methods>; }
-keep,includedescriptorclasses,allowoptimization class app.smallthings.email.core.common.mail.MailboxNative { native <methods>; static *** parsed(...); static *** encoding(...); static void fail(java.lang.String,int,int); }
-keep,allowoptimization class app.smallthings.email.feature.mail.message.reader.ui.NativeMessageCapability { native <methods>; }
