package io.github.theralley.purenotes

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteTextTest {

    // A note as the iCloud web app writes it: title "Inköpslista", body "mjölk\nbröd 🍞".
    private val packed =
        "eJzjYBCaxsjBIMAg1c8oJO+Zl314W0FxTmZxSSJXbtbhbTnZXElFh7elKHyY3zuPS0qAiwWkFqgaTGswgkUYgSJSUmBag0lK" +
            "jIsDKPcfCPiB6uBsJRkuKS4BBkYmZhZWNnYOTi5uHl4+fiEmDikgZtTi4OARApnJAmTxAVnMAiwA49McoQ=="

    // "Lista\nmjölk\nbröd\n": title, then two checklist lines, the first ticked.
    private val checklist = "eJzjYBBK5WAQYJCKFxL2ySwuSeTKzTq8LSebK6no8LYULi0ODjYhFqACFi05IEuKIx3IEuESYEQDAoxAeVaEPAMaEGAAAKicDIU="

    @Test
    fun decodesWebNote() {
        assertEquals("Inköpslista\nmjölk\nbröd 🍞\n", NoteText.decode(packed))
    }

    @Test
    fun decodesGzip() {
        val raw = java.util.Base64.getDecoder().decode(packed)
        val zlibbed = java.util.zip.InflaterInputStream(raw.inputStream()).readBytes()
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(out).use { it.write(zlibbed) }
        val gz = java.util.Base64.getEncoder().encodeToString(out.toByteArray())
        assertEquals("Inköpslista\nmjölk\nbröd 🍞\n", NoteText.decode(gz))
    }

    @Test
    fun webNoteLinesAreTitleThenBody() {
        val lines = NoteText.decodeLines(packed)
        assertEquals(listOf("Inköpslista", "mjölk", "bröd 🍞"), lines.map { it.text })
        assertEquals(NoteText.TITLE, lines[0].kind)
        assertEquals(NoteText.BODY, lines[1].kind)
    }

    @Test
    fun checklistLines() {
        assertEquals(
            listOf(NoteText.Line("Lista", 0), NoteText.Line("mjölk", 103, true), NoteText.Line("bröd", 103, false)),
            NoteText.decodeLines(checklist),
        )
    }

    @Test(expected = NoteText.ParseException::class)
    fun rejectsGarbage() {
        NoteText.decode("bm90IGEgbm90ZQ==")
    }

    @Test
    fun plainField() {
        assertEquals("Hej", NoteText.decodePlain("SGVq"))
        assertNull(NoteText.decodePlain(null))
    }

    @Test
    fun parsesRecord() {
        val record = JSONObject(
            """{"recordName":"abc","recordType":"Note","recordChangeTag":"t1",
               "fields":{"TitleEncrypted":{"value":"SW5r9nBzbGlzdGE="},
                         "ModificationDate":{"value":1764590000000,"type":"TIMESTAMP"},
                         "TextDataEncrypted":{"value":"$packed"}}}"""
                .replace("SW5r9nBzbGlzdGE=", java.util.Base64.getEncoder().encodeToString("Inköpslista".toByteArray()))
        )
        val note = Notes.parse(record)!!
        assertEquals("abc", note.id)
        assertEquals("Inköpslista", note.title)
        assertEquals("mjölk\nbröd 🍞", note.body)
        assertEquals(1764590000000L, note.modified)
        assertTrue(!note.locked)
    }

    @Test
    fun skipsDeletedAndLocked() {
        assertNull(Notes.parse(JSONObject("""{"recordName":"x","recordType":"Note","fields":{"Deleted":{"value":1}}}""")))
        val locked = Notes.parse(JSONObject("""{"recordName":"y","recordType":"PasswordProtectedNote","fields":{}}"""))!!
        assertTrue(locked.locked)
    }
}
