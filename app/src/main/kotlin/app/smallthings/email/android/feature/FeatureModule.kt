package app.smallthings.email.android.feature

import android.content.Context
import app.smallthings.email.compat.feature.migration.qrcode.qrCodeModule
import app.smallthings.email.compat.feature.migration.qrcode.settings.releaseQrCodeSettingsFile
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerActivityContract
import app.smallthings.email.compat.feature.settings.import.SettingsImportExternalContract.QrCodeScannerContractProvider
import app.smallthings.email.compat.feature.settings.import.SettingsImportExternalContract.QrCodeSettingsReleaser
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.app.common.feature.account.AccountRemovalGate
import app.smallthings.email.android.feature.mail.message.reader.api.css.DefaultCssClassNameProvider
import app.smallthings.email.feature.account.settings.featureAccountSettingsModule
import app.smallthings.email.feature.mail.message.list.internal.featureMessageListModule
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mcp.api.McpAccountRemoval
import app.smallthings.email.feature.mcp.featureMcpModule
import org.koin.dsl.module

internal val featureModule = module {
    includes(featureAccountSettingsModule)
    includes(featureMcpModule)
    includes(qrCodeModule)
    includes(featureMessageListModule)

    single<AccountRemovalGate> {
        val accountRemoval = get<McpAccountRemoval>()
        AccountRemovalGate(accountRemoval::remove)
    }

    single<QrCodeScannerContractProvider> {
        QrCodeScannerContractProvider { QrCodeScannerActivityContract() }
    }

    single<QrCodeSettingsReleaser> {
        val context = get<Context>()
        QrCodeSettingsReleaser { uri -> releaseQrCodeSettingsFile(context, uri) }
    }

    single<CssClassNameProvider> {
        DefaultCssClassNameProvider(
            featureFlagProvider = get(),
            defaultNamespaceClassName = BuildConfig.APPLICATION_ID.replace(oldValue = ".", newValue = "-"),
        )
    }
}
