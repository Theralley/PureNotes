package io.github.theralley.purenotes

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Base64
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater

/**
 * A note's text with its edit history, read and changed the way iCloud's web app does.
 *
 * A port of `notes_doc.py` in the private ICLOUD-SDK (the code that has written real notes
 * since 2026-11-23), kept line for line so the two agree byte for byte: the unit tests replay
 * vectors the Python code produced. Every rule there is here for a reason a device taught it
 * (a Mac that duplicated a note, a tick that did not stick).
 *
 * The SDK writes title, body and checklist lines. This port also writes headings, lists,
 * monospaced lines, indents and block quotes, and keeps the character formatting (bold, a link,
 * a font) of the text it keeps. On a note the SDK can change, both still write the same bytes.
 * A note holding anything else (an attachment, a table, a style no one has seen) reads with
 * [readOnly] set, and is never changed.
 */
class NoteDoc private constructor(
    val text: String,
    internal val pieces: List<Piece>,
    internal val clocks: List<Pair<String, List<Long>>>,
    internal val runs: List<Run>,
    private val head: LongArray,
) {
    /** Why this note may not be changed here, or null when it may. */
    var readOnly: String? = null
        private set

    /** A line. [indent] is the list level; [quote] a block quote, as Notes draws them. */
    data class Paragraph(
        val text: String,
        val kind: String = "body",
        val checked: Boolean = false,
        val indent: Int = 0,
        val quote: Boolean = false,
        /** Each character's format; empty when the whole line is plain. */
        val format: List<Fmt> = emptyList(),
    ) {
        fun fmt(i: Int): Fmt = format.getOrNull(i) ?: Fmt.PLAIN
    }

    /** A character's format as the editor sees it: bold, italic, underline, strikethrough, link. */
    data class Fmt(
        val bold: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
        val strike: Boolean = false,
        val link: String? = null,
    ) {
        companion object {
            val PLAIN = Fmt()

            /** A line's formats, stored as empty when every character is plain. */
            fun of(list: List<Fmt>): List<Fmt> = if (list.all { it == PLAIN }) emptyList() else list.toList()
        }
    }

    class ParseError(message: String) : Exception(message)
    class ReadOnly(message: String) : Exception(message)

    internal data class Piece(
        val replica: Int,
        val clock: Long,
        val length: Int,
        val ts: Pair<Int, Long>,
        val dead: Boolean,
        val new: Boolean = false,
        val old: Int = -1,
    ) {
        val marker get() = replica == 0
    }

    /** A paragraph style. [checklist] is the item's 16-byte id in lowercase hex. */
    internal data class Style(
        val kind: Int?,
        val checklist: String? = null,
        val done: Boolean = false,
        val direction: Long? = null,
        /** Field 2 when it is not the natural alignment (4). */
        val align: Long? = null,
        /** Field 4, the list level, when not 0. */
        val indent: Long? = null,
        /** Field 7, a numbered item's number. */
        val start: Long? = null,
        /** Field 8, a block quote, when not 0. */
        val quote: Long? = null,
    ) {
        fun kindName(): String = when {
            kind == TITLE -> "title"
            kind == null || kind == BODY -> "body"
            kind == CHECK -> if (checklist != null) "checklist" else "other"
            else -> KIND_NAMES[kind] ?: "other"
        }
    }

    /** A run of characters with one paragraph style and one character format. */
    internal data class Run(val length: Int, val style: Style?, val marks: Marks? = null)

    /**
     * A run's character format as Notes wrote it (font 3, weight 5, underline 6, strikethrough
     * 7, link 9), kept as bytes and written back unchanged on the characters it covered.
     */
    internal class Marks(val raw: ByteArray) {
        override fun equals(other: Any?) = other is Marks && raw.contentEquals(other.raw)
        override fun hashCode() = raw.contentHashCode()
    }

    private var stylesCache: Array<Style?>? = null

    private fun styleAt(): Array<Style?> {
        stylesCache?.let { return it }
        val out = ArrayList<Style?>()
        for (run in runs) repeat(run.length) { out.add(run.style) }
        return out.toTypedArray().also { stylesCache = it }
    }

    /** The note's lines with their kind. A line's style is the one on its last character. */
    fun paragraphs(): List<Paragraph> {
        val styles = styleAt()
        val out = ArrayList<Paragraph>()
        var at = 0
        val lines = text.split("\n").toMutableList()
        if (text.endsWith("\n")) lines.removeAt(lines.size - 1)
        val marks = marksAt()
        val seen = HashMap<Marks?, Fmt>()
        for ((i, line) in lines.withIndex()) {
            val format = Fmt.of(List(line.length) { k -> seen.getOrPut(marks.getOrNull(at + k)) { fmtOf(marks.getOrNull(at + k)) } })
            val size = line.length + if (i < lines.size - 1 || text.endsWith("\n")) 1 else 0
            val last = at + size - 1
            val style = if (last >= 0 && last < styles.size) styles[last] else null
            val kind = style?.kindName() ?: "body"
            out.add(
                Paragraph(
                    line, kind, style != null && kind == "checklist" && style.done,
                    (style?.indent ?: 0L).toInt(), (style?.quote ?: 0L) != 0L, format,
                )
            )
            at += size
        }
        return out
    }

    private fun marksAt(): List<Marks?> {
        val out = ArrayList<Marks?>()
        for (run in runs) repeat(run.length) { out.add(run.marks) }
        return out
    }

    private fun lineStyles(): List<Style?> {
        val styles = styleAt()
        val out = ArrayList<Style?>()
        var at = 0
        for (p in paragraphs()) {
            val last = at + p.text.length
            out.add(if (last < styles.size) styles[last] else styles.lastOrNull())
            at = last + 1
        }
        return out
    }

    // --- writing -----------------------------------------------------------------------------

    /**
     * This note with [target] as its lines, changed as the web app changes a note. The title line
     * must stay as it is. Throws [ReadOnly], or IllegalArgumentException for a bad target.
     */
    fun edit(target: List<Paragraph>, replica: ByteArray, newId: () -> ByteArray = ::randomId): NoteDoc {
        readOnly?.let { throw ReadOnly(it) }
        require(replica.size == 16) { "replica must be 16 bytes" }
        checkTarget(target)
        require(target.sumOf { it.text.length + 1 } <= MAX_UNITS) { "the changed note would be too long" }
        val old = paragraphs()
        // A first line that is a checklist item keeps its tick as it is; any other first line is
        // compared without one, as the SDK compares it.
        require(old.isNotEmpty() && target[0] == (if (old[0].kind == "checklist") old[0] else old[0].copy(checked = false))) {
            "the title line must stay exactly as it is"
        }
        val newText = target.joinToString("") { it.text + "\n" }
        val me = hex(replica)

        var r = clocks.indexOfFirst { it.first == me } + 1
        val clocks = clocks.map { it.first to it.second.toMutableList() }.toMutableList()
        var base = pieces.toList()
        if (r == 0) {
            // Apple keeps the writers sorted by id, and a piece names its writer by its place in
            // that list. A new writer goes in its sorted place and every later writer moves up one.
            val at = clocks.count { it.first < me }
            clocks.add(at, me to mutableListOf(0L, 0L))
            r = at + 1
            val up = { w: Int -> if (w > at) w + 1 else w }
            base = base.map { p ->
                if (p.marker) p else p.copy(replica = up(p.replica), ts = up(p.ts.first) to p.ts.second)
            }
        }
        var nextChar = (base.filter { !it.marker }.map { it.clock + it.length } +
            clocks.filter { it.second.isNotEmpty() }.map { it.second[0] } + listOf(0L)).max()
        val stamp = 1 + (base.filter { !it.marker }.map { it.ts.second } +
            clocks.filter { it.second.size > 1 }.map { it.second[1] - 1 } + listOf(0L)).max()

        // 1. The text: tombstone what goes, splice in what comes, keep every id.
        val (deleted, inserts) = plan(text, newText, rich = runs.any { it.marks != null })
        val out = ArrayList<Piece>()
        fun addInserts(at: Int) {
            val chunks = inserts.remove(at) ?: return
            for (chunk in chunks) {
                val n = chunk.length
                out.add(Piece(r, nextChar, n, r to 0L, false, new = true))
                nextChar += n
            }
        }
        var off = 0
        for (piece in base) {
            if (piece.marker) {
                out.add(piece)
                if (piece.clock == 0L) addInserts(0)
                continue
            }
            if (piece.dead) {
                out.add(piece)
                continue
            }
            val cuts = sortedSetOf(0, piece.length).apply {
                for (k in deleted.edges()) if (off < k && k < off + piece.length) add(k - off)
                for (k in inserts.keys) if (off < k && k < off + piece.length) add(k - off)
            }.toList()
            for (w in 0 until cuts.size - 1) {
                val a = cuts[w]
                val b = cuts[w + 1]
                val gone = deleted.contains(off + a)
                out.add(
                    piece.copy(
                        clock = piece.clock + a,
                        length = b - a,
                        dead = gone,
                        old = if (gone) -1 else off + a,
                        ts = if (gone) r to stamp else piece.ts,
                    )
                )
                addInserts(off + b)
            }
            off += piece.length
        }
        require(inserts.isEmpty()) { "an insertion found no place in the text" }

        // 2. Styles: one run per line, title lines merged. A line still there keeps its checklist
        //    id and what a device set in field 3.
        val was = lineStyles()
        val styles = ArrayList<Style?>()
        for ((k, pair) in target.zip(matchLines(old, target)).withIndex()) {
            val (p, i) = pair
            val before = if (i != null) was[i] else null
            if (k == 0 && (p.kind != "title" || p.indent != 0 || p.quote)) {
                // A first line styled as something else than a plain title (a heading, plain
                // text, an indented title): the SDK never writes one, and this app leaves its
                // style exactly as it is.
                styles.add(was[0])
                continue
            }
            val way = before?.direction
            val align = before?.align
            val uid = if (before != null && before.kind == CHECK) before.checklist else null
            val indent = p.indent.toLong().takeIf { it != 0L }
            val quote = if (p.quote) 1L else null
            styles.add(
                when (p.kind) {
                    "title" -> Style(TITLE, direction = way, align = align)
                    "checklist" -> Style(
                        CHECK, uid ?: hex(newId()), p.checked, way, align, indent,
                        before?.start?.takeIf { before.kind == CHECK }, quote,
                    )
                    else -> {
                        val code = KIND_CODES.getValue(p.kind)
                        Style(
                            code, direction = way, align = align, indent = indent,
                            start = before?.start?.takeIf { before.kind == code }, quote = quote,
                        )
                    }
                }
            )
        }
        // Each kept character keeps its format; typed characters have none.
        val oldMarks = marksAt()
        val newMarks = ArrayList<Marks?>(newText.length)
        for (p in out) {
            if (p.marker || p.dead) continue
            repeat(p.length) { k -> newMarks.add(if (p.new) null else oldMarks.getOrNull(p.old + k)) }
        }
        require(newMarks.size == newText.length) { "the text and its format do not line up" }
        // A character whose format the person changed (or typed with a format) gets its new
        // format; the font and anything else Notes wrote on it stay.
        run {
            val seen = HashMap<Marks?, Fmt>()
            var q = 0
            for (p in target) {
                for (k in p.text.indices) {
                    val want = p.fmt(k)
                    val base = newMarks[q + k]
                    if (seen.getOrPut(base) { fmtOf(base) } != want) newMarks[q + k] = marksFor(base, want)
                }
                q += p.text.length + 1
            }
        }
        val runs = ArrayList<Run>()
        var pos = 0
        for ((p, s) in target.zip(styles)) {
            val end = pos + p.text.length + 1
            var a = pos
            while (a < end) {
                var b = a + 1
                while (b < end && newMarks[b] == newMarks[a]) b++
                val m = newMarks[a]
                val last = runs.lastOrNull()
                if (last != null && a == pos && s?.kind == TITLE && last.style == s && last.marks == m) {
                    runs[runs.size - 1] = last.copy(length = last.length + (b - a))
                } else {
                    runs.add(Run(b - a, s, m))
                }
                a = b
            }
            pos = end
        }

        // 3. Every kept character whose line style changed gets this writer's newer timestamp.
        val newStyles = ArrayList<Style?>()
        for (run in runs) repeat(run.length) { newStyles.add(run.style) }
        val restamped = restamp(out, styleAt(), newStyles, oldMarks, newMarks, r to stamp)
        val usedStamp = if (restamped.any { it.ts == (r to stamp) }) 1 else 0
        val mine = clocks[r - 1].second + listOf(0L, 0L)
        clocks[r - 1] = me to mutableListOf(maxOf(nextChar, mine[0]), maxOf(stamp + usedStamp, mine[1]))

        val result = NoteDoc(newText, merge(restamped), clocks, runs, head)
        checkIds(result.pieces)
        val check = parse(result.encode())
        require(check.paragraphs() == target && check.readOnly == null) {
            "the changed note did not read back as intended"
        }
        val oldIds = ownedIds(this)
        val newIds = ownedIds(check)
        val known = oldIds.associate { (it.first to it.second) to it.third }
        val kept = newIds.filter { (it.first to it.second) in known }.map { it.first to it.second }
        require(
            kept == oldIds.map { it.first to it.second } &&
                newIds.none { (it.first to it.second) in known && known.getValue(it.first to it.second) && !it.third } &&
                newIds.none { (it.first to it.second) !in known && it.first != me }
        ) { "the changed note did not keep every character's writer" }
        return check
    }

    /** The `TextDataEncrypted` value, packed with zlib as the web app packs it. */
    fun encode(): String {
        val deflater = Deflater()
        try {
            deflater.setInput(encodeRaw())
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            while (!deflater.finished()) out.write(buf, 0, deflater.deflate(buf))
            return Base64.getEncoder().encodeToString(out.toByteArray())
        } finally {
            deflater.end()
        }
    }

    /** The uncompressed protobuf, what the tests compare. */
    fun encodeRaw(): ByteArray {
        val note = Buf().sub(2, text.toByteArray(Charsets.UTF_8))
        for ((i, p) in pieces.withIndex()) {
            val body = Buf().sub(1, char(p.replica.toLong(), p.clock)).int(2, p.length.toLong())
                .sub(3, char(p.ts.first.toLong(), p.ts.second))
            if (p.dead) body.int(4, 1)
            if (i + 1 < pieces.size) body.int(5, (i + 1).toLong())
            note.sub(3, body.bytes())
        }
        val entries = Buf()
        for ((uid, counters) in clocks) {
            val e = Buf().sub(1, unhex(uid))
            for (c in counters) e.sub(2, Buf().int(1, c).bytes())
            entries.sub(1, e.bytes())
        }
        note.sub(4, entries.bytes())
        for (r in runs) {
            val run = Buf().int(1, r.length.toLong())
            val style = r.style
            if (style != null) {
                val ps = Buf()
                if (style.kind != null) ps.int(1, style.kind.toLong())
                ps.int(2, style.align ?: NATURAL.toLong())
                if (style.direction != null) ps.int(3, style.direction)
                if (style.indent != null) ps.int(4, style.indent)
                if (style.checklist != null) {
                    ps.sub(5, Buf().sub(1, unhex(style.checklist)).int(2, if (style.done) 1 else 0).bytes())
                }
                if (style.start != null) ps.int(7, style.start)
                if (style.quote != null) ps.int(8, style.quote)
                run.sub(2, ps.bytes())
            }
            if (r.marks != null) run.raw(r.marks.raw)
            note.sub(5, run.bytes())
        }
        val doc = Buf().int(1, head[1]).int(2, head[2]).sub(3, note.bytes())
        return Buf().int(1, head[0]).sub(2, doc.bytes()).bytes()
    }

    companion object {
        const val TITLE = 0
        const val BODY = 3
        const val CHECK = 103
        private const val NATURAL = 4
        private const val END = 0xFFFFFFFFL
        private val RUN_FIELDS = setOf(1, 2, 13)
        private val DATA_DETECTOR = "x-apple-data-detectors:".toByteArray()
        private val STYLE_FIELDS = setOf(1, 2, 3, 4, 5, 7, 8, 9)
        private val MARK_FIELDS = setOf(3, 5, 6, 7, 9)
        private val KIND_NAMES = mapOf(
            1 to "heading", 2 to "subheading", 4 to "mono",
            100 to "dashed", 101 to "bulleted", 102 to "numbered",
        )
        private val KIND_CODES = mapOf("body" to BODY) + KIND_NAMES.entries.associate { it.value to it.key }
        /** The kinds of line written here. */
        val KINDS = setOf("title", "body", "checklist") + KIND_NAMES.values
        private val SUB_FIELDS = setOf(1, 2, 3, 4, 5)
        private val NOTE_FIELDS = setOf(2, 3, 4, 5)
        private const val ATTACHMENT = '￼'
        private const val MAX_UNITS = 300_000
        private const val MAX_DIFF = 250_000
        private const val MAX_INFLATED = 64 * 1024 * 1024

        fun randomId(): ByteArray = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }

        /** Read a `TextDataEncrypted` value. Throws [ParseError], which never quotes the note. */
        fun parse(packed: String): NoteDoc = try {
            val raw = Base64.getDecoder().decode(packed)
            parseRaw(inflate(raw))
        } catch (e: ParseError) {
            throw e
        } catch (e: RuntimeException) {
            throw ParseError("a note's text could not be read")
        } catch (e: CharacterCodingException) {
            throw ParseError("a note's text could not be read")
        } catch (e: java.io.IOException) {
            throw ParseError("a note's text could not be read")
        } catch (e: DataFormatException) {
            throw ParseError("a note's text could not be read")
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
                    if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) throw ParseError("truncated")
                    out.write(buf, 0, n)
                    if (out.size() > MAX_INFLATED) throw ParseError("too large")
                }
                return out.toByteArray()
            } finally {
                inflater.end()
            }
        }

        private fun utf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()

        private fun parseRaw(data: ByteArray): NoteDoc {
            val why = ArrayList<String>()
            val top = fields(data)
            val doc = fields(one(top, 2))
            val note = fields(one(doc, 3))
            if ((numbers(top) - setOf(1, 2)).isNotEmpty() || (numbers(doc) - setOf(1, 2, 3)).isNotEmpty()) {
                why.add("an unknown part around the text")
            }
            if ((numbers(note) - NOTE_FIELDS).isNotEmpty()) why.add("an unknown part of the note (an attachment or a table?)")
            val text = utf8(one(note, 2))
            if (text.length > MAX_UNITS) throw IllegalArgumentException("the note is too long to lay out")
            val head = longArrayOf(intOr(top, 1), intOr(doc, 1), intOr(doc, 2))

            val records = ArrayList<Pair<Piece, List<Long>>>()
            for (rawSub in all(note, 3)) {
                val sub = fields(rawSub)
                if ((numbers(sub) - SUB_FIELDS).isNotEmpty()) why.add("an unknown part of the edit history")
                val (replica, clock) = charId(one(sub, 1))
                val ts = if (has(sub, 3)) charId(one(sub, 3)) else 0L to 0L
                val kids = ints(sub, 5)
                records.add(
                    Piece(toInt(replica), clock, toInt(intOr(sub, 2)), toInt(ts.first) to ts.second, intOr(sub, 4) != 0L) to kids
                )
            }
            val pieces = walk(records, why)

            val clocks = ArrayList<Pair<String, List<Long>>>()
            for (rawClock in all(note, 4)) {
                val wrapper = fields(rawClock)
                if ((numbers(wrapper) - setOf(1)).isNotEmpty()) why.add("an unknown part of the clock")
                for (rawEntry in all(wrapper, 1)) {
                    val entry = fields(rawEntry)
                    val counters = ArrayList<Long>()
                    for (rawCounter in all(entry, 2)) {
                        val counter = fields(rawCounter)
                        if ((numbers(counter) - setOf(1)).isNotEmpty()) why.add("an unknown part of the clock")
                        counters.add(intOr(counter, 1))
                    }
                    if ((numbers(entry) - setOf(1, 2)).isNotEmpty()) why.add("an unknown part of the clock")
                    clocks.add(hex(one(entry, 1)) to counters)
                }
            }
            checkWriters(pieces, clocks, why)

            val runs = ArrayList<Run>()
            for (rawRun in all(note, 5)) {
                val run = fields(rawRun)
                // A data detector's link is Apple's own guess, and is not kept.
                val detected = has(run, 9) && run.count { it.number == 9 } == 1 && one(run, 9).startsWith(DATA_DETECTOR)
                val extra = numbers(run) - RUN_FIELDS
                if ((extra - MARK_FIELDS).isNotEmpty()) why.add("formatting this app does not write")
                var marks: Marks? = null
                val kept = run.filter { it.number in MARK_FIELDS && !(it.number == 9 && detected) }
                if (kept.isNotEmpty()) {
                    val b = Buf()
                    try {
                        for (f in kept) when (f.wire) {
                            0 -> b.int(f.number, f.int)
                            2 -> b.sub(f.number, f.bytes!!)
                            else -> why.add("formatting this app does not write")
                        }
                        marks = Marks(b.bytes())
                    } catch (e: IllegalArgumentException) {
                        why.add("formatting this app does not write")
                    }
                }
                var style: Style? = null
                if (has(run, 2)) {
                    val ps = fields(one(run, 2))
                    if ((numbers(ps) - STYLE_FIELDS).isNotEmpty()) why.add("a paragraph style this app does not write")
                    if (has(ps, 2) && intOr(ps, 2) !in 0L..4L) why.add("a line aligned in a way this app does not know")
                    if (has(ps, 4) && intOr(ps, 4) !in 0L..100L) why.add("an indent this app does not know")
                    var checklist: String? = null
                    var done = false
                    if (has(ps, 5)) {
                        val check = fields(one(ps, 5))
                        if ((numbers(check) - setOf(1, 2)).isNotEmpty()) why.add("a checklist this app does not write")
                        val id = one(check, 1)
                        checklist = hex(id)
                        done = intOr(check, 2) != 0L
                        if (id.size != 16) why.add("a checklist this app does not write")
                    }
                    style = Style(
                        if (has(ps, 1)) toInt(intOr(ps, 1)) else null,
                        checklist,
                        done,
                        if (has(ps, 3)) intOr(ps, 3) else null,
                        if (has(ps, 2)) intOr(ps, 2).takeIf { it != NATURAL.toLong() } else null,
                        if (has(ps, 4)) intOr(ps, 4).takeIf { it != 0L } else null,
                        if (has(ps, 7)) intOr(ps, 7) else null,
                        if (has(ps, 8)) intOr(ps, 8).takeIf { it != 0L } else null,
                    )
                }
                runs.add(Run(toInt(intOr(run, 1)), style, marks))
            }
            if (runs.sumOf { it.length.toLong() } != text.length.toLong()) {
                throw IllegalArgumentException("styles that do not cover the text")
            }
            val result = NoteDoc(text, pieces, clocks, runs, head)
            val live = pieces.filter { !it.dead && !it.marker }.sumOf { it.length.toLong() }
            if (live != text.length.toLong()) why.add("an edit history that does not add up to the text")
            if (ATTACHMENT in text) why.add("an attachment")
            if (result.paragraphs().any { it.kind == "other" }) {
                why.add("a kind of line this app does not write")
            }
            result.readOnly = why.distinct().joinToString("; ").ifEmpty { null }
            return result
        }

        private fun toInt(v: Long): Int {
            if (v < Int.MIN_VALUE || v > Int.MAX_VALUE) throw IllegalArgumentException("number out of range")
            return v.toInt()
        }

        private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
            size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

        private fun checkTarget(target: List<Paragraph>) {
            require(target.isNotEmpty()) { "a note needs at least its title line" }
            for (p in target) {
                require('\n' !in p.text && '\r' !in p.text && ATTACHMENT !in p.text) {
                    "a line may not hold a line break or an attachment"
                }
                // Python's ord(c) < 32 per code point; every such code point is one UTF-16 unit.
                require(p.text.none { it.code < 32 && it != '\t' }) { "a line may not hold control characters" }
                require(p.kind in KINDS) { "a kind of line this app does not write" }
                require(!p.checked || p.kind == "checklist") { "only a checklist line can be ticked" }
                require(p.indent in 0..100) { "an indent out of range" }
                require(p.format.isEmpty() || p.format.size == p.text.length) { "a line's format does not fit its text" }
            }
            for (p in target.drop(1)) require(p.kind != "title" || (p.indent == 0 && !p.quote)) { "a title line has no indent or quote" }
        }

        private fun matchLines(old: List<Paragraph>, target: List<Paragraph>): List<Int?> {
            val out = MutableList<Int?>(target.size) { null }
            val sm = SequenceMatcher(old.map { it.text }, target.map { it.text })
            for (op in sm.opcodes()) {
                if (op.tag == "equal" || op.tag == "replace") {
                    var i = op.i1
                    var j = op.j1
                    while (i < op.i2 && j < op.j2) {
                        out[j] = i
                        i++; j++
                    }
                }
            }
            return out
        }

        private class Ranges(val spans: List<Pair<Int, Int>>) {
            fun edges(): Set<Int> = spans.flatMap { listOf(it.first, it.second) }.toSet()
            fun contains(at: Int) = spans.any { it.first <= at && at < it.second }
        }

        /**
         * What to delete from [old] (UTF-16 ranges) and what to insert where (UTF-16 offsets).
         * Lines are matched first, then characters inside the lines that changed. Diffed by code
         * point and split into lines as Python's `splitlines` does, so the result is the SDK's.
         */
        private fun plan(old: String, new: String, rich: Boolean = false): Pair<Ranges, LinkedHashMap<Int, MutableList<String>>> {
            val deleted = ArrayList<Pair<Int, Int>>()
            val inserts = LinkedHashMap<Int, MutableList<String>>()
            val a = Cps(old)
            val b = Cps(new)
            val aLines = splitLines(a)
            val bLines = splitLines(b)
            val aAt = offsets(aLines)
            val bAt = offsets(bLines)

            fun emit(tag: String, a0: Int, a1: Int, b0: Int, b1: Int) {
                if ((tag == "delete" || tag == "replace") && a1 > a0) deleted.add(a.u16(a0) to a.u16(a1))
                if ((tag == "insert" || tag == "replace") && b1 > b0) {
                    val at = if (tag == "insert") a.u16(a0) else a.u16(a1)
                    inserts.getOrPut(at) { ArrayList() }.add(b.sub(b0, b1))
                }
            }

            val lines = SequenceMatcher(aLines.map { a.sub(it.first, it.second) }, bLines.map { b.sub(it.first, it.second) })
            for (op in lines.opcodes()) {
                val a0 = aAt[op.i1]
                val a1 = aAt[op.i2]
                val b0 = bAt[op.j1]
                val b1 = bAt[op.j2]
                if (op.tag != "replace") {
                    emit(op.tag, a0, a1, b0, b1)
                    continue
                }
                var x0 = a0
                var x1 = a1
                var y0 = b0
                var y1 = b1
                if (rich && (a1 - a0).toLong() * (b1 - b0) > MAX_DIFF) {
                    // Too big to compare character by character. The SDK replaces the whole block,
                    // which would also wipe its bold and links; with formatting in the note, the
                    // unchanged start and end of the block are kept first.
                    while (x0 < x1 && y0 < y1 && a.cps[x0] == b.cps[y0]) { x0++; y0++ }
                    while (x1 > x0 && y1 > y0 && a.cps[x1 - 1] == b.cps[y1 - 1]) { x1--; y1-- }
                }
                if ((x1 - x0).toLong() * (y1 - y0) > MAX_DIFF || x0 == x1 || y0 == y1) {
                    emit(if (x0 == x1) "insert" else if (y0 == y1) "delete" else "replace", x0, x1, y0, y1)
                    continue
                }
                val chars = SequenceMatcher(a.cps.slice(x0 until x1), b.cps.slice(y0 until y1))
                for (c in chars.opcodes()) {
                    if (c.tag != "equal") emit(c.tag, x0 + c.i1, x0 + c.i2, y0 + c.j1, y0 + c.j2)
                }
            }
            return Ranges(deleted) to inserts
        }

        /** A string as code points, as Python indexes it, with UTF-16 offsets. */
        private class Cps(val s: String) {
            val cps: List<Int> = s.codePoints().toArray().toList()
            private val units = IntArray(cps.size + 1).also { u ->
                for (i in cps.indices) u[i + 1] = u[i] + Character.charCount(cps[i])
            }
            fun u16(i: Int) = units[i]
            fun sub(i: Int, j: Int) = s.substring(units[i], units[j])
        }

        /** Python's `str.splitlines(keepends=True)`, as code point (start, end) ranges. */
        private fun splitLines(c: Cps): List<Pair<Int, Int>> {
            val out = ArrayList<Pair<Int, Int>>()
            val cps = c.cps
            var start = 0
            var i = 0
            while (i < cps.size) {
                val cp = cps[i]
                val isBreak = cp == 0x0A || cp == 0x0D || cp == 0x0B || cp == 0x0C || cp == 0x1C ||
                    cp == 0x1D || cp == 0x1E || cp == 0x85 || cp == 0x2028 || cp == 0x2029
                if (isBreak) {
                    var end = i + 1
                    if (cp == 0x0D && end < cps.size && cps[end] == 0x0A) end++
                    out.add(start to end)
                    start = end
                    i = end
                } else {
                    i++
                }
            }
            if (start < cps.size) out.add(start to cps.size)
            return out
        }

        private fun offsets(lines: List<Pair<Int, Int>>): IntArray {
            val out = IntArray(lines.size + 1)
            for ((k, l) in lines.withIndex()) out[k + 1] = out[k] + (l.second - l.first)
            return out
        }

        private fun key(style: Style?): List<Any?> {
            if (style == null) return listOf("body", null, false, null, 0L, 0L, 4L, null)
            val name = style.kindName()
            val level = style.indent ?: 0L
            val quote = style.quote ?: 0L
            val align = style.align ?: 4L
            return if (name == "checklist") listOf(name, style.checklist, style.done, style.direction, level, quote, align, style.start)
            else listOf(name, null, false, style.direction, level, quote, align, style.start)
        }

        private fun restamp(
            pieces: List<Piece>,
            oldStyles: Array<Style?>,
            newStyles: List<Style?>,
            oldMarks: List<Marks?>,
            newMarks: List<Marks?>,
            ts: Pair<Int, Long>,
        ): List<Piece> {
            fun changed(o: Int, n: Int) = key(oldStyles[o]) != key(newStyles[n]) || oldMarks.getOrNull(o) != newMarks.getOrNull(n)
            val out = ArrayList<Piece>()
            var at = 0
            for (p in pieces) {
                if (p.marker || p.dead) {
                    out.add(p)
                    continue
                }
                if (p.new) {
                    out.add(p)
                    at += p.length
                    continue
                }
                var k = 0
                while (k < p.length) {
                    val changed = changed(p.old + k, at + k)
                    var j = k + 1
                    while (j < p.length && changed(p.old + j, at + j) == changed) j++
                    val part = p.copy(clock = p.clock + k, length = j - k, old = p.old + k)
                    out.add(if (changed) part.copy(ts = ts) else part)
                    k = j
                }
                at += p.length
            }
            return out
        }

        private fun checkIds(pieces: List<Piece>) {
            val spans = HashMap<Int, MutableList<Pair<Long, Long>>>()
            for (p in pieces) if (!p.marker && p.length != 0) {
                spans.getOrPut(p.replica) { ArrayList() }.add(p.clock to p.clock + p.length)
            }
            for (ranges in spans.values) {
                ranges.sortWith(compareBy({ it.first }, { it.second }))
                for (w in 0 until ranges.size - 1) {
                    if (ranges[w + 1].first < ranges[w].second) throw IllegalArgumentException("an edit gave out an id twice")
                }
            }
        }

        private fun ownedIds(doc: NoteDoc): List<Triple<String, Long, Boolean>> {
            val names = doc.clocks.map { it.first }
            val out = ArrayList<Triple<String, Long, Boolean>>()
            for (p in doc.pieces) if (!p.marker) {
                for (k in 0 until p.length) out.add(Triple(names[p.replica - 1], p.clock + k, p.dead))
            }
            return out
        }

        private fun checkWriters(pieces: List<Piece>, clocks: List<Pair<String, List<Long>>>, why: MutableList<String>) {
            if (clocks.isEmpty()) why.add("no writer clock")
            val uids = clocks.map { it.first }
            if (uids.any { it.length != 32 } || uids.toSet().size != uids.size) why.add("a writer clock this app does not read")
            if (clocks.any { it.second.size != 2 }) why.add("a writer clock this app does not read")
            if (uids != uids.sorted()) why.add("the writers are not in Apple's order (sorted by id)")
            val top = HashMap<Int, Long>()
            for (p in pieces) if (!p.marker && p.length != 0) top[p.replica] = maxOf(top[p.replica] ?: 0L, p.clock + p.length)
            for ((w0, c) in clocks.withIndex()) {
                val counters = c.second
                if (counters.isNotEmpty() && counters[0] < (top[w0 + 1] ?: 0L)) why.add("a writer's text count is below an id it gave out")
            }
            val writers = clocks.size
            for ((i, p) in pieces.withIndex()) {
                if (p.marker) {
                    if (i > 0 && i < pieces.size - 1) why.add("a start or end mark inside the edit history")
                    continue
                }
                if (p.replica !in 1..writers || p.ts.first !in 1..writers) why.add("an edit by a writer the clock does not name")
            }
            try {
                checkIds(pieces)
            } catch (e: IllegalArgumentException) {
                why.add("two edits with the same id")
            }
        }

        private fun merge(pieces: List<Piece>): List<Piece> {
            val out = ArrayList<Piece>()
            for (p in pieces) {
                val last = out.lastOrNull()
                if (last != null && !p.marker && !last.marker && last.replica == p.replica &&
                    last.clock + last.length == p.clock && last.dead == p.dead && last.ts == p.ts
                ) {
                    out[out.size - 1] = last.copy(length = last.length + p.length, new = last.new && p.new)
                } else {
                    out.add(p.copy(new = false, old = -1))
                }
            }
            return out
        }

        private fun walk(records: List<Pair<Piece, List<Long>>>, why: MutableList<String>): List<Piece> {
            if (records.isEmpty()) throw IllegalArgumentException("no edit history")
            val order = ArrayList<Piece>()
            val seen = HashSet<Long>()
            val stack = ArrayList<Long>().apply { add(0L) }
            while (stack.isNotEmpty()) {
                val i = stack.removeAt(stack.size - 1)
                if (i in seen || i < 0 || i >= records.size) {
                    why.add("an edit history that loops or points nowhere")
                    continue
                }
                seen.add(i)
                val (piece, kids) = records[i.toInt()]
                order.add(piece)
                if (kids.size > 1) why.add("a history with two writers at one place")
                stack.addAll(kids.reversed())
            }
            if (seen.size != records.size) why.add("parts of the edit history that cannot be reached")
            val first = order.first()
            val last = order.last()
            if (first.replica != 0 || first.clock != 0L || last.replica != 0 || last.clock != END) {
                why.add("an edit history without its start and end")
            }
            return order
        }

        // --- protobuf, just enough ---------------------------------------------------------------

        private class F(val number: Int, val wire: Int, val int: Long, val bytes: ByteArray?)

        private val FORMAT_FIELDS = setOf(5, 6, 7, 9)

        /** What a run's character format shows: weight 5 (1 bold, 2 italic, 3 both), 6, 7, link 9. */
        private fun fmtOf(m: Marks?): Fmt {
            if (m == null) return Fmt.PLAIN
            val f = fields(m.raw)
            val weight = f.lastOrNull { it.number == 5 && it.wire == 0 }?.int ?: 0L
            return Fmt(
                bold = weight == 1L || weight == 3L,
                italic = weight == 2L || weight == 3L,
                underline = (f.lastOrNull { it.number == 6 && it.wire == 0 }?.int ?: 0L) != 0L,
                strike = (f.lastOrNull { it.number == 7 && it.wire == 0 }?.int ?: 0L) != 0L,
                link = f.lastOrNull { it.number == 9 && it.wire == 2 }?.bytes?.toString(Charsets.UTF_8),
            )
        }

        /** [base] with its weight, underline, strikethrough and link set to [f]; its font stays. */
        private fun marksFor(base: Marks?, f: Fmt): Marks? {
            val b = Buf()
            if (base != null) for (x in fields(base.raw)) if (x.number !in FORMAT_FIELDS) when (x.wire) {
                0 -> b.int(x.number, x.int)
                2 -> b.sub(x.number, x.bytes!!)
            }
            val weight = (if (f.bold) 1L else 0L) + (if (f.italic) 2L else 0L)
            if (weight != 0L) b.int(5, weight)
            if (f.underline) b.int(6, 1)
            if (f.strike) b.int(7, 1)
            f.link?.let { b.sub(9, it.toByteArray(Charsets.UTF_8)) }
            val bytes = b.bytes()
            return if (bytes.isEmpty()) null else Marks(bytes)
        }

        private fun readVarint(data: ByteArray, start: Int): Pair<Long, Int> {
            var value = 0L
            var shift = 0
            var at = start
            while (true) {
                if (at >= data.size) throw IllegalArgumentException("varint runs past the end")
                val b = data[at].toInt() and 0xff
                at++
                value = value or ((b and 0x7f).toLong() shl shift)
                shift += 7
                if (b and 0x80 == 0) return value to at
                if (shift > 63) throw IllegalArgumentException("varint too long")
            }
        }

        private fun fields(data: ByteArray): List<F> {
            val out = ArrayList<F>()
            var at = 0
            while (at < data.size) {
                val (key, next) = readVarint(data, at)
                at = next
                val number = (key ushr 3).toInt()
                when (val wire = (key and 7).toInt()) {
                    0 -> {
                        val (v, n) = readVarint(data, at)
                        at = n
                        out.add(F(number, 0, v, null))
                    }
                    1, 2, 5 -> {
                        val length: Long
                        if (wire == 2) {
                            val (len, after) = readVarint(data, at)
                            length = len
                            at = after
                        } else {
                            length = if (wire == 1) 8 else 4
                        }
                        if (length < 0 || at + length > data.size) throw IllegalArgumentException("field runs past the end")
                        out.add(F(number, wire, 0, data.copyOfRange(at, at + length.toInt())))
                        at += length.toInt()
                    }
                    else -> throw IllegalArgumentException("unknown wire type")
                }
            }
            return out
        }

        private fun numbers(f: List<F>): Set<Int> = f.map { it.number }.toSet()

        private fun all(f: List<F>, number: Int): List<ByteArray> = f.filter { it.number == number }.map {
            if (it.wire != 2) throw IllegalArgumentException("field $number has the wrong type")
            it.bytes!!
        }

        private fun ints(f: List<F>, number: Int): List<Long> = f.filter { it.number == number }.map {
            if (it.wire != 0) throw IllegalArgumentException("field $number has the wrong type")
            it.int
        }

        private fun one(f: List<F>, number: Int): ByteArray {
            val v = all(f, number)
            if (v.size != 1) throw IllegalArgumentException("field $number missing or repeated")
            return v[0]
        }

        private fun has(f: List<F>, number: Int) = f.any { it.number == number }

        private fun intOr(f: List<F>, number: Int, default: Long = 0): Long {
            val v = ints(f, number)
            if (v.size > 1) throw IllegalArgumentException("field $number repeated")
            return v.firstOrNull() ?: default
        }

        private fun charId(data: ByteArray): Pair<Long, Long> {
            val f = fields(data)
            if ((numbers(f) - setOf(1, 2)).isNotEmpty()) throw IllegalArgumentException("an id with unknown parts")
            return intOr(f, 1) to intOr(f, 2)
        }

        private class Buf {
            private val out = ByteArrayOutputStream()
            fun varint(n: Long): Buf {
                require(n >= 0) { "a negative number is never written" }
                var v = n
                while (true) {
                    val low = (v and 0x7f).toInt()
                    v = v ushr 7
                    out.write(if (v != 0L) low or 0x80 else low)
                    if (v == 0L) return this
                }
            }
            fun int(number: Int, value: Long) = varint((number shl 3).toLong()).varint(value)
            fun sub(number: Int, data: ByteArray): Buf {
                varint((number shl 3 or 2).toLong()).varint(data.size.toLong())
                out.write(data)
                return this
            }
            fun raw(data: ByteArray): Buf {
                out.write(data)
                return this
            }
            fun bytes(): ByteArray = out.toByteArray()
        }

        private fun char(replica: Long, clock: Long) = Buf().int(1, replica).int(2, clock).bytes()

        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}

/** Python's `difflib.SequenceMatcher` without junk and with `autojunk=False`, opcode for opcode. */
internal class SequenceMatcher<T>(private val a: List<T>, private val b: List<T>) {
    data class Op(val tag: String, val i1: Int, val i2: Int, val j1: Int, val j2: Int)

    private val b2j = HashMap<T, MutableList<Int>>().also { m ->
        for ((i, elt) in b.withIndex()) m.getOrPut(elt) { ArrayList() }.add(i)
    }

    private fun longest(alo: Int, ahi: Int, blo: Int, bhi: Int): Triple<Int, Int, Int> {
        var besti = alo
        var bestj = blo
        var bestsize = 0
        var j2len = HashMap<Int, Int>()
        for (i in alo until ahi) {
            val newj2len = HashMap<Int, Int>()
            for (j in b2j[a[i]] ?: emptyList()) {
                if (j < blo) continue
                if (j >= bhi) break
                val k = (j2len[j - 1] ?: 0) + 1
                newj2len[j] = k
                if (k > bestsize) {
                    besti = i - k + 1
                    bestj = j - k + 1
                    bestsize = k
                }
            }
            j2len = newj2len
        }
        while (besti > alo && bestj > blo && a[besti - 1] == b[bestj - 1]) {
            besti--; bestj--; bestsize++
        }
        while (besti + bestsize < ahi && bestj + bestsize < bhi && a[besti + bestsize] == b[bestj + bestsize]) bestsize++
        return Triple(besti, bestj, bestsize)
    }

    private fun matchingBlocks(): List<Triple<Int, Int, Int>> {
        val queue = ArrayList<IntArray>().apply { add(intArrayOf(0, a.size, 0, b.size)) }
        val blocks = ArrayList<Triple<Int, Int, Int>>()
        while (queue.isNotEmpty()) {
            val (alo, ahi, blo, bhi) = queue.removeAt(queue.size - 1)
            val x = longest(alo, ahi, blo, bhi)
            val (i, j, k) = x
            if (k != 0) {
                blocks.add(x)
                if (alo < i && blo < j) queue.add(intArrayOf(alo, i, blo, j))
                if (i + k < ahi && j + k < bhi) queue.add(intArrayOf(i + k, ahi, j + k, bhi))
            }
        }
        blocks.sortWith(compareBy({ it.first }, { it.second }, { it.third }))
        var i1 = 0
        var j1 = 0
        var k1 = 0
        val out = ArrayList<Triple<Int, Int, Int>>()
        for ((i2, j2, k2) in blocks) {
            if (i1 + k1 == i2 && j1 + k1 == j2) {
                k1 += k2
            } else {
                if (k1 != 0) out.add(Triple(i1, j1, k1))
                i1 = i2; j1 = j2; k1 = k2
            }
        }
        if (k1 != 0) out.add(Triple(i1, j1, k1))
        out.add(Triple(a.size, b.size, 0))
        return out
    }

    fun opcodes(): List<Op> {
        var i = 0
        var j = 0
        val out = ArrayList<Op>()
        for ((ai, bj, size) in matchingBlocks()) {
            val tag = when {
                i < ai && j < bj -> "replace"
                i < ai -> "delete"
                j < bj -> "insert"
                else -> ""
            }
            if (tag.isNotEmpty()) out.add(Op(tag, i, ai, j, bj))
            i = ai + size
            j = bj + size
            if (size != 0) out.add(Op("equal", ai, i, bj, j))
        }
        return out
    }
}
