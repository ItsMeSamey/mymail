package app.smallthings.email.legacy.mail.store.pop3

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.legacy.mail.CertificateValidationException
import app.smallthings.email.legacy.mail.ClientCertificateError.CertificateExpired
import app.smallthings.email.legacy.mail.ClientCertificateError.RetrievalFailure
import app.smallthings.email.legacy.mail.ClientCertificateException
import app.smallthings.email.legacy.mail.MissingCapabilityException
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage
import app.smallthings.email.legacy.mail.server.ServerSettingsValidationResult
import app.smallthings.email.legacy.mail.server.ServerSettingsValidationResult.ClientCertificateError
import app.smallthings.email.legacy.mail.server.ServerSettingsValidator
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import java.io.IOException

internal object Pop3Commands {
    const val STLS_COMMAND = "STLS"
    const val USER_COMMAND = "USER"
    const val PASS_COMMAND = "PASS"
    const val CAPA_COMMAND = "CAPA"
    const val AUTH_COMMAND = "AUTH"
    const val STAT_COMMAND = "STAT"
    const val LIST_COMMAND = "LIST"
    const val UIDL_COMMAND = "UIDL"
    const val QUIT_COMMAND = "QUIT"

    const val STLS_CAPABILITY = "STLS"
    const val UIDL_CAPABILITY = "UIDL"
    const val TOP_CAPABILITY = "TOP"
    const val SASL_CAPABILITY = "SASL"
    const val AUTH_PLAIN_CAPABILITY = "PLAIN"
    const val AUTH_CRAM_MD5_CAPABILITY = "CRAM-MD5"
    const val AUTH_EXTERNAL_CAPABILITY = "EXTERNAL"
}

class Pop3ServerSettingsValidator(
    private val trustedSocketFactory: TrustedSocketFactory,
) : ServerSettingsValidator {

    @Suppress("TooGenericExceptionCaught")
    override fun checkServerSettings(
        serverSettings: ServerSettings,
        authStateStorage: AuthStateStorage?,
    ): ServerSettingsValidationResult {
        val store = Pop3Store(serverSettings, trustedSocketFactory)

        return try {
            store.checkSettings()

            ServerSettingsValidationResult.Success
        } catch (e: AuthenticationFailedException) {
            ServerSettingsValidationResult.AuthenticationError(e.messageFromServer)
        } catch (e: CertificateValidationException) {
            ServerSettingsValidationResult.CertificateError(e.certificateChain)
        } catch (e: Pop3ErrorResponse) {
            ServerSettingsValidationResult.ServerError(e.responseText)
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
}
