package app.smallthings.email.core.common.net

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormNative

/**
 * Code to check the validity of host names and IP addresses.
 *
 * Based on
 * [mailnews/base/src/hostnameUtils.jsm](https://searchfox.org/comm-central/source/mailnews/base/src/hostnameUtils.jsm)
 *
 * Note: The naming of these functions is inconsistent with the rest of the Android project to match the original
 * source. Please use more appropriate names when refactoring this code.
 */
object HostNameUtils {
    /** Checks the server-name grammar without formatting numeric addresses. */
    internal fun isValidHostNameOrIP(hostName: String): Boolean = ServerFormNative.acceptsHost(hostName)

    /** Returns a valid host name or the expanded form of an IPv6 address. */
    fun isLegalHostNameOrIP(hostName: String?): String? = hostName?.let {
        if (':' in it) isLegalIPv6Address(it) else isLegalHostName(it)
    }

    // Literal classification is stricter than DNS-label validation: e.g. 0.1.2.3
    // is a legal hostname, but not a literal. Never resolve, trim or de-bracket it.
    fun isLegalIPAddress(hostName: String?): String? = hostName?.let { ServerFormNative.literalV1(it) }

    fun isLegalIPv4Address(hostName: String): String? =
        if (':' in hostName) null else ServerFormNative.literalV1(hostName)

    fun isLegalIPv6Address(hostName: String): String? =
        if (':' in hostName) ServerFormNative.literalV1(hostName) else null

    /**
     * Check if `hostName` is a valid hostname.
     *
     * @returns The host name if it is valid. Returns `null` if it's not.
     */
    fun isLegalHostName(hostName: String): String? =
        hostName.takeIf { ':' !in it && isValidHostNameOrIP(it) }

    /**
     * Clean up the hostname or IP. Usually used to sanitize a value input by the user.
     * It is usually applied before we know if the hostname is even valid.
     */
    fun cleanUpHostName(hostName: String): String {
        return hostName.trim()
    }
}
