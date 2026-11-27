# ComposerLocalHandoffBehaviorTest verifies the failed-source admission before sending.
# The instrumentation reads this field reflectively by its original name.
-keepclassmembers class app.smallthings.email.legacy.activity.MessageCompose {
    private boolean sourceFailed;
}

# App and UI library calls made from the instrumentation APK.
# Fixture-owned account cleanup and reader attachment recovery entry points.
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.app.common.feature.account.AccountRemover {
    public final void removeAccount(app.smallthings.email.feature.account.AccountId);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.legacy.mailstore.AttachmentResolver {
    public static app.smallthings.email.legacy.mailstore.AttachmentResolver createFromPart(app.smallthings.email.legacy.mail.Part);
}

-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget$AccountReadingMailSettings {
    <init>(app.smallthings.email.feature.account.AccountId);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget$AccountSearchSettings {
    <init>(app.smallthings.email.feature.account.AccountId);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget$AccountSettings {
    <init>(app.smallthings.email.feature.account.AccountId);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget$AccountSyncAndNotifications {
    <init>(app.smallthings.email.feature.account.AccountId);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.compat.feature.settings.import.ui.PasswordPromptDialogFragment {}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.core.ui.navigation.NativeNavigationHost {
    <init>(android.content.Context,app.smallthings.email.core.ui.navigation.NativeRouteRegistry,androidx.lifecycle.LifecycleOwner,java.lang.String,kotlin.jvm.functions.Function0,android.os.Bundle,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep,allowoptimization class smallthingz.ui.R$string {
    public static int native_theme_title;
    public static int native_theme_system;
    public static int native_theme_light;
    public static int native_theme_dark;
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.legacy.ui.settings.general.ReverbPreferencesKt {
    public static void bindReverbDropdownOwner(androidx.preference.PreferenceViewHolder,app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner {
    <init>(android.view.View,kotlin.jvm.functions.Function0,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences {
    app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences copy$default(app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences,app.smallthings.email.core.preference.display.visualSettings.message.list.UiDensity,boolean,boolean,boolean,boolean,boolean,int,app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListDateTimeFormat,kotlinx.collections.immutable.ImmutableSet,boolean,app.smallthings.email.feature.mail.message.list.preferences.MessageListTypography,int,java.lang.Object);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.feature.mail.message.list.ui.component.organism.NativeMessageItemView {
    <init>(android.content.Context,app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi,app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences,app.smallthings.email.feature.mail.message.list.ui.component.config.MessageItemAccountIndicator,kotlin.jvm.functions.Function0,kotlin.jvm.functions.Function0,kotlin.jvm.functions.Function0,kotlin.jvm.functions.Function1,java.lang.CharSequence,kotlin.jvm.functions.Function1,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.feature.mail.message.list.ui.component.organism.NewMessageItemKt {
    android.view.View NewMessageItem$default(android.content.Context,app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi,app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences,app.smallthings.email.feature.mail.message.list.ui.component.config.MessageItemAccountIndicator,kotlin.jvm.functions.Function0,kotlin.jvm.functions.Function0,kotlin.jvm.functions.Function0,kotlin.jvm.functions.Function1,java.lang.CharSequence,int,java.lang.Object);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.feature.mail.message.list.ui.component.organism.ReadMessageItemKt {
    android.view.View ReadMessageItem$default(android.content.Context,app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi,app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences,app.smallthings.email.feature.mail.message.list.ui.component.config.MessageItemAccountIndicator,kotlin.jvm.functions.Function0,kotlin.jvm.functions.Function0,kotlin.jvm.functions.Function0,kotlin.jvm.functions.Function1,java.lang.CharSequence,int,java.lang.Object);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.feature.mail.message.list.ui.component.organism.UnreadMessageItemKt {
    android.view.View UnreadMessageItem$default(android.content.Context,app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi,app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences,app.smallthings.email.feature.mail.message.list.ui.component.config.MessageItemAccountIndicator,kotlin.jvm.functions.Function0,kotlin.jvm.functions.Function0,kotlin.jvm.functions.Function0,kotlin.jvm.functions.Function1,java.lang.CharSequence,int,java.lang.Object);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.feature.mail.message.list.ui.state.Account {
    int getColor();
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.feature.mail.message.list.ui.state.Avatar$Monogram {
    <init>(java.lang.String);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.feature.mail.message.list.ui.state.ComposedAddressStyle {
    app.smallthings.email.feature.mail.message.list.ui.state.ComposedAddressStyle$Companion Companion;
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.feature.mail.message.list.ui.state.ComposedAddressStyle$Companion {
    kotlinx.collections.immutable.PersistentList getAllBold();
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi {
    <init>(app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi$State,java.lang.String,java.lang.String,app.smallthings.email.feature.mail.message.list.ui.state.Account,app.smallthings.email.feature.mail.message.list.ui.state.ComposedAddressUi,java.lang.String,java.lang.String,java.lang.String,boolean,boolean,boolean,boolean,boolean,boolean,int,boolean,int,kotlin.jvm.internal.DefaultConstructorMarker);
    app.smallthings.email.feature.mail.message.list.ui.state.Account getAccount();
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.feature.mail.message.reader.api.ui.attachment.AttachmentUiItem$File {
    <init>(java.lang.String,java.lang.String,java.lang.String,long,java.lang.String,java.lang.Object,boolean,boolean,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.feature.notification.api.ui.action.NotificationAction$ViewSupportArticle {
    <init>(java.lang.String);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.legacy.mail.internet.MimeMessage {
    void setSentDate(java.util.Date,boolean);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.legacy.mailstore.LocalFolder {
    boolean isInTopGroup();
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.legacy.mailstore.MessageViewInfoExtractor {
    app.smallthings.email.legacy.mailstore.MessageViewInfo extractMessageForView(app.smallthings.email.legacy.mail.Message,app.smallthings.email.legacy.mailstore.MessageCryptoAnnotations,boolean);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.legacy.mailstore.SpecialLocalFoldersCreator {
    java.lang.Object createSpecialLocalFolders(app.smallthings.email.feature.account.AccountId,kotlin.coroutines.Continuation);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.legacy.ui.R$string {
    int folder_settings_clear_local_folder_action;
    int folder_settings_in_top_group_label;
    int manage_identities_move_top_action;
    int recipient_from;
    int sort_by;
    int sort_by_sender;
    int sort_by_subject;
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.legacy.ui.choosefolder.ChooseFolderActivity$Companion {
    android.content.Intent buildLaunchIntent$default(app.smallthings.email.legacy.ui.choosefolder.ChooseFolderActivity$Companion,android.content.Context,app.smallthings.email.legacy.ui.choosefolder.ChooseFolderActivity$Action,app.smallthings.email.feature.account.AccountId,java.lang.Long,java.lang.Long,app.smallthings.email.compat.legacy.message.controller.MessageReference,int,java.lang.Object);
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.legacy.ui.messagelist.MessageListAdapter {
    app.smallthings.email.compat.legacy.message.controller.MessageReference getActiveMessage();
    java.util.List getViewItems();
}
# Compact timeout diagnostics read the existing list snapshot from the separate fixture APK.
-keep,allowoptimization,includedescriptorclasses interface app.smallthings.email.legacy.ui.messagelist.MessageListFragmentBridgeContract {
    app.smallthings.email.legacy.ui.messagelist.MessageListViewModel getLegacyViewModel();
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.legacy.ui.messagelist.MessageListViewModel {
    androidx.lifecycle.LiveData getMessageListLiveData();
}
-keep,allowoptimization class app.smallthings.email.legacy.ui.messagelist.MessageListInfo {
    java.util.List getMessageListItems();
    boolean getShowingThreadedList();
}
-keep,allowoptimization class app.smallthings.email.legacy.ui.messagelist.MessageListItem {
    java.lang.String getMessageUid();
    int getThreadCount();
}
-keep,allowoptimization,includedescriptorclasses class app.smallthings.email.legacy.ui.messagelist.MessageListFragmentBridgeContract$Factory {
    app.smallthings.email.legacy.ui.messagelist.MessageListFragmentBridgeContract newInstance$default(app.smallthings.email.legacy.ui.messagelist.MessageListFragmentBridgeContract$Factory,app.smallthings.email.feature.search.legacy.LocalMessageSearch,boolean,boolean,boolean,int,java.lang.Object);
}
-keepclassmembers,allowoptimization class smallthingz.ui.components.NativeActionSheet {
    public android.view.View getContentView();
}
-keep,allowoptimization,includedescriptorclasses class smallthingz.ui.text.Paragraph {
    boolean isLineEllipsized(int);
}

# Shared AndroidX and dependency calls made from the instrumentation APK.
-keep,allowoptimization,includedescriptorclasses class androidx.concurrent.futures.SuspendToFutureAdapter {
    androidx.concurrent.futures.SuspendToFutureAdapter INSTANCE;
    com.google.common.util.concurrent.ListenableFuture launchFuture$default(androidx.concurrent.futures.SuspendToFutureAdapter,kotlin.coroutines.CoroutineContext,boolean,kotlin.jvm.functions.Function2,int,java.lang.Object);
}
-keep,allowoptimization,includedescriptorclasses class androidx.core.view.WindowInsetsCompat {
    boolean isVisible(int);
}
-keep,allowoptimization,includedescriptorclasses class androidx.fragment.app.DialogFragment {
    void dismissNow();
}
-keep,allowoptimization,includedescriptorclasses class androidx.preference.PreferenceGroup$PreferencePositionCallback {
    int getPreferenceAdapterPosition(java.lang.String);
}
-keep,allowoptimization,includedescriptorclasses class androidx.preference.PreferenceViewHolder {
    androidx.preference.PreferenceViewHolder createInstanceForTests(android.view.View);
}
-keep,allowoptimization,includedescriptorclasses class androidx.recyclerview.widget.LinearLayoutManager {
    boolean getReverseLayout();
    boolean getStackFromEnd();
}
-keep,allowoptimization,includedescriptorclasses class androidx.recyclerview.widget.RecyclerView {
    boolean isAnimating();
}
-keep,allowoptimization,includedescriptorclasses class androidx.tracing.Trace {
    void forceEnableAppTracing();
}
-keep,allowoptimization,includedescriptorclasses class kotlinx.coroutines.CancellableContinuation {
    void resume(java.lang.Object,kotlin.jvm.functions.Function1);
}
-keep,allowoptimization,includedescriptorclasses class org.koin.core.registry.InstanceRegistry {
    org.koin.core.Koin get_koin();
}

# Kotlin facade classes and the superclasses that declare their static methods.
-keep,allowoptimization,includedescriptorclasses class kotlin.ExceptionsKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.ExceptionsKt__ExceptionsKt {
    void addSuppressed(java.lang.Throwable,java.lang.Throwable);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.LazyKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.LazyKt__LazyJVMKt {
    kotlin.Lazy lazy(kotlin.jvm.functions.Function0);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.LazyKt__LazyKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.ArraysKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.ArraysKt___ArraysKt {
    boolean contains(java.lang.Object[],java.lang.Object);
    java.lang.Object single(java.lang.Object[]);
    java.lang.Object singleOrNull(java.lang.Object[]);
    java.lang.String joinToString$default(byte[],java.lang.CharSequence,java.lang.CharSequence,java.lang.CharSequence,int,java.lang.CharSequence,kotlin.jvm.functions.Function1,int,java.lang.Object);
    java.util.List filterNotNull(java.lang.Object[]);
    java.util.Set toSet(java.lang.Object[]);
    kotlin.ranges.IntRange getIndices(int[]);
    kotlin.sequences.Sequence asSequence(java.lang.Object[]);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.CollectionsKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.CollectionsKt__CollectionsJVMKt {
    java.util.List listOf(java.lang.Object);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.CollectionsKt__CollectionsKt {
    java.util.List emptyList();
    java.util.List listOf(java.lang.Object[]);
    java.util.List listOfNotNull(java.lang.Object[]);
    java.util.List mutableListOf(java.lang.Object[]);
    void throwCountOverflow();
    void throwIndexOverflow();
}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.CollectionsKt__IterablesKt {
    int collectionSizeOrDefault(java.lang.Iterable,int);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.CollectionsKt__IteratorsJVMKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.CollectionsKt__IteratorsKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.CollectionsKt__MutableCollectionsJVMKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.CollectionsKt__MutableCollectionsKt {
    boolean addAll(java.util.Collection,java.lang.Iterable);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.CollectionsKt__ReversedViewsKt {
    java.util.List asReversedMutable(java.util.List);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.CollectionsKt___CollectionsJvmKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.CollectionsKt___CollectionsKt {
    boolean contains(java.lang.Iterable,java.lang.Object);
    int sumOfInt(java.lang.Iterable);
    java.lang.Object first(java.util.List);
    java.lang.Object firstOrNull(java.util.List);
    java.lang.Object last(java.util.List);
    java.lang.Object single(java.util.List);
    java.lang.Object singleOrNull(java.util.List);
    java.lang.String joinToString$default(java.lang.Iterable,java.lang.CharSequence,java.lang.CharSequence,java.lang.CharSequence,int,java.lang.CharSequence,kotlin.jvm.functions.Function1,int,java.lang.Object);
    java.util.List distinct(java.lang.Iterable);
    java.util.List plus(java.util.Collection,java.lang.Iterable);
    java.util.List plus(java.util.Collection,java.lang.Object);
    java.util.List reversed(java.lang.Iterable);
    java.util.List sorted(java.lang.Iterable);
    java.util.List sortedWith(java.lang.Iterable,java.util.Comparator);
    java.util.List take(java.lang.Iterable,int);
    java.util.List toList(java.lang.Iterable);
    java.util.List zip(java.lang.Iterable,java.lang.Iterable);
    java.util.Set toSet(java.lang.Iterable);
    kotlin.sequences.Sequence asSequence(java.lang.Iterable);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.GroupingKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.GroupingKt__GroupingJVMKt {
    java.util.Map eachCount(kotlin.collections.Grouping);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.GroupingKt__GroupingKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.SetsKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.SetsKt__SetsJVMKt {
    java.util.Set build(java.util.Set);
    java.util.Set createSetBuilder();
    java.util.Set setOf(java.lang.Object);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.SetsKt__SetsKt {
    java.util.LinkedHashSet linkedSetOf(java.lang.Object[]);
    java.util.Set emptySet();
    java.util.Set setOf(java.lang.Object[]);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.collections.SetsKt___SetsKt {
    java.util.Set plus(java.util.Set,java.lang.Iterable);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.comparisons.ComparisonsKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.comparisons.ComparisonsKt__ComparisonsKt {
    int compareValues(java.lang.Comparable,java.lang.Comparable);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.comparisons.ComparisonsKt___ComparisonsJvmKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.comparisons.ComparisonsKt___ComparisonsKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.coroutines.intrinsics.IntrinsicsKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.coroutines.intrinsics.IntrinsicsKt__IntrinsicsJvmKt {
    kotlin.coroutines.Continuation intercepted(kotlin.coroutines.Continuation);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.coroutines.intrinsics.IntrinsicsKt__IntrinsicsKt {
    java.lang.Object getCOROUTINE_SUSPENDED();
}
-keep,allowoptimization,includedescriptorclasses class kotlin.io.FilesKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.io.FilesKt__FileReadWriteKt {
    byte[] readBytes(java.io.File);
    java.lang.String readText$default(java.io.File,java.nio.charset.Charset,int,java.lang.Object);
    void writeText$default(java.io.File,java.lang.String,java.nio.charset.Charset,int,java.lang.Object);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.io.FilesKt__FileTreeWalkKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.io.FilesKt__UtilsKt {
    java.lang.String getNameWithoutExtension(java.io.File);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.jvm.internal.Intrinsics {
    void reifiedOperationMarker(int,java.lang.String);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.math.MathKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.math.MathKt__MathJVMKt {
    int roundToInt(float);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.ranges.RangesKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.ranges.RangesKt___RangesKt {
    float coerceAtMost(float,float);
    int coerceAtLeast(int,int);
    kotlin.ranges.IntProgression step(kotlin.ranges.IntProgression,int);
    kotlin.ranges.IntRange until(int,int);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.sequences.SequencesKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.sequences.SequencesKt__SequenceBuilderKt {
    kotlin.sequences.Sequence sequence(kotlin.jvm.functions.Function2);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.sequences.SequencesKt__SequencesJVMKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.sequences.SequencesKt__SequencesKt {
    kotlin.sequences.Sequence generateSequence(java.lang.Object,kotlin.jvm.functions.Function1);
    kotlin.sequences.Sequence sequenceOf(java.lang.Object);
    kotlin.sequences.Sequence sequenceOf(java.lang.Object[]);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.sequences.SequencesKt___SequencesJvmKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.sequences.SequencesKt___SequencesKt {
    boolean none(kotlin.sequences.Sequence);
    java.lang.Object first(kotlin.sequences.Sequence);
    java.lang.Object firstOrNull(kotlin.sequences.Sequence);
    java.lang.Object single(kotlin.sequences.Sequence);
    java.lang.Object singleOrNull(kotlin.sequences.Sequence);
    java.util.List toList(kotlin.sequences.Sequence);
    java.util.Set toSet(kotlin.sequences.Sequence);
    kotlin.sequences.Sequence filter(kotlin.sequences.Sequence,kotlin.jvm.functions.Function1);
    kotlin.sequences.Sequence flatMap(kotlin.sequences.Sequence,kotlin.jvm.functions.Function1);
    kotlin.sequences.Sequence map(kotlin.sequences.Sequence,kotlin.jvm.functions.Function1);
    kotlin.sequences.Sequence mapNotNull(kotlin.sequences.Sequence,kotlin.jvm.functions.Function1);
    kotlin.sequences.Sequence plus(kotlin.sequences.Sequence,kotlin.sequences.Sequence);
    kotlin.sequences.Sequence takeWhile(kotlin.sequences.Sequence,kotlin.jvm.functions.Function1);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.text.StringsKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.text.StringsKt__StringNumberConversionsKt {
    java.lang.Integer toIntOrNull(java.lang.String);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.text.StringsKt__StringsJVMKt {
    boolean endsWith$default(java.lang.String,java.lang.String,boolean,int,java.lang.Object);
    boolean startsWith$default(java.lang.String,java.lang.String,boolean,int,java.lang.Object);
    boolean startsWith(java.lang.String,java.lang.String,boolean);
    byte[] encodeToByteArray(java.lang.String);
    java.lang.String repeat(java.lang.CharSequence,int);
    java.lang.String replace$default(java.lang.String,char,char,boolean,int,java.lang.Object);
    java.lang.String replace$default(java.lang.String,java.lang.String,java.lang.String,boolean,int,java.lang.Object);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.text.StringsKt__StringsKt {
    boolean contains$default(java.lang.CharSequence,java.lang.CharSequence,boolean,int,java.lang.Object);
    boolean contains(java.lang.CharSequence,java.lang.CharSequence,boolean);
    boolean isBlank(java.lang.CharSequence);
    java.lang.CharSequence trim(java.lang.CharSequence);
    java.lang.CharSequence trimEnd(java.lang.CharSequence);
    java.lang.String padStart(java.lang.String,int,char);
    java.util.List lines(java.lang.CharSequence);
    kotlin.sequences.Sequence lineSequence(java.lang.CharSequence);
}
-keep,allowoptimization,includedescriptorclasses class kotlin.text.StringsKt___StringsJvmKt {}
-keep,allowoptimization,includedescriptorclasses class kotlin.text.StringsKt___StringsKt {}

-keep,allowoptimization class app.smallthings.email.legacy.ui.messageview.ReaderRouteQaProbe {
    public static void observe(kotlin.jvm.functions.Function5);
    public static void select(java.lang.Object);
}
