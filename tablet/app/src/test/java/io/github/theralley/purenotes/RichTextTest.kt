package io.github.theralley.purenotes

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPOutputStream

/** Synthetic documents in the shapes Notes writes. */
class RichTextTest {

    private class P {
        private val out = ByteArrayOutputStream()
        private fun v(n: Long) {
            var x = n
            while (true) {
                val low = (x and 0x7f).toInt()
                x = x ushr 7
                out.write(if (x != 0L) low or 0x80 else low)
                if (x == 0L) return
            }
        }
        fun i(f: Int, n: Long) = apply { v((f shl 3).toLong()); v(n) }
        fun s(f: Int, b: ByteArray) = apply { v((f shl 3 or 2).toLong()); v(b.size.toLong()); out.write(b) }
        fun s(f: Int, p: P) = s(f, p.bytes())
        fun s(f: Int, t: String) = s(f, t.toByteArray())
        fun bytes(): ByteArray = out.toByteArray()
    }

    private fun pack(doc: P): String {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(doc.bytes()) }
        return Base64.getEncoder().encodeToString(out.toByteArray())
    }

    private fun note(text: String, vararg runs: P) = pack(
        P().i(1, 0).s(2, P().i(1, 0).i(2, 0).s(3, P().s(2, text).apply { runs.forEach { s(5, it) } }))
    )

    private fun run(n: Int, kind: Int? = null) = P().i(1, n.toLong()).apply {
        if (kind != null) s(2, P().i(1, kind.toLong()))
    }

    @Test
    fun formattingLinksListsAndAttachments() {
        val text = "Titel\nRubrik\nfet och länk\npunkt\n￼\n"
        val lines = RichText.decode(
            note(
                text,
                run(6, 0),
                run(7, 1),
                run(4).i(5, 1), // "fet "
                run(4), // "och "
                run(4).s(9, "https://example.com"),
                run(1, 3),
                run(6, 101),
                run(1).s(12, P().s(1, "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE").s(2, "public.jpeg")),
                run(1, 3),
            )
        )
        assertEquals(listOf("Titel", "Rubrik", "fet och länk", "punkt", "￼"), lines.map { it.text })
        assertEquals(listOf(0, 1, 3, 101, 3), lines.map { it.kind })
        val spans = lines[2].spans
        assertEquals(RichText.Span(0, 4, bold = true), spans[0])
        assertEquals(RichText.Span(8, 12, link = "https://example.com"), spans[1])
        assertEquals("public.jpeg", lines[4].attachments[0]!!.uti)
    }

    @Test
    fun aTableReadsRowByRowInItsOrder() {
        // uuids 0,1 are rows, 2,3 columns. The ordering stores row 1 before row 0.
        val uuids = (0 until 4).map { ByteArray(16) { b -> (it * 16 + b).toByte() } }
        fun ref(i: Int) = P().i(6, i.toLong())
        fun uuidRef(u: Int) = P().s(13, P().i(1, 1).s(3, P().i(1, 3).s(2, P().i(2, u.toLong()))))
        fun ordered(vararg u: Int) = P().s(16, P().s(1, P().s(1, P().apply {
            u.forEachIndexed { k, x -> s(2, P().i(1, k.toLong()).s(2, uuids[x])) }
        })))
        fun dict(vararg kv: Pair<Int, Int>) = P().s(6, P().apply { kv.forEach { (k, v) -> s(1, P().s(1, ref(k)).s(2, ref(v))) } })
        fun cell(t: String) = P().s(10, P().s(2, t))
        val entries = listOf(
            P().s(13, P().i(1, 0).s(3, P().i(1, 0).s(2, ref(1))).s(3, P().i(1, 1).s(2, ref(2))).s(3, P().i(1, 2).s(2, ref(3)))),
            ordered(1, 0), // 1 rows
            ordered(2, 3), // 2 columns
            dict(4 to 6, 5 to 7), // 3 cellColumns
            uuidRef(2), uuidRef(3), // 4, 5 column refs
            dict(8 to 10, 9 to 11), // 6 column 0
            dict(8 to 12, 9 to 13), // 7 column 1
            uuidRef(0), uuidRef(1), // 8, 9 row refs
            cell("a"), cell("c"), cell("b"), cell("d"), // 10..13
        )
        val data = P().apply {
            entries.forEach { s(3, it) }
            listOf("crRows", "crColumns", "cellColumns", "UUIDIndex").forEach { s(4, it) }
            listOf("com.apple.notes.ICTable", "com.apple.CRDT.NSUUID").forEach { s(5, it) }
            uuids.forEach { s(6, it) }
        }
        val packed = pack(P().s(2, P().i(2, 0).s(3, data)))
        assertEquals(listOf(listOf("c", "d"), listOf("a", "b")), TableData.decode(packed))
    }
}
