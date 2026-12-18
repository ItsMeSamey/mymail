package app.smallthings.email.legacy.message

import assertk.assertThat
import assertk.assertions.contains
import app.smallthings.email.legacy.helper.toCrLf
import app.smallthings.email.core.android.testing.RobolectricTest
import org.junit.Test

class IdentityHeaderParserTest : RobolectricTest() {
    @Test
    fun `every ABI slot corresponds to its encoded key`() {
        val fields = IdentityField.values()
        val result = IdentityHeaderParser.parse(fields.joinToString("&", prefix = "!") { "${it.value()}=${it.ordinal}" })
        for (field in fields) assertThat(result).contains(field, field.ordinal.toString())
    }

    @Test
    fun `legacy draft fields and empty separators`() {
        val result = IdentityHeaderParser.parse("MTI=::c2ln:TmFtZQ==:YUBi:U0hPVw==")
        assertThat(result).contains(IdentityField.LENGTH, "12")
        assertThat(result).contains(IdentityField.SIGNATURE, "sig")
        assertThat(result).contains(IdentityField.NAME, "Name")
        assertThat(result).contains(IdentityField.EMAIL, "a@b")
        assertThat(result).contains(IdentityField.QUOTED_TEXT_MODE, "SHOW")
    }

    @Test
    fun `retain first value and raw numbers across folded escapes`() {
        val result = IdentityHeaderParser.parse("!n=a%2\r\n Bb+c&n=other&l=invalid")
        assertThat(result).contains(IdentityField.NAME, "a+b c")
        assertThat(result).contains(IdentityField.LENGTH, "invalid")
    }

    @Test
    fun `folded header value`() {
        val input = """
            |!l=10&o=0&qs=PREFIX&f=TEXT&s=aaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa&p=0&q=NONE
        """.trimMargin().toCrLf()

        val result = IdentityHeaderParser.parse(input)

        assertThat(result).contains(IdentityField.SIGNATURE, "a".repeat(1000))
    }
}
