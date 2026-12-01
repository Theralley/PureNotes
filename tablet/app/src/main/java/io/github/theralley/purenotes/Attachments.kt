package io.github.theralley.purenotes

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

/** What an attachment shows. */
sealed class AttView {
    data object Loading : AttView()
    /** A picture, a drawing, or the pages of a scanned document. */
    data class Images(val pages: List<Bitmap>, val title: String?) : AttView()
    data class Table(val rows: List<List<String>>) : AttView()
    /** An inline attachment such as a hashtag: shown as its text. */
    data class Inline(val text: String) : AttView()
    data class Audio(val file: File, val title: String?) : AttView()
    /** Something shown only by its name (a link card, a file). */
    data class Card(val title: String, val subtitle: String?) : AttView()
    data class Failed(val why: String) : AttView()
}

/**
 * Attachments are records of their own in iCloud (`Attachment`, `InlineAttachment`, `Media`),
 * their files assets on `cvws.icloud-content.com`. They are read once and kept in the app's
 * private storage, so a note opens offline the second time.
 */
class AttachmentStore(private val session: IcloudSession, private val dir: File) {

    private val bitmaps = object : LruCache<String, List<Bitmap>>(96 * 1024 * 1024) {
        override fun sizeOf(key: String, value: List<Bitmap>) = value.sumOf { it.allocationByteCount }
    }
    private val lock = Mutex()

    init {
        dir.mkdirs()
    }

    suspend fun load(atts: Collection<RichText.Attachment>): Map<String, AttView> = lock.withLock {
        val out = HashMap<String, AttView>()
        val missing = ArrayList<RichText.Attachment>()
        for (a in atts.distinctBy { it.id }) {
            if (!UUID.matches(a.id)) {
                out[a.id] = AttView.Failed("okänd bilaga")
                continue
            }
            val cached = withContext(Dispatchers.IO) { fromDisk(a.id) }
            if (cached != null) out[a.id] = cached else missing.add(a)
        }
        for (chunk in missing.chunked(40)) {
            val records = try {
                lookup(chunk.map { it.id })
            } catch (e: IcloudSession.SignedOut) {
                chunk.forEach { out[it.id] = AttView.Failed("Logga in för att visa bilagan") }
                continue
            } catch (e: Exception) {
                chunk.forEach { out[it.id] = AttView.Failed("Bilagan kunde inte hämtas") }
                continue
            }
            for (a in chunk) {
                val record = records[a.id]
                out[a.id] = if (record == null) AttView.Failed("Bilagan finns inte i iCloud") else try {
                    fetch(a, record)
                } catch (e: Exception) {
                    AttView.Failed("Bilagan kunde inte visas")
                }
            }
        }
        out
    }

    private suspend fun lookup(ids: List<String>): Map<String, JSONObject> {
        val body = JSONObject()
            .put("records", JSONArray().apply { ids.forEach { put(JSONObject().put("recordName", it)) } })
            .put("zoneID", JSONObject().put("zoneName", "Notes"))
        val records = session.notesCall("records/lookup", body).optJSONArray("records") ?: return emptyMap()
        val out = HashMap<String, JSONObject>()
        for (i in 0 until records.length()) {
            val r = records.optJSONObject(i) ?: continue
            if (r.has("serverErrorCode")) continue
            val name = r.optString("recordName")
            if (name in ids) out[name] = r
        }
        return out
    }

    private fun value(r: JSONObject, name: String): Any? = r.optJSONObject("fields")?.optJSONObject(name)?.opt("value")

    private fun text(r: JSONObject, name: String): String? = (value(r, name) as? String)?.let {
        runCatching { String(Base64.getDecoder().decode(it), Charsets.UTF_8) }.getOrNull()
    }

    private fun assetUrl(v: Any?): String? = (v as? JSONObject)?.optString("downloadURL")?.ifEmpty { null }

    private suspend fun fetch(a: RichText.Attachment, r: JSONObject): AttView {
        val uti = (value(r, "UTI") as? String) ?: text(r, "UTIEncrypted") ?: a.uti
        val title = text(r, "TitleEncrypted")
        val meta = JSONObject().put("uti", uti).put("title", title ?: JSONObject.NULL)
        val view: AttView = when {
            r.optString("recordType") == "InlineAttachment" -> {
                val alt = text(r, "AltTextEncrypted") ?: ""
                meta.put("kind", "inline").put("text", alt)
                AttView.Inline(alt)
            }
            uti == "com.apple.notes.table" -> {
                val rows = TableData.decode(value(r, "MergeableDataEncrypted") as? String ?: throw IllegalStateException("no table"))
                meta.put("kind", "table").put("rows", JSONArray(rows.map { JSONArray(it) }))
                AttView.Table(rows)
            }
            uti == "com.apple.paper.doc.scan" || (uti == "com.apple.paper" && value(r, "FallbackPDF") != null) ||
                uti == "com.adobe.pdf" -> {
                val url = assetUrl(value(r, "FallbackPDF")) ?: assetUrl(mediaAsset(r)) ?: throw IllegalStateException("no pdf")
                download(url, file(a.id, "pdf"))
                meta.put("kind", "pdf")
                AttView.Images(pdfPages(a.id), title)
            }
            uti == "com.apple.drawing.2" || uti == "com.apple.drawing" || uti == "com.apple.paper" -> {
                val url = assetUrl(value(r, "FallbackImage")) ?: largestPreview(r) ?: throw IllegalStateException("no image")
                download(url, file(a.id, "img"))
                meta.put("kind", "image")
                AttView.Images(image(a.id), title)
            }
            uti.startsWith("public.") && uti in IMAGE_TYPES -> {
                val url = assetUrl(mediaAsset(r)) ?: largestPreview(r) ?: throw IllegalStateException("no image")
                download(url, file(a.id, "img"))
                meta.put("kind", "image")
                AttView.Images(image(a.id), title)
            }
            uti.startsWith("public.") && largestPreview(r) != null -> {
                download(largestPreview(r)!!, file(a.id, "img"))
                meta.put("kind", "image")
                AttView.Images(image(a.id), title)
            }
            uti.contains("audio") && assetUrl(mediaAsset(r)) == null -> {
                // iCloud on the web keeps only the recording's name, not the sound.
                val name = title ?: "Ljudinspelning"
                val sub = "Ljud. Spela upp det på en Apple-enhet."
                meta.put("kind", "card").put("title", name).put("subtitle", sub)
                AttView.Card(name, sub)
            }
            uti.contains("audio") -> {
                val url = assetUrl(mediaAsset(r)) ?: throw IllegalStateException("no audio")
                download(url, file(a.id, "m4a"))
                meta.put("kind", "audio")
                AttView.Audio(file(a.id, "m4a"), title)
            }
            else -> {
                val name = title ?: (value(r, "FallbackTitle") as? String) ?: "Bilaga"
                val sub = (value(r, "FallbackSubtitleIOS") as? String)?.takeIf { uti == "public.url" }
                    ?: text(r, "URLStringEncrypted")
                meta.put("kind", "card").put("title", name).put("subtitle", sub ?: JSONObject.NULL)
                AttView.Card(name, sub ?: kindName(uti))
            }
        }
        withContext(Dispatchers.IO) { File(dir, "${a.id}.json").writeText(meta.toString()) }
        return view
    }

    private val mediaRecords = HashMap<String, JSONObject>()

    private suspend fun mediaAsset(r: JSONObject): Any? {
        val ref = (value(r, "Media") as? JSONObject)?.optString("recordName")?.takeIf { UUID.matches(it) } ?: return null
        val media = mediaRecords[ref] ?: lookup(listOf(ref))[ref]?.also { mediaRecords[ref] = it } ?: return null
        return value(media, "Asset")
    }

    private fun largestPreview(r: JSONObject): String? {
        val list = value(r, "PreviewImages") as? JSONArray ?: return null
        var best: String? = null
        var size = -1L
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            if (o.optLong("size") > size) {
                size = o.optLong("size")
                best = o.optString("downloadURL").ifEmpty { null }
            }
        }
        return best
    }

    private fun file(id: String, ext: String) = File(dir, "$id.$ext")

    private suspend fun download(url: String, to: File) = withContext(Dispatchers.IO) {
        if (to.exists() && to.length() > 0) return@withContext
        val u = URL(url.replace("\${f}", "file"))
        require(u.protocol == "https" && ASSET_HOST.matches(u.host)) { "asset host not allowed" }
        val c = u.openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        c.instanceFollowRedirects = false
        try {
            require(c.responseCode == 200) { "asset answered ${c.responseCode}" }
            val tmp = File(to.parentFile, to.name + ".part")
            c.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        require(total <= MAX_ASSET) { "asset too large" }
                        out.write(buf, 0, n)
                    }
                }
            }
            tmp.renameTo(to)
        } finally {
            c.disconnect()
        }
    }

    private suspend fun image(id: String): List<Bitmap> = withContext(Dispatchers.IO) {
        bitmaps.get(id)?.let { return@withContext it }
        val f = file(id, "img")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_WIDTH) sample *= 2
        val raw = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IllegalStateException("not an image")
        // Photos from a phone are stored as taken and say in EXIF how to turn them.
        val turn = runCatching {
            when (ExifInterface(f.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        }.getOrDefault(0f)
        val bmp = if (turn == 0f) raw else
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(turn) }, true)
        listOf(bmp).also { bitmaps.put(id, it) }
    }

    private suspend fun pdfPages(id: String): List<Bitmap> = withContext(Dispatchers.IO) {
        bitmaps.get(id)?.let { return@withContext it }
        ParcelFileDescriptor.open(file(id, "pdf"), ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { pdf ->
                (0 until minOf(pdf.pageCount, MAX_PAGES)).map { i ->
                    pdf.openPage(i).use { page ->
                        val w = MAX_WIDTH
                        val h = (w.toFloat() * page.height / page.width).toInt().coerceAtLeast(1)
                        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
                            b.eraseColor(Color.WHITE)
                            page.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                }
            }
        }.also { bitmaps.put(id, it) }
    }

    private suspend fun fromDisk(id: String): AttView? {
        val f = File(dir, "$id.json")
        if (!f.exists()) return null
        return try {
            val m = JSONObject(f.readText())
            val title = m.optString("title").ifEmpty { null }?.takeIf { !m.isNull("title") }
            when (m.optString("kind")) {
                "inline" -> AttView.Inline(m.optString("text"))
                "table" -> {
                    val rows = m.getJSONArray("rows")
                    AttView.Table(TableData.trim((0 until rows.length()).map { i ->
                        val row = rows.getJSONArray(i)
                        (0 until row.length()).map { row.getString(it) }
                    }))
                }
                "pdf" -> AttView.Images(pdfPages(id), title)
                "image" -> AttView.Images(image(id), title)
                "audio" -> AttView.Audio(file(id, "m4a"), title)
                "card" -> AttView.Card(m.optString("title"), m.optString("subtitle").ifEmpty { null })
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }

    fun clear() {
        bitmaps.evictAll()
        dir.listFiles()?.forEach { it.delete() }
    }

    companion object {
        private val UUID = Regex("^[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}$")
        private val ASSET_HOST = Regex("^[a-z0-9-]+\\.icloud-content\\.com$")
        private val IMAGE_TYPES = setOf("public.jpeg", "public.png", "public.heic", "public.heif", "public.gif", "public.tiff", "public.image", "org.webmproject.webp")
        private const val MAX_ASSET = 60L * 1024 * 1024
        private const val MAX_WIDTH = 1400
        private const val MAX_PAGES = 30

        fun kindName(uti: String) = when {
            uti.contains("pdf") -> "PDF"
            uti.contains("audio") -> "Ljud"
            uti.contains("movie") || uti.contains("video") || uti.contains("mpeg-4") -> "Video"
            uti == "public.url" -> "Länk"
            uti.contains("vcard") -> "Kontakt"
            uti.contains("map") || uti.contains("location") -> "Plats"
            else -> "Bilaga"
        }
    }
}
