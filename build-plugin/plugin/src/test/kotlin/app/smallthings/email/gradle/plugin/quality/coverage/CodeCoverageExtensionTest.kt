package app.smallthings.email.gradle.plugin.quality.coverage

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.gradle.kotlin.dsl.create
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Test

class CodeCoverageExtensionTest {
    @Test
    fun `false convention enables coverage while module configuration can still override`() {
        val project = ProjectBuilder.builder().build()
        val convention = project.providers.provider { false }
        val enabledByConvention = project.extensions.create<CodeCoverageExtension>("enabledByConvention")
        val disabledExplicitly = project.extensions.create<CodeCoverageExtension>("disabledExplicitly")

        enabledByConvention.initialize(convention)
        enabledByConvention.finalizeValueOnRead()
        disabledExplicitly.initialize(convention)
        disabledExplicitly.finalizeValueOnRead()
        disabledExplicitly.disabled.set(true)

        assertThat(enabledByConvention.disabled.get()).isEqualTo(false)
        assertThat(disabledExplicitly.disabled.get()).isEqualTo(true)
    }
}
