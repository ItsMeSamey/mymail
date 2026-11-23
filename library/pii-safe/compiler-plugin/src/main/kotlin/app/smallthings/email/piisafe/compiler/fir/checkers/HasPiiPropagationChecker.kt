package app.smallthings.email.piisafe.compiler.fir.checkers

import app.smallthings.email.piisafe.compiler.extension.fir.containsHasPiiAnnotatedType
import app.smallthings.email.piisafe.compiler.extension.fir.isAnnotatedWithHasPii
import app.smallthings.email.piisafe.compiler.fir.checkers.errors.PiiSafeFirErrors
import org.jetbrains.kotlin.diagnostics.DiagnosticReporter
import org.jetbrains.kotlin.diagnostics.reportOn
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.analysis.checkers.MppCheckerKind
import org.jetbrains.kotlin.fir.analysis.checkers.context.CheckerContext
import org.jetbrains.kotlin.fir.analysis.checkers.declaration.FirDeclarationChecker
import org.jetbrains.kotlin.fir.declarations.FirClass
import org.jetbrains.kotlin.fir.declarations.processAllDeclarations
import org.jetbrains.kotlin.fir.declarations.utils.isData
import org.jetbrains.kotlin.fir.symbols.impl.FirPropertySymbol

internal class HasPiiPropagationChecker(
    private val session: FirSession,
) : FirDeclarationChecker<FirClass>(mppKind = MppCheckerKind.Common) {
    context(context: CheckerContext, reporter: DiagnosticReporter)
    override fun check(declaration: FirClass) {
        if (declaration.symbol.isData && !declaration.isAnnotatedWithHasPii(session)) {
            declaration.processAllDeclarations(session) { symbol ->
                when (symbol) {
                    is FirPropertySymbol -> {
                        if (symbol.resolvedReturnType.containsHasPiiAnnotatedType(session)) {
                            reporter.reportOn(
                                source = symbol.source,
                                factory = PiiSafeFirErrors.HAS_PII_TYPE_ESCAPES_UNANNOTATED_CLASS,
                            )
                        }
                    }
                }
            }
        }
    }
}
