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
                    if (doc.paragraphs() != paragraphs(c.getJSONArray("paragraphs"))) failures += "$name: other lines"
                    if ((doc.readOnly != null) != c.getBoolean("readOnly")) failures += "$name: read-only ${doc.readOnly}"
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
                val out = NoteDoc.parse(c.getString("packed"))
                    .edit(paragraphs(c.getJSONArray("target")), NoteDoc.unhex(c.getString("replica")), ids)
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
}
