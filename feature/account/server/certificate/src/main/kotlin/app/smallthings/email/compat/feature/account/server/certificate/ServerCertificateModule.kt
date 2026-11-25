package app.smallthings.email.compat.feature.account.server.certificate

import app.smallthings.email.compat.feature.account.server.certificate.data.InMemoryServerCertificateErrorRepository
import app.smallthings.email.compat.feature.account.server.certificate.domain.ServerCertificateDomainContract
import app.smallthings.email.compat.feature.account.server.certificate.domain.entity.ServerCertificateError
import app.smallthings.email.compat.feature.account.server.certificate.domain.usecase.AddServerCertificateException
import app.smallthings.email.compat.feature.account.server.certificate.domain.usecase.FormatServerCertificateError
import app.smallthings.email.compat.feature.account.server.certificate.ui.DefaultFingerprintFormatter
import app.smallthings.email.compat.feature.account.server.certificate.ui.DefaultServerNameFormatter
import app.smallthings.email.compat.feature.account.server.certificate.ui.FingerprintFormatter
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorViewModel
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerNameFormatter
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val featureAccountServerCertificateModule: Module = module {

    single<ServerCertificateDomainContract.ServerCertificateErrorRepository> {
        InMemoryServerCertificateErrorRepository()
    }

    factory<ServerCertificateDomainContract.UseCase.AddServerCertificateException> {
        AddServerCertificateException(
            localKeyStore = get(),
        )
    }

    factory<ServerCertificateDomainContract.UseCase.FormatServerCertificateError> {
        FormatServerCertificateError()
    }

    factory<ServerNameFormatter> { DefaultServerNameFormatter() }

    factory<FingerprintFormatter> { DefaultFingerprintFormatter() }

    viewModel { parameters ->
        ServerCertificateErrorViewModel(
            certificateErrorRepository = get(),
            addServerCertificateException = get(),
            formatServerCertificateError = get(),
            promptError = parameters.getOrNull<ServerCertificateError>(),
        )
    }
}
