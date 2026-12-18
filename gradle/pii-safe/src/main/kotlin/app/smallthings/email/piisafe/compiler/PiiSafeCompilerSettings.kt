package app.smallthings.email.piisafe.compiler

internal object PiiSafeCompilerSettings {
    const val PII_SAFE_PLUGIN_ID = "app.smallthings.email.piisafe"
    const val PII_SAFE_PLUGIN_ENABLED = true
    val DUMP_IR_ON_TESTS_ENABLED = java.lang.Boolean.getBoolean("logger.k2_compiler_plugin.tests.dump_ir.enabled")
    val DUMP_IR_ON_TESTS_KOTLIN_LIKE = java.lang.Boolean.getBoolean("logger.k2_compiler_plugin.tests.dump_ir.kotlin_like")
}
