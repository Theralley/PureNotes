package io.github.theralley.purenotes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/**
 * Writing a changed note back to iCloud, as ICLOUD-SDK's `notes.update` does: read the record
 * fresh, edit its text with [NoteDoc], send one `records/modify` with the record's change tag.
 */
object NoteWriter {

    /** This app's writer id in a note's edit history. ICLOUD-SDK uses another, `5f0c1d1e…`. */
    val REPLICA: ByteArray = NoteDoc.unhex("a3e1c07b5d2f4e8996b1f0c2d4e6a8b0")

    /** The fields the web app sends on a change, in its order. */
    private val UPDATE_ORDER = listOf(
        "CreationDate", "ModificationDate", "TitleEncrypted", "MinimumSupportedNotesVersion",
        "Folders", "Deleted", "Folder", "SnippetEncrypted", "ReplicaIDToNotesVersionDataEncrypted",
        "FoldersModificationDate", "AttachmentViewType", "PaperStyleType", "ReplicaIDToUserIDEncrypted",
    )
    private val WRITTEN = UPDATE_ORDER.toSet() + "TextDataEncrypted"
    private val EMPTY_FIELDS = listOf("FirstAttachmentThumbnail", "FirstAttachmentUTIEncrypted", "TextDataAsset")
    private val UUID = Regex("^[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}$")

    sealed class Result {
        data class Saved(val note: Note) : Result()
        /** The note changed elsewhere; nothing was sent. [note] is what iCloud has now. */
        data class Conflict(val note: Note) : Result()
        data class Failed(val message: String) : Result()
    }

    /** What the note list shows under the title: the first line after it that has text. */
    fun snippet(lines: List<NoteDoc.Paragraph>): String? =
        lines.drop(1).firstOrNull { it.text.isNotBlank() }?.text?.trim()

    /** Only one shape goes to `records/modify`: one update of one Note record. */
    fun isNoteUpdate(body: JSONObject): Boolean {
        val ops = body.optJSONArray("operations") ?: return false
        if (ops.length() != 1 || body.optJSONObject("zoneID")?.optString("zoneName") != "Notes") return false
        val op = ops.optJSONObject(0) ?: return false
        val record = op.optJSONObject("record") ?: return false
        val fields = record.optJSONObject("fields") ?: return false
        return op.optString("operationType") == "update" &&
            record.optString("recordType") == "Note" &&
            UUID.matches(record.optString("recordName")) &&
            record.optString("recordChangeTag").isNotEmpty() &&
            fields.keys().asSequence().all { it in WRITTEN || it in EMPTY_FIELDS }
    }

    /**
     * The request the web app sends to change a note, from the record as last read. Every field
     * is copied as it was, except the text, the snippet and the modification time. A field this
     * app has not seen the web app send (an attachment's, a table's) stops it.
     */
    fun buildUpdate(record: JSONObject, textData: String, snippet: String, nowMs: Long): JSONObject {
        val fields = record.optJSONObject("fields") ?: throw NoteDoc.ReadOnly("the note was read without its fields")
        val tag = record.optString("recordChangeTag").ifEmpty { throw NoteDoc.ReadOnly("the note was read without its change tag") }
        val parent = record.optJSONObject("parent")?.optString("recordName")?.ifEmpty { null }
            ?: throw NoteDoc.ReadOnly("the note was read without its folder")
        val unknown = fields.keys().asSequence().filter { it !in WRITTEN }.sorted().toList()
        if (unknown.isNotEmpty()) throw NoteDoc.ReadOnly("the note has fields this app does not write: ${unknown.joinToString()}")
        val out = JSONObject()
        for (name in UPDATE_ORDER) {
            when {
                name == "ModificationDate" -> out.put(name, JSONObject().put("value", nowMs))
                name == "SnippetEncrypted" -> out.put(name, JSONObject().put("value", b64(snippet)))
                fields.has(name) -> {
                    val f = fields.optJSONObject(name)
                    if (f == null || !f.has("value")) throw NoteDoc.ReadOnly("the note's $name could not be read")
                    out.put(name, JSONObject().put("value", f.get("value")))
                }
            }
        }
        for (name in EMPTY_FIELDS) out.put(name, JSONObject())
        out.put("TextDataEncrypted", JSONObject().put("value", textData))
        val target = JSONObject().put("recordName", record.getString("recordName")).put("recordChangeTag", tag)
        val short = record.opt("shortGUID")
        if (short is String) target.put("shortGUID", short)
        target.put("fields", out)
        target.put("parent", JSONObject().put("recordName", parent))
        if (short !is String) target.put("createShortGUID", true)
        target.put("recordType", "Note")
        return JSONObject()
            .put("operations", JSONArray().put(JSONObject().put("operationType", "update").put("record", target)))
            .put("zoneID", JSONObject().put("zoneName", "Notes"))
    }

    private fun b64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

    private suspend fun lookup(session: IcloudSession, id: String): JSONObject {
        val body = JSONObject()
            .put("records", JSONArray().put(JSONObject().put("recordName", id)))
            .put("zoneID", JSONObject().put("zoneName", "Notes"))
        val records = session.notesCall("records/lookup", body).optJSONArray("records")
        val record = records?.optJSONObject(0)
        if (records == null || records.length() != 1 || record == null || record.optString("recordName") != id) {
            throw IllegalStateException("iCloud svarade inte med anteckningen")
        }
        record.optString("serverErrorCode").ifEmpty { null }?.let { throw IllegalStateException("iCloud: $it") }
        return record
    }

    /**
     * Change note [id] from [base] (what the editor started from) to [target]. If iCloud's copy
     * is no longer [base], nothing is sent: the person's change is never merged over another.
     */
    suspend fun save(session: IcloudSession, id: String, base: List<NoteDoc.Paragraph>, target: List<NoteDoc.Paragraph>): Result {
        require(UUID.matches(id)) { "not a note id" }
        val snippet = snippet(target) ?: return Result.Failed("En anteckning behöver minst en rad text under rubriken.")
        val record = lookup(session, id)
        if (record.optString("recordType") != "Note") return Result.Failed("Låsta anteckningar ändras inte här.")
        val fresh = Notes.parse(record) ?: return Result.Failed("Anteckningen är raderad.")
        val packed = fresh.packed ?: return Result.Failed("Anteckningen har ingen text att ändra.")
        val (edited, now) = withContext(Dispatchers.Default) {
            val doc = NoteDoc.parse(packed)
            val now = doc.paragraphs()
            if (now == target) return@withContext null to now
            if (now != base) return@withContext null to now
            doc.edit(target, REPLICA) to now
        }
        if (now == target) return Result.Saved(fresh) // already there (an earlier answer was lost)
        if (edited == null) return Result.Conflict(fresh)
        val request = buildUpdate(record, edited.encode(), snippet, System.currentTimeMillis())
        // The change is sent once. Whatever happens after this, it is never sent again blind: the
        // next save reads the note first and sees whether it took.
        val answer = session.notesCall("records/modify", request)
        val got = answer.optJSONArray("records")?.takeIf { it.length() == 1 }?.optJSONObject(0)
        got?.optString("serverErrorCode")?.ifEmpty { null }?.let { code ->
            return Result.Failed(if (code == "CONFLICT") "Anteckningen ändrades samtidigt någon annanstans. Försök igen." else "iCloud tog inte emot ändringen ($code).")
        }
        if (got != null && got.optString("recordName") == id && got.optString("recordType") == "Note" &&
            got.optString("recordChangeTag").let { it.isNotEmpty() && it != record.optString("recordChangeTag") }
        ) {
            val saved = Notes.parse(got)
            if (saved?.packed != null) return Result.Saved(saved)
            // An answer without the text: read it.
            return Result.Saved(Notes.parse(lookup(session, id)) ?: fresh)
        }
        return Result.Failed("iCloud bekräftade inte ändringen. Den sparas igen vid nästa ändring.")
    }
}

/**
 * One open note being edited: its lines, a debounced save, and what the person sees of it.
 * Saves run one at a time across the app, and a save that has started always finishes.
 */
class NoteEditor(
    val noteId: String,
    start: List<NoteDoc.Paragraph>,
    private val scope: CoroutineScope,
    private val saver: suspend (base: List<NoteDoc.Paragraph>, target: List<NoteDoc.Paragraph>) -> NoteWriter.Result,
    private val onSaved: (Note) -> Unit,
) {
    var base by mutableStateOf(start)
        private set
    var lines by mutableStateOf(start)
        private set
    var field by mutableStateOf(TextFieldValue(bodyText(start)))
    var status by mutableStateOf<String?>(null)
        private set

    /** The format chosen for the next typed text, with nothing selected; null follows the text. */
    var typing by mutableStateOf<NoteDoc.Fmt?>(null)
    var failed by mutableStateOf(false)
        private set
    private var job: Job? = null

    val dirty get() = lines != base

    /** New lines from the person. Saved after a short pause. */
    fun change(new: List<NoteDoc.Paragraph>, value: TextFieldValue? = null) {
        lines = new
        field = value ?: TextFieldValue(bodyText(new), field.selection.coerce(bodyText(new).length))
        schedule(SAVE_AFTER_MS)
    }

    /** Save now: the note is being left. */
    fun flush() {
        if (dirty) schedule(0)
    }

    /** iCloud's copy changed while nothing here was unsaved: show it. */
    fun reload(fresh: List<NoteDoc.Paragraph>) {
        if (dirty || fresh == base) return
        base = fresh
        lines = fresh
        field = TextFieldValue(bodyText(fresh), field.selection.coerce(bodyText(fresh).length))
    }

    private fun schedule(ms: Long) {
        job?.cancel()
        job = scope.launch {
            delay(ms)
            LOCK.withLock { withContext(NonCancellable) { run() } }
        }
    }

    private suspend fun run() {
        val target = lines
        if (target == base) return
        status = "Sparar…"
        failed = false
        val result = try {
            saver(base, target)
        } catch (e: IcloudSession.SignedOut) {
            NoteWriter.Result.Failed("Logga in på iCloud igen för att spara.")
        } catch (e: NoteDoc.ReadOnly) {
            NoteWriter.Result.Failed("Den här anteckningen kan inte ändras här.")
        } catch (e: Exception) {
            NoteWriter.Result.Failed("Kunde inte spara (${e.message ?: e.javaClass.simpleName}).")
        }
        when (result) {
            is NoteWriter.Result.Saved -> {
                base = target
                status = "Sparad i iCloud"
                onSaved(result.note)
            }
            is NoteWriter.Result.Conflict -> {
                val fresh = result.note.packed?.let { p -> runCatching { NoteDoc.parse(p).paragraphs() }.getOrNull() }
                onSaved(result.note)
                if (fresh != null) {
                    base = fresh
                    lines = fresh
                    field = TextFieldValue(bodyText(fresh))
                }
                status = "Anteckningen ändrades på en annan enhet. Den senaste versionen visas, gör om ändringen."
                failed = true
            }
            is NoteWriter.Result.Failed -> {
                status = result.message
                failed = true
            }
        }
    }

    companion object {
        private val LOCK = Mutex()
        private const val SAVE_AFTER_MS = 800L

        /** The text in the editor: every line after the title. */
        fun bodyText(lines: List<NoteDoc.Paragraph>) = lines.drop(1).joinToString("\n") { it.text }

        private fun TextRange.coerce(max: Int) = TextRange(start.coerceIn(0, max), end.coerceIn(0, max))
    }
}
