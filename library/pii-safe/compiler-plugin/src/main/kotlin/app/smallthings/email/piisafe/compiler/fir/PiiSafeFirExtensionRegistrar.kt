package app.smallthings.email.piisafe.compiler.fir

import app.smallthings.email.piisafe.compiler.fir.checkers.PiiSafeFirCheckers
import app.smallthings.email.piisafe.compiler.fir.generation.ToStringOverridePiiSafeDeclarationGenerator
import org.jetbrains.kotlin.fir.extensions.FirExtensionRegistrar

internal class PiiSafeFirExtensionRegistrar : FirExtensionRegistrar() {
    override fun ExtensionRegistrarContext.configurePlugin() {
        +::PiiSafeFirCheckers
        +::ToStringOverridePiiSafeDeclarationGenerator
    }
}
