package app.smallthings.email.compat.feature.migration.qrcode

import app.smallthings.email.compat.feature.migration.qrcode.domain.QrCodeDomainContract.UseCase
import app.smallthings.email.compat.feature.migration.qrcode.domain.usecase.QrCodePayloadReader
import app.smallthings.email.compat.feature.migration.qrcode.domain.usecase.QrCodeSettingsWriter
import app.smallthings.email.compat.feature.migration.qrcode.payload.QrCodePayloadAdapter
import app.smallthings.email.compat.feature.migration.qrcode.payload.QrCodePayloadMapper
import app.smallthings.email.compat.feature.migration.qrcode.payload.QrCodePayloadParser
import app.smallthings.email.compat.feature.migration.qrcode.payload.QrCodePayloadValidator
import app.smallthings.email.compat.feature.migration.qrcode.settings.DefaultUuidGenerator
import app.smallthings.email.compat.feature.migration.qrcode.settings.UuidGenerator
import app.smallthings.email.compat.feature.migration.qrcode.settings.XmlSettingWriter
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerViewModel
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val qrCodeModule = module {
    viewModel {
        QrCodeScannerViewModel(
            qrCodePayloadReader = get(),
            qrCodeSettingsWriter = get(),
        )
    }

    factory { QrCodePayloadAdapter() }
    factory { QrCodePayloadParser(qrCodePayloadAdapter = get()) }
    factory { QrCodePayloadValidator() }
    factory {
        QrCodePayloadMapper(
            qrCodePayloadValidator = get(),
            deletePolicyProvider = get(),
        )
    }

    factory<UseCase.QrCodePayloadReader> {
        QrCodePayloadReader(
            parser = get(),
            mapper = get(),
        )
    }

    factory<UseCase.QrCodeSettingsWriter> {
        QrCodeSettingsWriter(
            context = get(),
            xmlSettingWriter = get(),
        )
    }

    factory<UuidGenerator> { DefaultUuidGenerator() }
    factory {
        XmlSettingWriter(
            uuidGenerator = get(),
            featureFlagProvider = get(),
        )
    }
}
