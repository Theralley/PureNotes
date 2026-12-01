package io.github.theralley.purenotes

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Note(
    val id: String,
    val title: String,
    /** The text after the title line, or null when it could not be read (or the note is locked). */
    val body: String?,
    val snippet: String,
    /** Milliseconds since 1970. */
    val modified: Long,
    val locked: Boolean,
    val folderId: String?,
    /** The lines after the title, with their paragraph styles (checklists, lists, headings). */
    val lines: List<NoteText.Line>? = null,
    /** The note's `TextDataEncrypted` as read, which an edit starts from. */
    val packed: String? = null,
    /** CloudKit's version of the record when it was read. */
    val changeTag: String? = null,
)

object Notes {

    const val CONTAINER_PATH = "/database/1/com.apple.notes/production/private"
    private val NOTE_TYPES = setOf("Note", "PasswordProtectedNote")

    /** The query for one page of notes, newest first, whole records (so the text comes along). */
    fun listQuery(marker: String?): JSONObject = JSONObject().apply {
        put("query", JSONObject().apply {
            put("recordType", "SearchIndexes")
            put("filterBy", JSONArray().put(JSONObject().apply {
                put("comparator", "EQUALS")
                put("fieldName", "indexName")
                put("fieldValue", JSONObject().put("value", "recents").put("type", "STRING"))
            }))
            put("sortBy", JSONArray().put(JSONObject().put("fieldName", "modTime").put("ascending", false)))
        })
        put("zoneID", JSONObject().put("zoneName", "Notes"))
        put("resultsLimit", 50)
        if (marker != null) put("continuationMarker", marker)
    }

    private fun field(record: JSONObject, name: String): Any? {
        val f = record.optJSONObject("fields")?.optJSONObject(name) ?: return null
        return if (f.has("value")) f.get("value") else null
    }

    /** A note from a CloudKit record, or null for anything that is not a live note. */
    fun parse(record: JSONObject): Note? {
        val type = record.optString("recordType")
        if (type !in NOTE_TYPES) return null
        val deleted = field(record, "Deleted")
        if (deleted == true || (deleted is Number && deleted.toInt() != 0)) return null
        val locked = type == "PasswordProtectedNote"
        val title = NoteText.decodePlain(field(record, "TitleEncrypted") as? String) ?: ""
        val snippet = NoteText.decodePlain(field(record, "SnippetEncrypted") as? String) ?: ""
        val packed = field(record, "TextDataEncrypted") as? String
        val text = if (!locked && packed != null) {
            try {
                NoteText.decode(packed)
            } catch (e: NoteText.ParseException) {
                null
            }
        } else null
        val body = text?.let { bodyOf(it) }
        val lines = if (text != null && packed != null) {
            try {
                NoteText.decodeLines(packed).drop(1).dropLastWhile { it.text.isBlank() }
            } catch (e: NoteText.ParseException) {
                null
            }
        } else null
        val folder = (field(record, "Folder") as? JSONObject)?.optString("recordName")
        val modified = (field(record, "ModificationDate") as? Number)?.toLong() ?: 0L
        return Note(
            id = record.getString("recordName"),
            title = title.ifBlank { text?.lineSequence()?.firstOrNull()?.trim().orEmpty() },
            body = body,
            snippet = snippet,
            modified = modified,
            locked = locked,
            folderId = folder,
            lines = lines,
            packed = if (locked) null else packed,
            changeTag = record.optString("recordChangeTag").ifEmpty { null },
        )
    }

    /** Everything after the first line, without the trailing newline. */
    private fun bodyOf(text: String): String {
        val nl = text.indexOf('\n')
        val rest = if (nl < 0) "" else text.substring(nl + 1)
        return rest.trimEnd('\n')
    }

    // --- The local copy, kept in the app's private storage ---

    fun save(file: File, notes: List<Note>) {
        val arr = JSONArray()
        for (n in notes) {
            arr.put(JSONObject().apply {
                put("id", n.id); put("title", n.title); put("body", n.body ?: JSONObject.NULL)
                put("snippet", n.snippet); put("modified", n.modified); put("locked", n.locked)
                put("folderId", n.folderId ?: JSONObject.NULL)
                n.packed?.let { put("packed", it) }
                n.changeTag?.let { put("changeTag", it) }
                n.lines?.let { ls ->
                    put("lines", JSONArray().apply {
                        for (l in ls) put(JSONArray().put(l.text).put(l.kind).put(l.checked).put(l.indent))
                    })
                }
            })
        }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(file)
    }

    fun load(file: File): List<Note> {
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Note(
                    id = o.getString("id"),
                    title = o.optString("title"),
                    body = if (o.isNull("body")) null else o.getString("body"),
                    snippet = o.optString("snippet"),
                    modified = o.optLong("modified"),
                    locked = o.optBoolean("locked"),
                    folderId = if (o.isNull("folderId")) null else o.getString("folderId"),
                    lines = o.optJSONArray("lines")?.let { ls ->
                        (0 until ls.length()).map { j ->
                            val l = ls.getJSONArray(j)
                            NoteText.Line(l.getString(0), l.getInt(1), l.getBoolean(2), l.optInt(3))
                        }
                    },
                    packed = o.optString("packed").ifEmpty { null },
                    changeTag = o.optString("changeTag").ifEmpty { null },
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }
}
