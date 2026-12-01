package io.github.theralley.purenotes

import io.github.theralley.purenotes.Proto.allBytes
import io.github.theralley.purenotes.Proto.bytes
import io.github.theralley.purenotes.Proto.int
import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream

/**
 * Everything a note shows, read from its `TextDataEncrypted`: each line's paragraph style and
 * the character formatting, links and attachments inside it.
 *
 * Field numbers (Notes' own protobuf): an attribute run is 1 length, 2 paragraph style, 3 font,
 * 5 font weight (1 bold, 2 italic, 3 both), 6 underline, 7 strikethrough, 9 link, 12 attachment
 * {1 id, 2 type}. A paragraph style is 1 kind, 4 indent, 5 checklist {2 done}, 8 block quote.
 */
object RichText {

    data class Span(
        val start: Int,
        val end: Int,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
        val strike: Boolean = false,
        val link: String? = null,
    )

    data class Attachment(val id: String, val uti: String)

    data class Line(
        val text: String,
        val kind: Int,
        val checked: Boolean = false,
        val indent: Int = 0,
        val quote: Boolean = false,
        val spans: List<Span> = emptyList(),
        /** Attachments by their offset in [text], where the text holds U+FFFC. */
        val attachments: Map<Int, Attachment> = emptyMap(),
    )

    /**
     * The lines under the title. The title is the first line; attachments placed on it (a note
     * that is only a scan) stay, as a line of their own.
     */
    fun body(lines: List<Line>): List<Line> {
        val first = lines.firstOrNull() ?: return emptyList()
        val rest = lines.drop(1).dropLastWhile { it.text.isBlank() }
        if (first.attachments.isEmpty()) return rest
        val atts = first.attachments.entries.sortedBy { it.key }
        val kept = Line(OBJECT.toString().repeat(atts.size), NoteText.BODY,
            attachments = atts.mapIndexed { i, e -> i to e.value }.toMap())
        return listOf(kept) + rest
    }

    const val OBJECT = '￼'

    private class Attr(
        val bold: Boolean, val italic: Boolean, val underline: Boolean, val strike: Boolean,
        val link: String?, val attachment: Attachment?,
    )

    private class Para(val kind: Int, val done: Boolean, val indent: Int, val quote: Boolean)

    fun decode(packed: String): List<Line> {
        val note = Proto.field(Proto.field(Proto.unpack(packed), 2), 3)
        val text = String(Proto.field(note, 2), Charsets.UTF_8)
        val attrs = arrayOfNulls<Attr>(text.length)
        val paras = arrayOfNulls<Para>(text.length)
        var at = 0
        for (run in Proto.all(note, 5)) {
            val f = Proto.fields(run)
            val len = (f.int(1) ?: 0L).toInt()
            var para: Para? = null
            f.bytes(2)?.let { ps ->
                val p = Proto.fields(ps)
                val done = p.bytes(5)?.let { Proto.fields(it).int(2) } ?: 0L
                para = Para((p.int(1) ?: NoteText.BODY.toLong()).toInt(), done != 0L, (p.int(4) ?: 0L).toInt(), (p.int(8) ?: 0L) != 0L)
            }
            val weight = f.int(5) ?: 0L
            val attachment = f.bytes(12)?.let { a ->
                val af = Proto.fields(a)
                val id = af.bytes(1)?.toString(Charsets.UTF_8)
                if (id != null) Attachment(id, af.bytes(2)?.toString(Charsets.UTF_8) ?: "") else null
            }
            val attr = Attr(
                bold = weight == 1L || weight == 3L,
                italic = weight == 2L || weight == 3L,
                underline = (f.int(6) ?: 0L) != 0L,
                strike = (f.int(7) ?: 0L) != 0L,
                link = f.bytes(9)?.toString(Charsets.UTF_8),
                attachment = attachment,
            )
            for (i in at until minOf(at + len, text.length)) {
                attrs[i] = attr
                paras[i] = para
            }
            at += len
        }

        val out = ArrayList<Line>()
        var start = 0
        while (start <= text.length) {
            val nl = text.indexOf('\n', start)
            if (nl < 0 && start == text.length) break
            val end = if (nl < 0) text.length else nl
            val last = if (nl < 0) end - 1 else nl
            val p = if (last in paras.indices) paras[last] else null
            val spans = ArrayList<Span>()
            val atts = HashMap<Int, Attachment>()
            var i = start
            while (i < end) {
                val a = attrs[i]
                var j = i + 1
                while (j < end && attrs[j] === a) j++
                if (a != null) {
                    if (a.bold || a.italic || a.underline || a.strike || a.link != null) {
                        spans.add(Span(i - start, j - start, a.bold, a.italic, a.underline, a.strike, a.link))
                    }
                    if (a.attachment != null) {
                        for (k in i until j) if (text[k] == OBJECT) atts[k - start] = a.attachment
                    }
                }
                i = j
            }
            out.add(
                Line(
                    text.substring(start, end),
                    p?.kind ?: NoteText.BODY,
                    p != null && p.kind == NoteText.CHECKLIST && p.done,
                    p?.indent ?: 0,
                    p?.quote ?: false,
                    spans,
                    atts,
                )
            )
            if (nl < 0) break
            start = nl + 1
        }
        return out
    }
}

/**
 * A table attachment's cells, from its `MergeableDataEncrypted` (a CRDT document). Rows and
 * columns are ordered sets of uuids; the cells are a dictionary of columns, each a dictionary of
 * rows, each a note whose text is the cell.
 */
object TableData {

    fun decode(packed: String): List<List<String>> {
        val data = Proto.fields(Proto.field(Proto.field(Proto.unpack(packed), 2), 3))
        val entries = data.allBytes(3).map { Proto.fields(it) }
        val keys = data.allBytes(4).map { it.toString(Charsets.UTF_8) }
        val types = data.allBytes(5).map { it.toString(Charsets.UTF_8) }
        val uuids = data.allBytes(6)

        fun objectIndex(id: ByteArray) = Proto.fields(id).int(6)?.toInt() ?: -1
        fun entry(id: ByteArray?) = id?.let { entries.getOrNull(objectIndex(it)) }
        /** A uuid reference: a map whose first value is the uuid's index. */
        fun uuidOf(e: List<Proto.F>?): Long? {
            val map = e?.bytes(13) ?: return null
            val first = Proto.fields(map).allBytes(3).firstOrNull() ?: return null
            return Proto.fields(first).bytes(2)?.let { Proto.fields(it).int(2) }
        }
        fun ordered(e: List<Proto.F>?): Pair<Map<Long, Int>, Int> {
            val set = e?.bytes(16)?.let { Proto.fields(it) } ?: return emptyMap<Long, Int>() to 0
            val ordering = set.bytes(1)?.let { Proto.fields(it) } ?: return emptyMap<Long, Int>() to 0
            val index = HashMap<Long, Int>()
            var n = 0
            ordering.bytes(1)?.let { Proto.fields(it).allBytes(2) }?.forEach { a ->
                val uuid = Proto.fields(a).bytes(2) ?: return@forEach
                val k = uuids.indexOfFirst { it.contentEquals(uuid) }
                if (k >= 0) index[k.toLong()] = n
                n++
            }
            ordering.bytes(2)?.let { Proto.fields(it).allBytes(1) }?.forEach { el ->
                val f = Proto.fields(el)
                val from = uuidOf(entry(f.bytes(1)))
                val to = uuidOf(entry(f.bytes(2)))
                if (from != null && to != null) index[from]?.let { index[to] = it }
            }
            return index to n
        }

        val root = entries.mapNotNull { it.bytes(13)?.let { m -> Proto.fields(m) } }
            .firstOrNull { types.getOrNull((it.int(1) ?: -1L).toInt()) == "com.apple.notes.ICTable" }
            ?: throw IllegalArgumentException("not a table")
        var rows: Pair<Map<Long, Int>, Int> = emptyMap<Long, Int>() to 0
        var cols: Pair<Map<Long, Int>, Int> = emptyMap<Long, Int>() to 0
        var cells: List<Proto.F>? = null
        for (me in root.allBytes(3)) {
            val f = Proto.fields(me)
            val target = entry(f.bytes(2))
            when (keys.getOrNull((f.int(1) ?: -1L).toInt())) {
                "crRows" -> rows = ordered(target)
                "crColumns" -> cols = ordered(target)
                "cellColumns" -> cells = target
            }
        }
        require(rows.second in 1..500 && cols.second in 1..100) { "table out of range" }
        val grid = List(rows.second) { MutableList(cols.second) { "" } }
        cells?.bytes(6)?.let { Proto.fields(it).allBytes(1) }?.forEach { column ->
            val cf = Proto.fields(column)
            val c = uuidOf(entry(cf.bytes(1)))?.let { cols.first[it] } ?: return@forEach
            entry(cf.bytes(2))?.bytes(6)?.let { Proto.fields(it).allBytes(1) }?.forEach { row ->
                val rf = Proto.fields(row)
                val r = uuidOf(entry(rf.bytes(1)))?.let { rows.first[it] } ?: return@forEach
                val text = entry(rf.bytes(2))?.bytes(10)?.let { Proto.fields(it).bytes(2) }
                if (text != null) grid[r][c] = String(text, Charsets.UTF_8).trimEnd('\n')
            }
        }
        // Rows and columns with nothing in them at the end are left over from editing.
        return trim(grid)
    }

    fun trim(grid: List<List<String>>): List<List<String>> {
        val rowsUsed = grid.indexOfLast { r -> r.any { it.isNotBlank() } } + 1
        val width = grid.maxOfOrNull { it.size } ?: 0
        val colsUsed = (0 until width).lastOrNull { c -> grid.any { it.getOrElse(c) { "" }.isNotBlank() } }?.plus(1) ?: 0
        return grid.take(rowsUsed).map { it.take(colsUsed) }
    }
}

/** Just enough protobuf for reading. */
object Proto {
    class F(val number: Int, val int: Long?, val bytes: ByteArray?)

    fun List<F>.int(n: Int): Long? = firstOrNull { it.number == n && it.int != null }?.int
    fun List<F>.bytes(n: Int): ByteArray? = firstOrNull { it.number == n && it.bytes != null }?.bytes
    fun List<F>.allBytes(n: Int): List<ByteArray> = filter { it.number == n && it.bytes != null }.map { it.bytes!! }

    fun unpack(packed: String): ByteArray {
        val raw = Base64.getDecoder().decode(packed)
        val stream = if (raw.size >= 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()) {
            GZIPInputStream(ByteArrayInputStream(raw))
        } else {
            InflaterInputStream(ByteArrayInputStream(raw))
        }
        return stream.use { s ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = s.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > 64 * 1024 * 1024) throw IllegalArgumentException("too large")
            }
            out.toByteArray()
        }
    }

    private fun varint(d: ByteArray, start: Int): Pair<Long, Int> {
        var v = 0L
        var shift = 0
        var at = start
        while (true) {
            require(at < d.size) { "varint runs past the end" }
            val b = d[at].toInt() and 0xff
            at++
            v = v or ((b and 0x7f).toLong() shl shift)
            if (b and 0x80 == 0) return v to at
            shift += 7
            require(shift <= 63) { "varint too long" }
        }
    }

    fun fields(d: ByteArray): List<F> {
        val out = ArrayList<F>()
        var at = 0
        while (at < d.size) {
            val (key, next) = varint(d, at)
            at = next
            val n = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                0 -> varint(d, at).let { (v, a) -> at = a; out.add(F(n, v, null)) }
                1 -> at += 8
                2 -> {
                    val (len, a) = varint(d, at)
                    require(len >= 0 && a + len <= d.size) { "field runs past the end" }
                    out.add(F(n, null, d.copyOfRange(a, a + len.toInt())))
                    at = a + len.toInt()
                }
                5 -> at += 4
                else -> throw IllegalArgumentException("unknown wire type")
            }
        }
        return out
    }

    fun field(d: ByteArray, n: Int): ByteArray = fields(d).bytes(n) ?: throw IllegalArgumentException("field $n missing")
    fun all(d: ByteArray, n: Int): List<ByteArray> = fields(d).allBytes(n)
}
