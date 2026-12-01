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
