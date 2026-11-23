package app.smallthings.email.legacy.mail.transport.smtp

import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.legacy.mail.CertificateValidationException
import app.smallthings.email.legacy.mail.ClientCertificateError.CertificateExpired
import app.smallthings.email.legacy.mail.ClientCertificateError.RetrievalFailure
import app.smallthings.email.legacy.mail.ClientCertificateException
import app.smallthings.email.legacy.mail.MissingCapabilityException
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage
import app.smallthings.email.legacy.mail.oauth.OAuth2TokenProvider
import app.smallthings.email.legacy.mail.oauth.OAuth2TokenProviderFactory
import app.smallthings.email.legacy.mail.server.ServerSettingsValidationResult
import app.smallthings.email.legacy.mail.server.ServerSettingsValidationResult.ClientCertificateError
import app.smallthings.email.legacy.mail.server.ServerSettingsValidator
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import java.io.IOException
import app.smallthings.email.core.common.exception.MessagingException

class SmtpServerSettingsValidator(
    private val trustedSocketFactory: TrustedSocketFactory,
    private val oAuth2TokenProviderFactory: OAuth2TokenProviderFactory?,
) : ServerSettingsValidator {

    @Suppress("TooGenericExceptionCaught")
    override fun checkServerSettings(
        serverSettings: ServerSettings,
        authStateStorage: AuthStateStorage?,
    ): ServerSettingsValidationResult {
        val oAuth2TokenProvider = createOAuth2TokenProviderOrNull(authStateStorage)
        val smtpTransport = SmtpTransport(serverSettings, trustedSocketFactory, oAuth2TokenProvider)

        return try {
            smtpTransport.checkSettings()

            ServerSettingsValidationResult.Success
        } catch (e: AuthenticationFailedException) {
            ServerSettingsValidationResult.AuthenticationError(e.messageFromServer)
        } catch (e: CertificateValidationException) {
            ServerSettingsValidationResult.CertificateError(e.certificateChain)
        } catch (e: NegativeSmtpReplyException) {
            ServerSettingsValidationResult.ServerError(e.replyText)
        } catch (e: MissingCapabilityException) {
            ServerSettingsValidationResult.MissingServerCapabilityError(e.capabilityName)
        } catch (e: ClientCertificateException) {
            when (e.error) {
                RetrievalFailure -> ClientCertificateError.ClientCertificateRetrievalFailure
                CertificateExpired -> ClientCertificateError.ClientCertificateExpired
            }
        } catch (e: MessagingException) {
            val cause = e.cause
            if (cause is IOException) {
                ServerSettingsValidationResult.NetworkError(cause)
            } else {
                ServerSettingsValidationResult.UnknownError(e)
            }
        } catch (e: IOException) {
            ServerSettingsValidationResult.NetworkError(e)
        } catch (e: Exception) {
            ServerSettingsValidationResult.UnknownError(e)
        }
    }

    private fun createOAuth2TokenProviderOrNull(authStateStorage: AuthStateStorage?): OAuth2TokenProvider? {
        return authStateStorage?.let {
            oAuth2TokenProviderFactory?.create(it)
        }
    }
}
