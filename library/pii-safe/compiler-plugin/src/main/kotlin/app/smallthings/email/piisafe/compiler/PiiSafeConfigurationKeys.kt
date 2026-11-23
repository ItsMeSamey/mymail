package app.smallthings.email.piisafe.compiler

import app.smallthings.email.piisafe.annotation.options.PiiSafeCliOption
import org.jetbrains.kotlin.config.CompilerConfigurationKey

internal object PiiSafeConfigurationKeys {
    val ENABLED: CompilerConfigurationKey<Boolean> =
        CompilerConfigurationKey.create(PiiSafeCliOption.ENABLED.optionName)
}
