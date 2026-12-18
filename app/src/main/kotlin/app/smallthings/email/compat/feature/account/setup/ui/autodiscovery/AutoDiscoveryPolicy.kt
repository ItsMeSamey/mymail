package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.ConfigStep
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.State

internal object AutoDiscoveryPolicy {
    private external fun loadV1(): IntArray
    private val rows = run {
        MailNativeLibrary.load()
        loadV1().also { check(it.size == 258) }
    }

    fun plan(state: State): Plan {
        val trust = state.autoDiscoverySettings?.isTrusted
        val flags = state.configStep.ordinal or
            (if (state.error != null) 4 else 0) or (if (state.isLoading) 8 else 0) or
            (if (trust != null) 16 else 0) or (if (trust == false) 32 else 0) or
            (if (state.configurationApproved.value == true) 64 else 0) or
            (if (state.isNextButtonVisible) 128 else 0)
        return Plan(rows[flags])
    }

    fun result(oauthFirst: Boolean) = Result(rows[if (oauthFirst) 257 else 256])

    @JvmInline
    value class Plan(private val wire: Int) {
        val showEmail get() = wire and 1 != 0
        val showError get() = wire and 2 != 0
        val showLoading get() = wire and 4 != 0
        val showPassword get() = wire and 8 != 0
        val showSummary get() = wire and 16 != 0
        val hasSettings get() = wire and 32 != 0
        val showUntrusted get() = wire and 64 != 0
        val showApproval get() = wire and 128 != 0
        val showOAuth get() = wire and 256 != 0
        val enableOAuth get() = wire and 512 != 0
        val showNext get() = wire and 1024 != 0
        val next get() = Next.entries[(wire ushr 11) and 3]
        val back get() = Back.entries[(wire ushr 13) and 3]
        val untrustedOAuth get() = wire and (1 shl 15) != 0
        val oauthStep get() = wire and (1 shl 16) != 0
        val acceptOAuthSuccess get() = wire and (1 shl 17) != 0
    }

    @JvmInline
    value class Result(private val wire: Int) {
        val step get() = ConfigStep.entries[wire and 3]
        val showNext get() = wire and 4 != 0
        val initializeOAuth get() = wire and 8 != 0
    }

    enum class Next { NONE, EMAIL, PASSWORD, MANUAL }
    enum class Back { NONE, EXIT, RESET_BUSY, RESET_FORM }
}
