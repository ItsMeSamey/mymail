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
@Suppress("MagicNumber", "ReturnCount")
object HostNameUtils {
    /** Checks the server-name grammar without formatting numeric addresses. */
    internal fun isValidHostNameOrIP(hostName: String): Boolean = ServerFormNative.acceptsHost(hostName)

    /** Returns a valid host name or the expanded form of an IPv6 address. */
    fun isLegalHostNameOrIP(hostName: String?): String? = hostName?.let {
        if (':' in it) isLegalIPv6Address(it) else isLegalHostName(it)
    }

    /**
     * Check if `hostName` is a valid IP address (IPv4 or IPv6).
     *
     * @return Unobscured canonicalized IPv4 or IPv6 address if it is valid, otherwise `null`.
     */
    fun isLegalIPAddress(hostName: String?): String? {
        return hostName?.let { isLegalIPv4Address(it) ?: isLegalIPv6Address(it) }
    }

    /**
     * Check if `hostName` is a valid IPv4 address.
     *
     * @return Unobscured canonicalized address if `hostName` is an IPv4 address. Returns `null` if it's not.
     */
    fun isLegalIPv4Address(hostName: String): String? {
        // Break the IP address down into individual components.
        val ipComponentStrings = hostName.split(".")
        if (ipComponentStrings.size != 4) {
            return null
        }

        val ipComponents = ipComponentStrings.map { toIPv4NumericComponent(it) }

        if (ipComponents.any { it == null }) {
            return null
        }

        // First component of zero is not valid.
        if (ipComponents.first() == 0) {
            return null
        }

        return hostName
    }

    /**
     * Converts an IPv4 address component to a number if it is valid. Returns `null` otherwise.
     */
    private fun toIPv4NumericComponent(value: String): Int? {
        return if (IPV4_COMPONENT_PATTERN.matches(value)) {
            value.toInt(radix = 10).takeIf { it in 0..255 }
        } else {
            null
        }
    }

    /**
     * Check if `hostName` is a valid IPv6 address.
     *
     * @returns Unobscured canonicalized address if `hostName` is an IPv6 address. Returns `null` if it's not.
     */
    fun isLegalIPv6Address(hostName: String): String? {
        if ((hostName.startsWith(":") && !hostName.startsWith("::")) ||
            (hostName.endsWith(":") && !hostName.endsWith("::"))
        ) {
            return null
        }

        // Break the IP address down into individual components.
        val ipComponentStrings = hostName.lowercase().split(":")

        // Make sure there are at least 3 components.
        if (ipComponentStrings.size < 3) {
            return null
        }

        // Take care if the last part is written in decimal using dots as separators.
        val lastPart = isLegalIPv4Address(ipComponentStrings.last())
        val ipComponentHexStrings = if (lastPart != null) {
            val lastPartComponents = lastPart.split(".").map { it.toInt(radix = 10) }
            // Convert it into standard IPv6 components.
            val part1 = ((lastPartComponents[0] shl 8) or lastPartComponents[1]).toString(radix = 16)
            val part2 = ((lastPartComponents[2] shl 8) or lastPartComponents[3]).toString(radix = 16)

            ipComponentStrings.subList(fromIndex = 0, toIndex = ipComponentStrings.lastIndex) + part1 + part2
        } else {
            ipComponentStrings
        }

        // Compression must replace at least one of the eight IPv6 groups.
        if ("::" in hostName && ipComponentHexStrings.count { it.isNotEmpty() } >= 8) {
            return null
        }

        // Make sure that there is only one empty component.
        var emptyIndex = -1
        for (index in 1 until ipComponentHexStrings.lastIndex) {
            if (ipComponentHexStrings[index] == "") {
                // If we already found an empty component return null.
                if (emptyIndex != -1) {
                    return null
                }

                emptyIndex = index
            }
        }

        // If we found an empty component, extend it.
        val fullIpComponentStrings = if (emptyIndex != -1) {
            buildList(capacity = 8) {
                for (i in 0 until emptyIndex) {
                    add(ipComponentHexStrings[i])
                }

                repeat(8 - ipComponentHexStrings.size + 1) {
                    add("0")
                }

                for (i in (emptyIndex + 1)..ipComponentHexStrings.lastIndex) {
                    add(ipComponentHexStrings[i])
                }
            }
        } else {
            ipComponentHexStrings
        }

        // Make sure there are 8 components.
        if (fullIpComponentStrings.size != 8) {
            return null
        }

        // Format all components to 4 character hex value.
        val ipComponents = fullIpComponentStrings.map { ipComponentString ->
            if (ipComponentString == "") {
                0
            } else if (IPV6_COMPONENT_PATTERN.matches(ipComponentString)) {
                ipComponentString.toInt(radix = 16)
            } else {
                return null
            }
        }

        // Treat 0000:0000:0000:0000:0000:0000:0000:0000 as an invalid IPv6 address.
        if (ipComponents.all { it == 0 }) {
            return null
        }

        // Pad the component with 0:s.
        val canonicalIpComponents = ipComponents.map { it.toString(radix = 16).padStart(4, '0') }

        // TODO: support Zone indices in Link-local addresses? Currently they are rejected.
        // http://en.wikipedia.org/wiki/IPv6_address#Link-local_addresses_and_zone_indices

        return canonicalIpComponents.joinToString(":")
    }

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

    private val IPV4_COMPONENT_PATTERN = "(0|([1-9][0-9]{0,2}))".toRegex()
    private val IPV6_COMPONENT_PATTERN = "[0-9a-f]{1,4}".toRegex()
}
