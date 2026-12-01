package io.github.theralley.purenotes

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * The port must do exactly what ICLOUD-SDK's `notes_doc.py` does. The vectors were made by that
 * code (`notedoc-vectors-gen.py`, synthetic notes only): reading, and a few hundred edits in a row,
 * from a phone's note, by three writer ids that sort before, between and after the phone's.
 */
class NoteDocTest {
    private val vectors = JSONObject(javaClass.getResource("/notedoc-vectors.json")!!.readText())

    /**
     * Notes the SDK leaves alone and this app writes: what the app reads instead. Every other
     * case is the SDK's, byte for byte.
     */
    private val extended = mapOf<String, (List<NoteDoc.Paragraph>) -> List<NoteDoc.Paragraph>>(
        "heading is other" to { ps -> ps.mapIndexed { i, p -> if (i == 2) p.copy(kind = "heading") else p } },
        "bulleted is other" to { ps -> ps.mapIndexed { i, p -> if (i == 2) p.copy(kind = "bulleted") else p } },
        "indent field 4" to { ps -> ps.mapIndexed { i, p -> if (i == 2) p.copy(indent = 1) else p } },
        "a link" to { ps -> ps },
    )

    private fun packedOf(name: String): String {
        val cases = vectors.getJSONArray("parse")
        for (i in 0 until cases.length()) if (cases.getJSONObject(i).getString("name") == name) return cases.getJSONObject(i).getString("packed")
        throw AssertionError(name)
    }

    private fun paragraphs(a: JSONArray) = (0 until a.length()).map {
        val p = a.getJSONArray(it)
        NoteDoc.Paragraph(p.getString(0), p.getString(1), p.getBoolean(2))
    }

    @Test
    fun readsAsTheSdkReads() {
        val cases = vectors.getJSONArray("parse")
        val failures = mutableListOf<String>()
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            try {
                val doc = NoteDoc.parse(c.getString("packed"))
                if (c.has("error")) failures += "$name: read, the SDK refuses it"
                else {
                    val ext = extended[name]
                    val want = paragraphs(c.getJSONArray("paragraphs")).let { ext?.invoke(it) ?: it }
                    if (doc.paragraphs().map { it.copy(format = emptyList()) } != want) failures += "$name: other lines"
                    val readOnly = if (ext != null) false else c.getBoolean("readOnly")
                    if ((doc.readOnly != null) != readOnly) failures += "$name: read-only ${doc.readOnly}"
                }
            } catch (e: NoteDoc.ParseError) {
                if (!c.has("error")) failures += "$name: not read"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun editsByteForByteAsTheSdkEdits() {
        val cases = vectors.getJSONArray("edit")
        val failures = mutableListOf<String>()
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            var n = 0
            val ids = { n++; ByteArray(16) { (n and 0xff).toByte() } }
            try {
                val target = paragraphs(c.getJSONArray("target"))
                val out = NoteDoc.parse(c.getString("packed"))
                    .edit(target, NoteDoc.unhex(c.getString("replica")), ids)
                if (name == "read-only note") {
                    // A bulleted note, which this app writes and the SDK does not.
                    if (out.paragraphs() != target) failures += "$name: other lines"
                    continue
                }
                when {
                    c.has("error") -> failures += "$name: changed, the SDK refuses (${c.getString("error")})"
                    !out.encodeRaw().contentEquals(Base64.getDecoder().decode(c.getString("expected"))) ->
                        failures += "$name: other bytes"
                    out.paragraphs() != paragraphs(c.getJSONArray("paragraphs")) -> failures += "$name: other lines"
                }
            } catch (e: NoteDoc.ReadOnly) {
                if (c.optString("error") != "readonly") failures += "$name: read-only here (${e.message})"
            } catch (e: IllegalArgumentException) {
                if (c.optString("error") != "invalid") failures += "$name: refused here (${e.message})"
            } catch (e: NoteDoc.ParseError) {
                if (c.optString("error") != "invalid") failures += "$name: refused here (${e.message})"
            }
        }
        assertTrue("${failures.size} of ${cases.length()}:\n" + failures.take(15).joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun aTickRoundTripsThroughEncode() {
        val first = vectors.getJSONArray("edit").getJSONObject(0)
        val doc = NoteDoc.parse(first.getString("packed"))
            .edit(paragraphs(first.getJSONArray("target")), NoteWriter.REPLICA)
        val lines = doc.paragraphs().toMutableList()
        lines[2] = lines[2].copy(checked = true)
        val ticked = doc.edit(lines, NoteWriter.REPLICA)
        assertEquals(lines, NoteDoc.parse(ticked.encode()).paragraphs())
    }

    @Test
    fun anUpdateCopiesTheRecordAndPassesTheAllowlist() {
        val record = JSONObject(
            """{"recordName":"0E9D4E44-3C55-4A1B-8E2B-1D2C3B4A5F60","recordType":"Note","recordChangeTag":"abc",
               "parent":{"recordName":"DefaultFolder-CloudKit"},
               "fields":{"TitleEncrypted":{"value":"V2lsbHlz"},"ModificationDate":{"value":1},
                         "TextDataEncrypted":{"value":"x"},"Deleted":{"value":0}}}"""
        )
        val req = NoteWriter.buildUpdate(record, "new", "mjölk", 42)
        assertTrue(NoteWriter.isNoteUpdate(req))
        val r = req.getJSONArray("operations").getJSONObject(0).getJSONObject("record")
        assertEquals("abc", r.getString("recordChangeTag"))
        assertEquals(42L, r.getJSONObject("fields").getJSONObject("ModificationDate").getLong("value"))
        assertEquals("new", r.getJSONObject("fields").getJSONObject("TextDataEncrypted").getString("value"))
        assertTrue(r.getBoolean("createShortGUID"))
    }

    @Test(expected = NoteDoc.ReadOnly::class)
    fun aFieldNotWrittenHereStopsTheUpdate() {
        val record = JSONObject(
            """{"recordName":"0E9D4E44-3C55-4A1B-8E2B-1D2C3B4A5F60","recordType":"Note","recordChangeTag":"abc",
               "parent":{"recordName":"F"},"fields":{"Attachments":{"value":[]}}}"""
        )
        NoteWriter.buildUpdate(record, "new", "s", 1)
    }

    @Test
    fun headingsListsIndentsAndQuotesAreWrittenAndReadBack() {
        var doc = NoteDoc.parse(packedOf("heading is other"))
        val base = doc.paragraphs()
        val target = base.toMutableList().apply {
            add(NoteDoc.Paragraph("en punkt", "bulleted"))
            add(NoteDoc.Paragraph("ett steg in", "bulleted", indent = 1))
            add(NoteDoc.Paragraph("ett", "numbered"))
            add(NoteDoc.Paragraph("kod()", "mono"))
            add(NoteDoc.Paragraph("citerat", "body", quote = true))
            add(NoteDoc.Paragraph("Underrubrik", "subheading"))
            add(NoteDoc.Paragraph("klar", "checklist", checked = true, indent = 2))
            set(3, this[3].copy(kind = "dashed"))
        }
        doc = doc.edit(target, NoteWriter.REPLICA)
        val back = NoteDoc.parse(doc.encode())
        assertEquals(target, back.paragraphs())
        assertEquals(null, back.readOnly)
        // A second change on top: a list item back to text, a level out.
        val again = target.toMutableList().apply {
            set(target.size - 2, this[target.size - 2].copy(kind = "body"))
            set(target.size - 6, this[target.size - 6].copy(indent = 0))
        }
        assertEquals(again, NoteDoc.parse(back.edit(again, NoteWriter.REPLICA).encode()).paragraphs())
    }

    @Test
    fun formattingStaysOnTheTextItWasOnAndTypedTextHasNone() {
        val packed = packedOf("a link")
        val before = RichText.decode(packed)
        val linked = before.indices.filter { i -> before[i].spans.any { it.link != null } }
        assertTrue("the vector has a link", linked.isNotEmpty())
        val doc = NoteDoc.parse(packed)
        val lines = doc.paragraphs().toMutableList()
        lines.add(NoteDoc.Paragraph("ny rad", "body"))
        val out = doc.edit(lines, NoteWriter.REPLICA)
        val after = RichText.decode(out.encode())
        for (i in linked) assertEquals(before[i].text, after[i].text)
        for (i in linked) assertEquals(before[i].spans, after[i].spans)
        val typed = after.first { it.text == "ny rad" }
        assertTrue(typed.spans.isEmpty())
    }

    @Test
    fun aSmallEditInAVeryLongFormattedLineKeepsTheFormatting() {
        val packed = packedOf("a link")
        val doc = NoteDoc.parse(packed)
        val before = RichText.decode(packed)
        // The last linked line: in this note every line, the title too, carries the link.
        val i = before.indices.last { k -> before[k].spans.any { it.link != null } }
        // First make the linked line long, then change one character at its end. The second
        // change is too big to compare character by character.
        val long = doc.paragraphs().toMutableList()
        long[i] = plus(long[i], " " + "x".repeat(700))
        val first = NoteDoc.parse(doc.edit(long, NoteWriter.REPLICA).encode())
        val more = first.paragraphs().toMutableList()
        more[i] = plus(more[i], "y")
        val after = RichText.decode(first.edit(more, NoteWriter.REPLICA).encode())
        assertEquals(before[i].spans.filter { it.link != null }, after[i].spans.filter { it.link != null })
    }

    @Test
    fun boldItalicAndLinksAreWrittenOnTextAndTakenAwayAgain() {
        val packed = packedOf("a link")
        val doc = NoteDoc.parse(packed)
        val lines = doc.paragraphs().toMutableList()
        val i = lines.size - 1
        val line = lines[i]
        // The first word of the last line bold and italic, its link kept; then a new bold line
        // with a link of its own.
        val word = line.text.indexOf(' ').let { if (it < 0) line.text.length else it }
        lines[i] = line.copy(format = List(line.text.length) { k -> if (k < word) line.fmt(k).copy(bold = true, italic = true) else line.fmt(k) })
        lines.add(NoteDoc.Paragraph("ny", "body", format = List(2) { NoteDoc.Fmt(bold = true, link = "https://example.com") }))
        val out = NoteDoc.parse(doc.edit(lines, NoteWriter.REPLICA).encode())
        assertEquals(lines, out.paragraphs())
        val rich = RichText.decode(out.encode())
        assertTrue(rich.last().spans.all { it.bold && it.link == "https://example.com" })
        assertTrue(rich[i].spans.any { it.bold && it.italic && it.start == 0 && it.end == word })
        // Taking it all away again leaves the lines as they were.
        val back = out.paragraphs().toMutableList()
        back[i] = doc.paragraphs()[i]
        back.removeAt(back.size - 1)
        val again = NoteDoc.parse(out.edit(back, NoteWriter.REPLICA).encode())
        assertEquals(doc.paragraphs(), again.paragraphs())
    }

    /** [p] with [t] typed at its end, as plain text. */
    private fun plus(p: NoteDoc.Paragraph, t: String) =
        p.copy(text = p.text + t, format = if (p.format.isEmpty()) p.format else p.format + List(t.length) { NoteDoc.Fmt.PLAIN })
}
