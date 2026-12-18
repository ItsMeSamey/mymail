package app.smallthings.email.legacy.preferences

import app.smallthings.email.legacy.preferences.SettingsFile.Account
import app.smallthings.email.legacy.preferences.SettingsFile.Contents
import app.smallthings.email.legacy.preferences.SettingsFile.Folder
import app.smallthings.email.legacy.preferences.SettingsFile.Identity
import app.smallthings.email.legacy.preferences.SettingsFile.Server
import app.smallthings.email.backend.MailNativeLibrary
import java.io.InputStream
import java.io.InputStreamReader
import java.util.UUID
import app.smallthings.email.legacy.logging.Log
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory

private const val TAG = "SettingsFileParser"

/**
 * Parser for Email's settings file format.
 */
internal class SettingsFileParser {
    @Throws(SettingsImportExportException::class)
    fun parseSettings(inputStream: InputStream): Contents {
        try {
            return XmlSettingsParser(inputStream).parse()
        } catch (e: XmlPullParserException) {
            throw SettingsImportExportException("Error parsing settings XML", e)
        } catch (e: SettingsParserException) {
            throw SettingsImportExportException("Error parsing settings XML", e)
        }
    }
}

private class XmlSettingsParser(input: InputStream) {
    private val parser = XmlPullParserFactory.newInstance().newPullParser().apply {
        setInput(InputStreamReader(input))
    }

    private class Frame(val tag: XmlTag, val name: String, val depth: Int) {
        var header: String? = null
        var version = 0
        var fields: MutableMap<XmlTag, Any?>? = null
        var values: MutableMap<String, String>? = null
        var children: MutableList<Any>? = null
        var seen: MutableSet<String>? = null
    }

    fun parse(): Contents {
        MailNativeLibrary.load()
        return parseV1()
    }

    private external fun parseV1(): Contents

    // Skip parser-native events in place. Only closed grammar ordinals leave
    // this cursor; raw names and all field values stay in JVM collections.
    private fun next(scope: Any?): Int {
        val frame = scope as Frame?
        return advance(frame?.name, frame?.depth ?: 0, includeTag = true)
    }

    private fun advance(name: String?, depth: Int, includeTag: Boolean): Int {
        while (true) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> {
                    if (name != null) fail("End of document reached while reading element '$name'")
                    return -1
                }
                XmlPullParser.END_TAG -> if (name != null && parser.name == name && parser.depth == depth) return -2
                XmlPullParser.START_TAG -> return if (includeTag) tags[parser.name] ?: -3 else 0
            }
        }
    }

    private fun probe(scope: Any, field: Int): Int {
        val frame = scope as Frame
        if (field >= 0) return if (frame.fields?.get(roles[field]) != null) 1 else 0
        frame.header = when (frame.tag) {
            XmlTag.ACCOUNT -> {
                val uuid = attribute(XmlTag.UUID)
                try {
                    UUID.fromString(uuid)
                } catch (_: IllegalArgumentException) {
                    Log.w(TAG, "Ignoring backup account with an invalid UUID")
                    return 1
                }
                uuid
            }
            XmlTag.FOLDER -> attribute(XmlTag.NAME) ?: return 2
            XmlTag.INCOMING, XmlTag.OUTGOING -> attribute(XmlTag.TYPE)
            else -> null
        }
        if (frame.tag == XmlTag.ROOT) frame.version = version()
        return 0
    }

    private fun effect(op: Int, scope: Any?, field: Int, value: Any?): Any? {
        val tag = roles[field]
        val frame = scope as Frame?
        return when (op) {
            0 -> openFrame(tag)
            1 -> skip()
            2 -> text()
            3 -> {
                val name = required(XmlTag.KEY)
                val text = text()
                val row = checkNotNull(frame)
                val values = row.values ?: linkedMapOf<String, String>().also { row.values = it }
                if (values.putIfAbsent(name, text) != null) Log.w(TAG, "Ignoring duplicate backup setting")
                Unit
            }
            4 -> {
                val row = checkNotNull(frame)
                val fields = row.fields ?: mutableMapOf<XmlTag, Any?>().also { row.fields = it }
                fields[tag] = value
            }
            5 -> append(checkNotNull(frame), checkNotNull(value))
            6 -> {
                val row = checkNotNull(frame)
                val account = value as Account
                val seen = row.seen ?: hashSetOf<String>().also { row.seen = it }
                if (seen.add(account.uuid)) append(row, account)
                else Log.w(TAG, "Ignoring duplicate backup account")
                Unit
            }
            7 -> checkNotNull(frame).let { materialize(tag, it.header, it.version, it.fields.orEmpty(), it.values, it.children.orEmpty()) }
            8 -> Log.w(TAG, "More than one '${tag.wire}' element!")
            9 -> fail("Missing '${XmlTag.ROOT.wire}' element")
            else -> error("Unknown backup parser effect")
        }.let { if (it === Unit) null else it }
    }

    private fun append(frame: Frame, value: Any) {
        (frame.children ?: mutableListOf<Any>().also { frame.children = it }).add(value)
    }

    private fun version(): Int {
        val format = required(XmlTag.FORMAT)
        val parsed = format.toIntOrNull() ?: fail("Invalid file format version: $format")
        if (parsed != BackupWire.file.getValue("format").toInt()) fail("Unsupported file format version: $parsed")
        val value = required(XmlTag.VERSION)
        return value.toIntOrNull()?.takeIf { it >= BackupWire.file.getValue("minContent").toInt() }
            ?: fail("Invalid content version: $value")
    }

    @Suppress("UNCHECKED_CAST")
    private fun materialize(
        tag: XmlTag,
        attribute: String?,
        version: Int,
        fields: Map<XmlTag, Any?>,
        values: SettingsMap?,
        children: List<Any>,
    ): Any? {
        fun string(key: XmlTag) = fields[key] as String?
        fun settings(key: XmlTag) = fields[key] as SettingsMap?
        return when (tag) {
            XmlTag.ROOT -> Contents(version, settings(XmlTag.GLOBAL), (fields[XmlTag.ACCOUNTS] as List<Account>?).orEmpty())
            XmlTag.GLOBAL, XmlTag.SETTINGS, XmlTag.EXTRA -> values
            XmlTag.ACCOUNTS, XmlTag.IDENTITIES, XmlTag.FOLDERS -> children
            XmlTag.FOLDER -> Folder(attribute!!, values)
            XmlTag.ACCOUNT -> Account(
                attribute!!, string(XmlTag.NAME) ?: attribute, fields[XmlTag.INCOMING] as Server?,
                fields[XmlTag.OUTGOING] as Server?, settings(XmlTag.SETTINGS),
                fields[XmlTag.IDENTITIES] as List<Identity>?, fields[XmlTag.FOLDERS] as List<Folder>?,
                string(XmlTag.AVATAR),
            )
            XmlTag.IDENTITY -> Identity(
                string(XmlTag.NAME), string(XmlTag.EMAIL), string(XmlTag.DESCRIPTION), settings(XmlTag.SETTINGS),
            )
            XmlTag.INCOMING, XmlTag.OUTGOING -> Server(
                attribute, string(XmlTag.HOST), string(XmlTag.PORT), string(XmlTag.SECURITY), string(XmlTag.AUTH),
                string(XmlTag.USERNAME), string(XmlTag.PASSWORD), string(XmlTag.ALIAS), settings(XmlTag.EXTRA),
            )
            else -> error("Unexpected backup container")
        }
    }

    private fun text(): String = if (parser.next() == XmlPullParser.TEXT) parser.text else ""
    private fun attribute(key: XmlTag): String? = parser.getAttributeValue(null, key.wire)
    private fun required(key: XmlTag): String = attribute(key) ?: fail("Missing '${key.wire}' attribute")

    private fun openFrame(tag: XmlTag): Frame {
        require(parser.eventType == XmlPullParser.START_TAG)
        return Frame(tag, parser.name, parser.depth)
    }

    private fun skip() {
        Log.d(TAG, "Skipping an unsupported backup element")
        require(parser.eventType == XmlPullParser.START_TAG)
        val name = parser.name
        val depth = parser.depth
        while (advance(name, depth, includeTag = false) != -2) Unit
    }

    private fun fail(message: String): Nothing = throw SettingsParserException(message)

    companion object {
        // The native FRAMING table's stable order, independent of Kotlin enum ordinals.
        private val roles = BackupWire.names.keys.map { XmlTag.valueOf(it) }
        private val tags = roles.mapIndexed { index, tag -> tag.wire to index }.toMap()
    }
}
