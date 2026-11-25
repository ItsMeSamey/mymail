package app.smallthings.email.cli.resource.mover

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class StringResourceMoverTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `same resource file never loses the requested string`() {
        val module = temporaryFolder.newFolder("module")
        val sourceFile = createStringsFile(module, STRINGS)

        assertFailsWith<IllegalArgumentException> {
            StringResourceMover().moveKeys(module.path, module.path, listOf("selected"))
        }

        assertEquals(STRINGS, sourceFile.readText())
    }

    @Test
    fun `different modules pointing to one file preserve the requested string`() {
        val source = temporaryFolder.newFolder("source")
        val target = temporaryFolder.newFolder("target")
        val sourceFile = createStringsFile(source, STRINGS)
        val targetFile = stringsFile(target)
        targetFile.parentFile.mkdirs()
        Files.createLink(targetFile.toPath(), sourceFile.toPath())

        assertFailsWith<IllegalArgumentException> {
            StringResourceMover().moveKeys(source.path, target.path, listOf("selected"))
        }

        assertEquals(STRINGS, sourceFile.readText())
        assertEquals(STRINGS, targetFile.readText())
    }

    private fun createStringsFile(module: File, contents: String): File = stringsFile(module).apply {
        parentFile.mkdirs()
        writeText(contents)
    }

    private fun stringsFile(module: File): File = module.resolve("src/main/res/values/strings.xml")

    private companion object {
        const val STRINGS = "<resources>\n    <string name=\"selected\">Saved</string>\n</resources>\n"
    }
}
