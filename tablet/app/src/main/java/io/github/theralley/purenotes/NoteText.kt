package io.github.theralley.purenotes

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater

/**
 * Reads a note's text out of its CloudKit `TextDataEncrypted` field.
 *
 * On the web that field is base64 of a zlib (or, from devices, gzip) compressed protobuf. The text
 * itself sits at field 2 → 3 → 2. Only that path is read here; the rest (edit history, styles) is
 * skipped.
 */
object NoteText {

    class ParseException(message: String) : Exception(message)

    fun decode(packed: String): String {
        val raw = try {
            Base64.getDecoder().decode(packed)
        } catch (e: IllegalArgumentException) {
            throw ParseException("not base64")
        }
        val data = inflate(raw)
        return String(field(field(field(data, 2), 3), 2), Charsets.UTF_8)
    }

    /**
     * One line of a note with its paragraph style. Kinds are Notes' own numbers: 0 title,
     * 1 heading, 2 subheading, 3 body, 4 monospaced, 100 dashed list, 101 bulleted list,
     * 102 numbered list, 103 checklist.
     */
    data class Line(val text: String, val kind: Int, val checked: Boolean = false, val indent: Int = 0)

    const val TITLE = 0
    const val HEADING = 1
    const val SUBHEADING = 2
    const val BODY = 3
    const val MONO = 4
    const val DASHED = 100
    const val BULLETED = 101
    const val NUMBERED = 102
    const val CHECKLIST = 103

    /**
     * The note's lines with their styles. Styles come as runs over the text in UTF-16 units
     * (note field 5: 1 length, 2 paragraph style {1 kind, 4 indent, 5 checklist {1 id, 2 done}}),
     * and a line takes the style on its last character, its newline.
     */
    fun decodeLines(packed: String): List<Line> {
        val raw = try {
            Base64.getDecoder().decode(packed)
        } catch (e: IllegalArgumentException) {
            throw ParseException("not base64")
        }
        val note = field(field(inflate(raw), 2), 3)
        val text = String(field(note, 2), Charsets.UTF_8)
        // One entry per UTF-16 unit: the paragraph style there, or null for none.
        val styles = arrayOfNulls<IntArray>(text.length) // [kind, done, indent]
        var at = 0
        for (run in all(note, 5)) {
            val fields = fields(run)
            val len = (fields.firstOrNull { it.number == 1 }?.varint ?: 0L).toInt()
            val ps = fields.firstOrNull { it.number == 2 && it.bytes != null }?.bytes
            var style: IntArray? = null
            if (ps != null) {
                val pf = fields(ps)
                val kind = pf.firstOrNull { it.number == 1 }?.varint?.toInt() ?: BODY
                val indent = pf.firstOrNull { it.number == 4 }?.varint?.toInt() ?: 0
                val check = pf.firstOrNull { it.number == 5 && it.bytes != null }?.bytes
                val done = check?.let { c -> fields(c).firstOrNull { it.number == 2 }?.varint?.toInt() } ?: 0
                style = intArrayOf(kind, done, indent)
            }
            for (i in at until minOf(at + len, text.length)) styles[i] = style
            at += len
        }
        val out = mutableListOf<Line>()
        var start = 0
        while (start < text.length) {
            val nl = text.indexOf('\n', start)
            val end = if (nl < 0) text.length else nl
            val last = if (nl < 0) end - 1 else nl
            val s = if (last in styles.indices) styles[last] else null
            out.add(Line(text.substring(start, end), s?.get(0) ?: BODY, s != null && s[0] == CHECKLIST && s[1] != 0, s?.get(2) ?: 0))
            start = end + 1
        }
        return out
    }

    private class Field(val number: Int, val varint: Long?, val bytes: ByteArray?)

    private fun fields(data: ByteArray): List<Field> {
        val out = mutableListOf<Field>()
        var at = 0
        while (at < data.size) {
            val (key, next) = readVarint(data, at)
            at = next
            val number = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                0 -> { val (v, n) = readVarint(data, at); at = n; out.add(Field(number, v, null)) }
                1 -> at += 8
                2 -> {
                    val (len, afterLen) = readVarint(data, at)
                    if (len < 0 || afterLen + len > data.size) throw ParseException("field runs past the end")
                    val end = afterLen + len.toInt()
                    out.add(Field(number, null, data.copyOfRange(afterLen, end)))
                    at = end
                }
                5 -> at += 4
                else -> throw ParseException("unknown wire type")
            }
        }
        return out
    }

    private fun all(data: ByteArray, wanted: Int): List<ByteArray> =
        fields(data).filter { it.number == wanted && it.bytes != null }.map { it.bytes!! }

    /** A plain base64 text field, such as `TitleEncrypted`. */
    fun decodePlain(value: String?): String? {
        if (value == null) return null
        return try {
            String(Base64.getDecoder().decode(value), Charsets.UTF_8)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private fun inflate(raw: ByteArray): ByteArray {
        if (raw.size >= 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()) {
            return GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() }
        }
        val inflater = Inflater()
        try {
            inflater.setInput(raw)
            val out = ByteArrayOutputStream(raw.size * 4)
            val buf = ByteArray(16 * 1024)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    throw ParseException("truncated")
                }
                out.write(buf, 0, n)
                if (out.size() > MAX_SIZE) throw ParseException("too large")
            }
            return out.toByteArray()
        } catch (e: java.util.zip.DataFormatException) {
            throw ParseException("not zlib")
        } finally {
            inflater.end()
        }
    }

    private fun readVarint(data: ByteArray, start: Int): Pair<Long, Int> {
        var value = 0L
        var shift = 0
        var at = start
        while (true) {
            if (at >= data.size) throw ParseException("varint runs past the end")
            val b = data[at].toInt() and 0xff
            at++
            value = value or ((b and 0x7f).toLong() shl shift)
            if (b and 0x80 == 0) return value to at
            shift += 7
            if (shift > 63) throw ParseException("varint too long")
        }
    }

    /** The first length-delimited field [wanted] in [data]. */
    fun field(data: ByteArray, wanted: Int): ByteArray {
        var at = 0
        while (at < data.size) {
            val (key, next) = readVarint(data, at)
            at = next
            val number = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                0 -> at = readVarint(data, at).second
                1 -> at += 8
                2 -> {
                    val (len, afterLen) = readVarint(data, at)
                    if (len < 0 || afterLen + len > data.size) throw ParseException("field runs past the end")
                    val end = afterLen + len.toInt()
                    if (number == wanted) return data.copyOfRange(afterLen, end)
                    at = end
                }
                5 -> at += 4
                else -> throw ParseException("unknown wire type")
            }
        }
        throw ParseException("field $wanted not found")
    }

    private const val MAX_SIZE = 64 * 1024 * 1024
}
