package app.smallthings.email.android

import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.util.DisplayMetrics
import androidx.lifecycle.LifecycleOwner
import androidx.work.WorkerParameters
import app.smallthings.email.compat.core.ui.nativeui.common.window.FoldableStateObserver
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.feature.notification.impl.intent.action.UpdateServerSettingsNotificationActionIntentCreator
import app.smallthings.email.legacy.job.MailSyncWorker
import app.smallthings.email.legacy.job.SyncDebugWorker
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.message.html.DisplayHtml
import app.smallthings.email.legacy.message.html.DisplayHtmlFactory
import app.smallthings.email.legacy.ui.helper.DisplayHtmlUiFactory
import app.smallthings.email.legacy.view.LegacyMailWebViewClient
import app.smallthings.email.legacy.view.MessageWebView
import kotlin.test.Test
import net.openid.appauth.AppAuthConfiguration
import app.smallthings.email.app.common.feature.account.AccountRemoverWorker
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.core.configstore.ConfigId
import app.smallthings.email.core.logging.internal.SyncDebugCapture
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract
import app.smallthings.email.legacy.view.ReaderImageStore
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.test.verify.definition
import org.koin.test.verify.injectedParameters
import org.koin.test.verify.verify
import org.openintents.openpgp.OpenPgpApiManager

class DependencyInjectionTest {

    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun testDependencyTree() {
        appModule.verify(
            extraTypes = listOf(
                AccountId::class,
                AppAuthConfiguration::class,
                Application::class,
                AssetManager::class,
                Configuration::class,
                Context::class,
                DisplayMetrics::class,
                InteractionMode::class,
                NotificationManager::class,
                Resources::class,
                ConfigId::class,
            ),
            injections = injectedParameters(
                // App composition supplies both settings intent builders directly.
                definition<UpdateServerSettingsNotificationActionIntentCreator>(Function1::class),
                // The logging module supplies a deferred lookup of the existing named file sink.
                definition<SyncDebugCapture>(Function0::class),
                definition<ReaderImageStore>(Function0::class),
                definition<AccountRemoverWorker>(WorkerParameters::class),
                definition<DisplayHtml>(
                    HtmlSettings::class,
                    CssClassNameProvider::class,
                    List::class,
                ),
                definition<DisplayHtmlFactory>(List::class),
                definition<DisplayHtmlUiFactory>(List::class),
                definition<FoldableStateObserver>(Activity::class),
                definition<LegacyMailWebViewClient>(AttachmentResolver::class, MessageWebView.OnPageFinishedListener::class),
                definition<MailSyncWorker>(WorkerParameters::class),
                definition<SyncDebugWorker>(WorkerParameters::class),
                definition<OpenPgpApiManager>(LifecycleOwner::class),
                definition<SetupArchiveFolderDialogContract.ViewModel>(SetupArchiveFolderDialogContract.State::class),
                definition<MessageReaderViewContract.ViewModel<Part>>(MessageReaderViewContract.State::class),
            ),
        )
    }
}
