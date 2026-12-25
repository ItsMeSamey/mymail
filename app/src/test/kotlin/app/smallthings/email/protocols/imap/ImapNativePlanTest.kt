package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.backend.MailBackend
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.filter.FixedLengthInputStream
import app.smallthings.email.legacy.mail.filter.PeekableInputStream
import assertk.all
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.cause
import assertk.assertions.containsExactly
import assertk.assertions.hasMessage
import assertk.assertions.hasSize
import assertk.assertions.index
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import assertk.assertions.prop
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlin.random.Random
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class ImapNativePlanTest {
    @Test
    fun matchesKotlinGroupingSplittingAndFailures() {
        val random = Random(312)
        val fixtures = mutableListOf<Set<Long>>(
            emptySet(), setOf(Long.MIN_VALUE), setOf(Long.MAX_VALUE), setOf(-1), setOf(0),
            setOf(-1, 0), setOf(-1, 0, 1), setOf(-2, -1, 0),
            setOf(4294967295L), setOf(Long.MIN_VALUE, Long.MIN_VALUE + 1, Long.MAX_VALUE),
            setOf(10, 9, 14, 4, 8, 16, 7, 3, 2),
        )
        for (size in listOf(2, 12, 50, 500, 5000, 16384)) {
            fixtures.add((1..size).map { it.toLong() }.shuffled(random).toSet())
            fixtures.add((1..size).map { it * 7L }.shuffled(random).toSet())
        }
        repeat(60) {
            fixtures.add(List(random.nextInt(1, 70)) { random.nextLong(-4, 90) }.toSet())
        }

        for (ids in fixtures) {
            for ((prefix, suffix) in listOf("UID SEARCH UID" to "", "UID COPY" to "\"Boîte 📬\"", "π📫" to "x\u0000\uD800")) {
                val fixed = prefix.toByteArray().size + 1 + if (suffix.isEmpty()) 0 else 1 + suffix.toByteArray().size
                for (limit in listOf(-1, fixed, fixed + 1, fixed + 2, fixed + 6, fixed + 20, 980, 8172)) {
                    val expected = runCatching { ImapCommandSplitter.splitCommand(prefix, suffix, IdGrouper.groupIds(ids), limit) }
                    val actual = runCatching { MailBackend.imapCommands(prefix, suffix, ids) { limit } }
                    assertEquals(expected.exceptionOrNull()?.javaClass, actual.exceptionOrNull()?.javaClass)
                    assertEquals(expected.exceptionOrNull()?.message, actual.exceptionOrNull()?.message)
                    assertEquals(expected.getOrNull(), actual.getOrNull())
                }
            }
        }
    }
}

class ImapResponseParserTest {
    private var peekableInputStream: PeekableInputStream? = null

    @Before
    fun setup() {
        Log.logger = TestLogger()
    }

    @Test
    fun `readResponse() with untagged OK response`() {
        val parser = createParserWithResponses("* OK")

        val response = parser.readResponse()

        assertThat(response).containsExactly("OK")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with untagged OK response containing text`() {
        val parser = createParserWithResponses("* OK Some text here")

        val response = parser.readResponse()

        assertThat(response).containsExactly("OK", "Some text here")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with untagged OK response containing resp-text code`() {
        val parser = createParserWithResponses("* OK [UIDVALIDITY 3857529045]")

        val response = parser.readResponse()

        assertThat(response).hasSize(2)
        assertThat(response).index(0).isEqualTo("OK")
        assertThat(response).index(1).isInstanceOf<ImapList>().containsExactly("UIDVALIDITY", "3857529045")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with untagged OK response containing resp-text code and text`() {
        val parser = createParserWithResponses("* OK [token1 token2] {x} test [...]")

        val response = parser.readResponse()

        assertThat(response).hasSize(3)
        assertThat(response).index(0).isEqualTo("OK")
        assertThat(response).index(1).isInstanceOf<ImapList>().containsExactly("token1", "token2")
        assertThat(response).index(2).isEqualTo("{x} test [...]")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readStatusResponse() with OK response`() {
        val parser = createParserWithResponses(
            "* COMMAND BAR\tBAZ",
            "TAG OK COMMAND completed",
        )

        val responses = parser.readStatusResponse("TAG", null, null, null)

        assertThat(responses).hasSize(2)
        assertThat(responses).index(0).containsExactly("COMMAND", "BAR", "BAZ")
        assertThat(responses).index(1).containsExactly("OK", "COMMAND completed")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readStatusResponse() should only deliver untagged responses to UntaggedHandler`() {
        val parser = createParserWithResponses(
            "* UNTAGGED",
            "A2 OK COMMAND completed",
        )
        val untaggedHandler = TestUntaggedHandler()

        parser.readStatusResponse("A2", null, null, untaggedHandler)

        assertThat(untaggedHandler.responses).hasSize(1)
        assertThat(untaggedHandler.responses).index(0).containsExactly("UNTAGGED")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readStatusResponse() should skip tagged response that does not match tag`() {
        val parser = createParserWithResponses(
            "* UNTAGGED",
            "* 0 EXPUNGE",
            "* 42 EXISTS",
            "A1 COMMAND BAR BAZ",
            "A2 OK COMMAND completed",
        )
        val untaggedHandler = TestUntaggedHandler()

        val responses = parser.readStatusResponse("A2", null, null, untaggedHandler)

        assertThat(responses).hasSize(3)
        assertThat(responses).index(0).containsExactly("0", "EXPUNGE")
        assertThat(responses).index(1).containsExactly("42", "EXISTS")
        assertThat(responses).index(2).containsExactly("OK", "COMMAND completed")

        assertThat(untaggedHandler.responses).hasSize(3)
        assertThat(untaggedHandler.responses).index(0).containsExactly("UNTAGGED")
        assertThat(untaggedHandler.responses).index(1).containsExactly("0", "EXPUNGE")
        assertThat(untaggedHandler.responses).index(2).containsExactly("42", "EXISTS")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readStatusResponse() should deliver untagged responses to UntaggedHandler even on negative tagged response`() {
        val parser = createParserWithResponses(
            "* untagged",
            "A2 NO Bad response",
        )
        val untaggedHandler = TestUntaggedHandler()

        try {
            parser.readStatusResponse("A2", null, null, untaggedHandler)
        } catch (ignored: NegativeImapResponseException) {
        }

        assertThat(untaggedHandler.responses).hasSize(1)
        assertThat(untaggedHandler.responses).index(0).containsExactly("untagged")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readStatusResponse() with error response should throw`() {
        val parser = createParserWithResponses(
            "* COMMAND BAR BAZ",
            "TAG ERROR COMMAND errored",
        )

        assertFailure {
            parser.readStatusResponse("TAG", null, null, null)
        }.isInstanceOf<NegativeImapResponseException>()
    }

    @Test
    fun `readResponse() with resp-text code containing a list`() {
        val parser = createParserWithResponses(
            """* OK [PERMANENTFLAGS (\Answered \Flagged \Deleted \Seen \Draft NonJunk ${"$"}MDNSent \*)] """ +
                "Flags permitted.",
        )

        val response = parser.readResponse()

        assertThat(response).hasSize(3)
        assertThat(response).index(0).isEqualTo("OK")
        assertThat(response).index(1).isInstanceOf<ImapList>().all {
            index(0).isEqualTo("PERMANENTFLAGS")
            index(1).isInstanceOf<ImapList>().containsExactly(
                """\Answered""",
                """\Flagged""",
                """\Deleted""",
                """\Seen""",
                """\Draft""",
                "NonJunk",
                "\$MDNSent",
                """\*""",
            )
        }

        assertThat(response).index(2).isEqualTo("Flags permitted.")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with untagged EXISTS response`() {
        val parser = createParserWithResponses("* 23 EXISTS")

        val response = parser.readResponse()

        assertThat(response).hasSize(2)
        assertThat(response).transform { it.getNumber(0) }.isEqualTo(23)
        assertThat(response).transform { it.getString(1) }.isEqualTo("EXISTS")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() should throw if stream ends before end of line is found`() {
        val parser = createParserWithData("* OK Some text ")

        assertFailure {
            parser.readResponse()
        }.isInstanceOf<IOException>()
    }

    @Test
    fun `readResponse() with command continuation`() {
        val parser = createParserWithResponses("+ Ready for additional command text")

        val response = parser.readResponse()

        assertThat(response.isContinuationRequested).isTrue()
        assertThat(response).containsExactly("Ready for additional command text")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with literal`() {
        val parser = createParserWithResponses("* {4}\r\ntest")

        val response = parser.readResponse()

        assertThat(response).containsExactly("test")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with empty literal`() {
        val parser = createParserWithResponses("* {0}\r\n")

        val response = parser.readResponse()

        assertThat(response).containsExactly("")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with literal containing negative size`() {
        val parser = createParserWithResponses("* {-1}")

        assertFailure {
            parser.readResponse()
        }.isInstanceOf<ImapResponseParserException>()
            .hasMessage("Invalid value for size of literal string")
    }

    @Test
    fun `readResponse() with literal size exceeding Int`() {
        val parser = createParserWithResponses("* {2147483648}")

        assertFailure {
            parser.readResponse()
        }.isInstanceOf<ImapResponseParserException>()
            .hasMessage("Invalid value for size of literal string")
    }

    @Test
    fun `readResponse() with invalid characters for literal size`() {
        val parser = createParserWithResponses("* {invalid}")

        assertFailure {
            parser.readResponse()
        }.isInstanceOf<ImapResponseParserException>()
            .hasMessage("Invalid value for size of literal string")
    }

    @Test
    fun `readResponse() should throw when end of stream is reached while reading literal`() {
        val parser = createParserWithData("* {4}\r\nabc")

        assertFailure {
            parser.readResponse()
        }.isInstanceOf<IOException>()
    }

    @Test
    fun `readResponse() with literal should include return value of ImapResponseCallback_foundLiteral() in response`() {
        val parser = createParserWithResponses("* {4}\r\ntest")
        val callback = TestImapResponseCallback.readBytesAndReturn(4, "replacement value")

        val response = parser.readResponse(callback)

        assertThat(response).containsExactly("replacement value")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with literal should read literal when ImapResponseCallback_foundLiteral() returns null`() {
        val parser = createParserWithResponses("* {4}\r\ntest")
        val callback = TestImapResponseCallback.readBytesAndReturn(0, null)

        val response = parser.readResponse(callback)

        assertThat(response).containsExactly("test")
        assertThat(callback.foundLiteralCalled).isTrue()
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with partly consuming callback returning null should throw`() {
        val parser = createParserWithResponses("* {4}\r\ntest")
        val callback = TestImapResponseCallback.readBytesAndReturn(2, null)

        assertFailure {
            parser.readResponse(callback)
        }.isInstanceOf<AssertionError>()
            .hasMessage("Callback consumed some data but returned no result")
    }

    @Test
    fun `readResponse() with partly consuming callback that throws should read all data and throw`() {
        val parser = createParserWithResponses("* {4}\r\ntest")
        val callback = TestImapResponseCallback.readBytesAndThrow(2)

        assertFailure {
            parser.readResponse(callback)
        }.isInstanceOf<ImapResponseParserException>()
            .all {
                hasMessage("readResponse(): Exception in callback method")
                cause().isNotNull().isInstanceOf<ImapResponseParserTestException>()
            }
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with callback that throws repeatedly should consume all input and throw first exception`() {
        val parser = createParserWithResponses("* {3}\r\none {3}\r\ntwo")
        val callback = TestImapResponseCallback.readBytesAndThrow(3)

        assertFailure {
            parser.readResponse(callback)
        }.isInstanceOf<ImapResponseParserException>()
            .all {
                hasMessage("readResponse(): Exception in callback method")
                cause().isNotNull().isInstanceOf<ImapResponseParserTestException>()
                    .prop(ImapResponseParserTestException::instanceNumber).isEqualTo(0)
            }
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with callback not consuming the entire literal should skip the rest of the literal`() {
        val parser = createParserWithResponses("* {3}\r\none two")
        val callback = TestImapResponseCallback.readBytesAndReturn(2, "replacement value")

        val response = parser.readResponse(callback)

        assertThat(response).containsExactly("replacement value", "two")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with callback not consuming and throwing should read response and throw`() {
        val parser = createParserWithResponses("* {4}\r\ntest")
        val callback = TestImapResponseCallback.readBytesAndThrow(0)

        assertFailure {
            parser.readResponse(callback)
        }.isInstanceOf<ImapResponseParserException>()
            .hasMessage("readResponse(): Exception in callback method")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with callback throwing IOException should re-throw that exception`() {
        val parser = createParserWithResponses("* {4}\r\ntest")
        val exception = IOException()
        val callback = ImapResponseCallback { _, _ -> throw exception }

        assertFailure {
            parser.readResponse(callback)
        }.isSameInstanceAs(exception)
    }

    @Test
    fun `readResponse() with quoted string containing an escaped quote character`() {
        val parser = createParserWithResponses("""* "qu\"oted"""")

        val response = parser.readResponse()

        assertThat(response).containsExactly("""qu"oted""")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with UTF-8 data in quoted string`() {
        val parser = createParserWithResponses("""* "quöted"""")

        val response = parser.readResponse()

        assertThat(response).containsExactly("quöted")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() should throw when end of stream is reached before end of quoted string`() {
        val parser = createParserWithResponses("* \"abc")

        assertFailure {
            parser.readResponse()
        }.isInstanceOf<IOException>()
    }

    @Test
    fun `readResponse() should throw if end of stream is reached before end of atom`() {
        val parser = createParserWithData("* abc")

        assertFailure {
            parser.readResponse()
        }.isInstanceOf<IOException>()
    }

    @Test
    fun `readResponse() should throw if untagged response indicator is not followed by a space`() {
        val parser = createParserWithResponses("*")

        assertFailure {
            parser.readResponse()
        }.isInstanceOf<IOException>()
    }

    @Test
    fun `readResponse() with LIST response containing folder name with brackets`() {
        val parser = createParserWithResponses("""* LIST (\HasNoChildren) "." [FolderName]""")

        val response = parser.readResponse()

        assertThat(response).hasSize(4)
        assertThat(response).index(0).isEqualTo("LIST")
        assertThat(response).index(1).isInstanceOf<ImapList>().containsExactly("""\HasNoChildren""")
        assertThat(response).index(2).isEqualTo(".")
        assertThat(response).index(3).isEqualTo("[FolderName]")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with LIST response containing folder name with UTF8`() {
        val parser = createParserWithResponses(
            """* LIST (\HasNoChildren) "." "萬里長城"""",
            """* LIST (\HasNoChildren) "." "A&-B"""",
        )
        parser.setUtf8Accepted(true)

        val response = parser.readResponse()
        assertThat(response).hasSize(4)
        assertThat(response).index(3).isEqualTo("萬里長城")

        val response2 = parser.readResponse()
        assertThat(response2).hasSize(4)
        assertThat(response2).index(3).isEqualTo("A&-B")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with LIST response containing ambiguous folder name`() {
        val parser = createParserWithResponses("""* LIST (\HasNoChildren) "." "A&-B"""")

        val response = parser.readResponse()

        assertThat(response).hasSize(4)
        assertThat(response).index(3).isEqualTo("A&B")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with LIST response containing folder name with literal UTF8`() {
        val parser = createParserWithResponses("""* LIST (\hasnochildren) "/" {18}""" + "\r\nИсходящие")

        parser.setUtf8Accepted(true)
        val response = parser.readResponse()

        assertThat(response).hasSize(4)
        assertThat(response).index(3).isEqualTo("Исходящие")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with LIST response containing folder name with parentheses should throw`() {
        val parser = createParserWithResponses("""* LIST (\NoInferiors) "/" Root/Folder/Subfolder()""")

        assertFailure {
            parser.readResponse()
        }.isInstanceOf<IOException>()
    }

    @Test
    fun `readResponse() should read whole LIST response line`() {
        val parser = createParserWithResponses(
            """* LIST (\HasNoChildren) "." [FolderName]""",
            "TAG OK [List complete]",
        )
        parser.readResponse()

        val responseTwo = parser.readResponse()

        assertThat(responseTwo.tag).isEqualTo("TAG")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with LIST response containing NIL`() {
        val parser = createParserWithResponses("""* LIST (\NoInferiors) NIL INBOX""")

        val response = parser.readResponse()

        assertThat(response).hasSize(4)
        assertThat(response).index(0).isEqualTo("LIST")
        assertThat(response).index(1).isInstanceOf<ImapList>().containsExactly("""\NoInferiors""")
        assertThat(response).index(2).isNull()
        assertThat(response).index(3).isEqualTo("INBOX")
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readResponse() with tagged response missing completion code should throw`() {
        val parser = createParserWithResponses("tag ")

        assertFailure {
            parser.readResponse()
        }.isInstanceOf<ImapResponseParserException>()
            .hasMessage("Unexpected non-string token")
    }

    @Test
    fun `readResponse() with list as first token should throw`() {
        val parser = createParserWithResponses("* [1 2] 3")

        assertFailure {
            parser.readResponse()
        }.isInstanceOf<ImapResponseParserException>()
            .hasMessage("Unexpected non-string token")
    }

    @Test
    fun `readResponse() with FETCH response`() {
        val parser = createParserWithResponses(
            "* 1 FETCH (" +
                "UID 23 " +
                """INTERNALDATE "01-Jul-2015 12:34:56 +0200" """ +
                "RFC822.SIZE 3456 " +
                """BODY[HEADER.FIELDS (date subject from)] "<headers>" """ +
                """FLAGS (\Seen)""" +
                ")",
        )

        val response = parser.readResponse()

        assertThat(response).hasSize(3)
        assertThat(response).index(0).isEqualTo("1")
        assertThat(response).index(1).isEqualTo("FETCH")
        assertThat(response).index(2).isInstanceOf<ImapList>().all {
            hasSize(11)
            index(0).isEqualTo("UID")
            index(1).isEqualTo("23")
            index(2).isEqualTo("INTERNALDATE")
            index(3).isEqualTo("01-Jul-2015 12:34:56 +0200")
            index(4).isEqualTo("RFC822.SIZE")
            index(5).isEqualTo("3456")
            index(6).isEqualTo("BODY")
            index(7).isInstanceOf<ImapList>().all {
                hasSize(2)
                index(0).isEqualTo("HEADER.FIELDS")
                index(1).isInstanceOf<ImapList>().containsExactly("date", "subject", "from")
            }
            index(8).isEqualTo("<headers>")
            index(9).isEqualTo("FLAGS")
            index(10).isInstanceOf<ImapList>().containsExactly("""\Seen""")
        }
        assertThatAllInputWasConsumed()
    }

    @Test
    fun `readStatusResponse() with NO response should throw`() {
        val parser = createParserWithResponses("1 NO")

        assertFailure {
            parser.readStatusResponse("1", "COMMAND", "[logId]", null)
        }.isInstanceOf<NegativeImapResponseException>()
            .hasMessage("IMAP command [command] failed: NO")
    }

    @Test
    fun `readStatusResponse() with NO response and alert text should throw with alert text`() {
        val parser = createParserWithResponses("1 NO [ALERT] Access denied\r\n")

        assertFailure {
            parser.readStatusResponse("1", "COMMAND", "[logId]", null)
        }.isInstanceOf<NegativeImapResponseException>()
            .prop(NegativeImapResponseException::alertText).isEqualTo("Access denied")
    }

    private fun createParserWithResponses(vararg responses: String): ImapResponseParser {
        val response = responses.joinToString(separator = "\r\n", postfix = "\r\n")
        return createParserWithData(response)
    }

    @Test
    fun diagnosticsDoNotIncludeServerTagsAuthDataOrCommandArguments() {
        val parser = createParserWithResponses(
            "+ synthetic-auth-response",
            "private@example.invalid NO recipient@example.invalid",
        )

        assertThat(ImapResponseParser.diagnosticStatus(parser.readResponse())).isEqualTo("continuation")
        assertThat(ImapResponseParser.diagnosticStatus(parser.readResponse())).isEqualTo("NO")
        assertThat(ImapResponseParser.diagnosticCommand("LOGIN user@example.invalid synthetic-password"))
            .isEqualTo("LOGIN")
        assertThat(ImapResponseParser.diagnosticCommand("synthetic-auth-response")).isEqualTo("[command]")
        for (command in listOf(null, "", "uid lower", "APPEND\tprivate", "NO", "OK", "AUTHENTICATE\r\n")) {
            assertThat(ImapResponseParser.diagnosticCommand(command)).isEqualTo("[command]")
        }
        assertThat(ImapResponseParser.diagnosticCommand("AUTHENTICATE example ignored")).isEqualTo("AUTHENTICATE")
        val statuses = createParserWithResponses("* bYe private", "* PREAUTH hidden", "* 1 EXISTS")
        for (label in listOf("BYE", "PREAUTH", "data")) {
            assertThat(ImapResponseParser.diagnosticStatus(statuses.readResponse())).isEqualTo(label)
        }
    }

    @Test
    fun syntaxWindowBoundariesPreserveLiteralAndFollowingReply() {
        val input = "* SEARCH " + (1..80).joinToString(" ") + "\r\n" +
            "* \"quö\\\"ted\" {4}\r\nA\r\nB\r\nTAG OK {999}\r\n"
        for (size in listOf(1, 2, 3, 7, 32, 1024)) {
            val stream = PeekableInputStream(input.byteInputStream(), size)
            val parser = ImapResponseParser(stream)
            val row = SearchResponse.parse(listOf(parser.readResponse()))
            assertThat(row.numbers).isEqualTo((1L..80L).toList())
            assertThat(row.newest()).isEqualTo((80 downTo 1).map { it.toString() })
            assertThat(parser.readResponse()).containsExactly("quö\"ted", "A\r\nB")
            assertThat(parser.readResponse()).containsExactly("OK", "{999}")
            assertThat(stream.available()).isEqualTo(0)
        }
    }

    @Test
    fun nestedStructurePreservesFetchLiteralStatusTextAndListAcrossWindows() {
        val input = "* 4 FETCH (UID 7 FLAGS (\\Seen) BODY[HEADER.FIELDS (Subject From)] {4}\r\nA\r\nB)\r\n" +
            "* OK [CAPABILITY IMAP4rev1 (LIST)] {not a literal}\r\n" +
            "* LIST (\\HasNoChildren) \"/\" Inbox\r\n" +
            "TAG OK appended\r\n"
        for (width in listOf(1, 2, 3, 7, 32, 1024, 4096)) {
            val stream = PeekableInputStream(input.byteInputStream(), width)
            val parser = ImapResponseParser(stream)
            val data = parser.readResponse().getKeyedList("FETCH")
            assertThat(data.getKeyedString("UID")).isEqualTo("7")
            assertThat(data.getKeyedList("FLAGS")).containsExactly("\\Seen")
            val section = data.getKeyedList("BODY")
            assertThat(section.getString(0)).isEqualTo("HEADER.FIELDS")
            assertThat(section.getList(1)).containsExactly("Subject", "From")
            assertThat(data.last()).isEqualTo("A\r\nB")
            val status = parser.readResponse()
            assertThat(status.getList(1).getList(2)).containsExactly("LIST")
            assertThat(status.last()).isEqualTo("{not a literal}")
            val listing = parser.readResponse()
            assertThat(listing.getList(1)).containsExactly("\\HasNoChildren")
            assertThat(listing.getString(2)).isEqualTo("/")
            assertThat(listing.getString(3)).isEqualTo("Inbox")
            assertThat(parser.readResponse()).containsExactly("OK", "appended")
            assertThat(stream.available()).isEqualTo(0)
        }
    }

    @Test
    fun frameExitRetainsTolerantDataStrictFetchAndInvalidSearchSemantics() {
        for (width in listOf(1, 2, 5, 32, 4096)) {
            val stream = PeekableInputStream(
                ("* ] 3 EXISTS )\n* STATUS (incomplete\r\n" +
                    "* SEARCH 1 ] 2 (not-a-uid) 3\r\n" +
                    "* 1 FETCH (UID 2\r\nTAG OK next\r\n").byteInputStream(),
                width,
            )
            val parser = ImapResponseParser(stream)
            assertThat(parser.readResponse()).containsExactly("3", "EXISTS")
            assertThat(parser.readResponse().getList(1)).containsExactly("incomplete")
            val search = SearchResponse.parse(listOf(parser.readResponse()))
            assertThat(search.atomCount).isEqualTo(5)
            assertThat(search.numbers).containsExactly(1L)
            assertFailure { parser.readResponse() }.isInstanceOf<IOException>().hasMessage("Unterminated FETCH list")
            assertThat(parser.readResponse()).containsExactly("OK", "next")
            assertThat(stream.available()).isEqualTo(0)
        }
    }

    @Test
    fun invalidStructuralReceiptsConsumeOnlyBytesAlreadyOwnedByTheError() {
        val cases = listOf(
            Triple("* 1 FETCH (UID 2]TAG OK next\r\n", "Mismatched IMAP list terminator", 'T'.code),
            Triple("* 1 FETCH UID 2 )TAG OK next\r\n", "Unexpected FETCH list terminator", 'T'.code),
            Triple("* 3 EXISTS\rXTAG OK next\r\n", "Expected 000a (\n) but got 0058 (X)", 'T'.code),
            Triple("* 3 EXISTS \u0000TAG OK next\r\n", "Empty IMAP atom", 0),
        )
        for (width in listOf(1, 2, 7, 32, 4096)) for ((wire, error, next) in cases) {
            val stream = PeekableInputStream(wire.byteInputStream(), width)
            val parser = ImapResponseParser(stream)
            assertFailure { parser.readResponse() }.isInstanceOf<IOException>().hasMessage(error)
            assertThat(stream.peek()).isEqualTo(next)
            if (next != 0) assertThat(parser.readResponse()).containsExactly("OK", "next")
        }
    }

    @Test
    fun largeUnfulfilledSizeDoesNotRequireAFullLiteralAllocation() {
        val parser = createParserWithData("* {2147483647}\r\nabc")
        assertFailure { parser.readResponse() }.isInstanceOf<IOException>()
    }

    @Test
    fun brokenControlListsCannotStealTheFollowingCompletion() {
        for (width in listOf(1, 2, 3, 17, 1024)) {
            for (line in listOf("* LIST (broken", "* LSUB (broken", "* OK [ALERT", "T NO [BAD (nested)")) {
                val input = PeekableInputStream((line + "\r\nNEXT OK intact\r\n").byteInputStream(), width)
                val parser = ImapResponseParser(input)
                assertFailure { parser.readResponse() }.isInstanceOf<IOException>()
                    .hasMessage("Unterminated IMAP control list")
                assertThat(parser.readResponse().tag).isEqualTo("NEXT")
                assertThat(input.available()).isEqualTo(0)
            }
        }
    }

    @Test
    fun arbitraryTransportSplitsKeepQuotedAndLiteralBodyBytesAndCallbacks() {
        for (width in listOf(1, 2, 3, 31, 1024, 4096)) {
            val wire = "* 1 FETCH (UID 4 BODY[TEXT] {6}\r\nabc\r\nx FLAGS (\\Seen))\r\n" +
                "* LSUB () \"/\" \"a\\\"b\"\r\nNEXT OK intact\r\n"
            val input = PeekableInputStream(wire.byteInputStream(), width)
            val parser = ImapResponseParser(input)
            val token = Any()
            val callback = TestImapResponseCallback.readBytesAndReturn(1, token)
            val list = parser.readResponse(callback).getKeyedList("FETCH")
            assertThat(list.getString(1)).isEqualTo("4")
            assertThat(list.getList(3)).containsExactly("TEXT")
            assertThat(list[4]).isSameInstanceAs(token)
            assertThat(list.getList(6)).containsExactly("\\Seen")
            assertThat(parser.readResponse().getString(3)).isEqualTo("a\"b")
            assertThat(parser.readResponse().tag).isEqualTo("NEXT")
            assertThat(input.available()).isEqualTo(0)
        }
    }

    @Test
    fun longTextAndBodyFallbackRetireTransportStateBeforeReuse() {
        val tag = "t".repeat(8193)
        val text = "z".repeat(8194)
        val nesting = 130
        val body = "x".repeat(8193)
        val rows = tag + " OK " + text + "\r\n* DATA " + "(".repeat(nesting) +
            body + ")".repeat(nesting) + "\r\n* {8193}\r\n" + body + "\r\nNEXT OK\r\n"
        val input = PeekableInputStream(rows.byteInputStream(), 61)
        val parser = ImapResponseParser(input)
        val ok = parser.readResponse()
        assertThat(ok.tag).isEqualTo(tag)
        assertThat(ok.getString(1)).isEqualTo(text)
        var list = parser.readResponse().getList(1)
        repeat(nesting - 1) { list = list.getList(0) }
        assertThat(list.getString(0)).isEqualTo(body)
        assertThat(parser.readResponse().getString(0)).isEqualTo(body)
        assertThat(parser.readResponse().tag).isEqualTo("NEXT")
        assertThat(input.available()).isEqualTo(0)
    }

    @Test
    fun splitMalformedQuotedAndLiteralFramesStillFail() {
        for (width in listOf(1, 2, 3, 32)) {
            for (wire in listOf("* DATA \"broken\\", "* {2}\rX", "* LIST () \"x\" name\rX", "* DATA {3}\r\nab")) {
                val parser = ImapResponseParser(PeekableInputStream(wire.byteInputStream(), width))
                assertFailure { parser.readResponse() }.isInstanceOf<IOException>()
            }
            for (wire in listOf("* {2147483648}\r\n", "* {-1}\r\n", "* {1x}\r\n")) {
                val parser = ImapResponseParser(PeekableInputStream(wire.byteInputStream(), width))
                assertFailure { parser.readResponse() }.isInstanceOf<ImapResponseParserException>()
                    .hasMessage("Invalid value for size of literal string")
            }
        }
    }

    private fun createParserWithData(response: String): ImapResponseParser {
        val byteArrayInputStream = ByteArrayInputStream(response.toByteArray(Charsets.UTF_8))
        peekableInputStream = PeekableInputStream(byteArrayInputStream)

        return ImapResponseParser(peekableInputStream)
    }

    private fun assertThatAllInputWasConsumed() {
        assertThat(peekableInputStream).isNotNull().prop(PeekableInputStream::available).isEqualTo(0)
    }
}

private class TestImapResponseCallback(
    private val readNumberOfBytes: Long,
    private val returnValue: Any?,
    private val throwException: Boolean,
) : ImapResponseCallback {
    private var exceptionCount = 0
    var foundLiteralCalled = false

    override fun foundLiteral(response: ImapResponse, literal: FixedLengthInputStream): Any? {
        foundLiteralCalled = true

        var skipBytes = readNumberOfBytes
        while (skipBytes > 0) {
            skipBytes -= literal.skip(skipBytes)
        }

        if (throwException) {
            throw ImapResponseParserTestException(exceptionCount++)
        }

        return returnValue
    }

    companion object {
        fun readBytesAndReturn(readNumberOfBytes: Int, returnValue: Any?): TestImapResponseCallback {
            return TestImapResponseCallback(readNumberOfBytes.toLong(), returnValue, false)
        }

        fun readBytesAndThrow(readNumberOfBytes: Int): TestImapResponseCallback {
            return TestImapResponseCallback(readNumberOfBytes.toLong(), null, true)
        }
    }
}

private class ImapResponseParserTestException(val instanceNumber: Int) : RuntimeException()

private class TestUntaggedHandler : UntaggedHandler {
    val responses = mutableListOf<ImapResponse>()

    override fun handleAsyncUntaggedResponse(response: ImapResponse) {
        responses.add(response)
    }
}

class UidValidityResponseTest {
    @Test
    fun validResponseWithText() {
        val response = ImapResponseHelper.createImapResponse("* OK [UIDVALIDITY 23] UIDs valid")

        val result = UidValidityResponse.parse(response)

        assertThat(result).isNotNull()
            .prop(UidValidityResponse::uidValidity).isEqualTo(23)
    }

    @Test
    fun validResponseWithoutText() {
        val response = ImapResponseHelper.createImapResponse("* OK [UIDVALIDITY 42]")

        val result = UidValidityResponse.parse(response)

        assertThat(result).isNotNull()
            .prop(UidValidityResponse::uidValidity).isEqualTo(42)
    }

    @Test
    fun taggedResponse_shouldReturnNull() {
        assertNotValid("99 OK [UIDVALIDITY 42]")
    }

    @Test
    fun noResponse_shouldReturnNull() {
        assertNotValid("* NO [UIDVALIDITY 42]")
    }

    @Test
    fun responseTextWithOnlyOneItem_shouldReturnNull() {
        assertNotValid("* OK [UIDVALIDITY]")
    }

    @Test
    fun uidValidityIsNotANumber_shouldReturnNull() {
        assertNotValid("* OK [UIDVALIDITY fourtytwo]")
    }

    @Test
    fun zeroUidValidity_shouldReturnNull() {
        assertNotValid("* OK [UIDVALIDITY 0]")
    }

    @Test
    fun negativeUidValidity_shouldReturnNull() {
        assertNotValid("* OK [UIDVALIDITY -1]")
    }

    @Test
    fun uidValidityOutsideRange_shouldReturnNull() {
        assertNotValid("* OK [UIDVALIDITY 4294967296]")
    }

    private fun assertNotValid(response: String) {
        val result = UidValidityResponse.parse(ImapResponseHelper.createImapResponse(response))

        assertThat(result).isNull()
    }
}
