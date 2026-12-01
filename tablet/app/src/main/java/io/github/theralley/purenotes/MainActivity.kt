package io.github.theralley.purenotes

import android.os.Bundle
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {

    private lateinit var session: IcloudSession
    private val state = AppState()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val cache = File(filesDir, "notes.json")
        state.notes = Notes.load(cache)
        state.cacheFile = cache

        session = IcloudSession(this) { account ->
            state.signedIn = account != null
            if (account != null) {
                state.showLogin = false
                if (!state.syncedThisLaunch) state.requestSync = true
            }
        }

        setContent {
            NotesTheme { App(state, session) }
        }
    }

    override fun onDestroy() {
        (session.webView.parent as? ViewGroup)?.removeView(session.webView)
        session.webView.destroy()
        super.onDestroy()
    }
}

class AppState {
    var notes by mutableStateOf<List<Note>>(emptyList())
    var signedIn by mutableStateOf(false)
    var showLogin by mutableStateOf(false)
    var syncing by mutableStateOf(false)
    var syncCount by mutableStateOf(0)
    var message by mutableStateOf<String?>(null)
    var selectedId by mutableStateOf<String?>(null)
    var query by mutableStateOf("")
    var requestSync by mutableStateOf(false)
    var syncedThisLaunch = false
    lateinit var cacheFile: File
}

private suspend fun sync(state: AppState, session: IcloudSession) {
    if (state.syncing) return
    state.syncing = true
    state.syncCount = 0
    state.message = null
    try {
        val all = mutableListOf<Note>()
        var marker: String? = null
        for (page in 0 until MAX_PAGES) {
            val answer = session.notesCall("records/query", Notes.listQuery(marker))
            val records = answer.optJSONArray("records")
            if (records != null) {
                for (i in 0 until records.length()) {
                    records.optJSONObject(i)?.let(Notes::parse)?.let(all::add)
                }
            }
            state.syncCount = all.size
            marker = answer.optString("continuationMarker").ifBlank { null }
            if (marker == null) break
        }
        val unique = all.distinctBy { it.id }.sortedByDescending { it.modified }
        withContext(Dispatchers.IO) { Notes.save(state.cacheFile, unique) }
        state.notes = unique
        state.syncedThisLaunch = true
        state.message = null
    } catch (e: IcloudSession.SignedOut) {
        state.message = "Logga in på iCloud för att hämta anteckningarna"
        state.showLogin = true
    } catch (e: Exception) {
        state.message = "Kunde inte hämta från iCloud (${e.message ?: e.javaClass.simpleName}). Dra nedåt för att försöka igen."
    } finally {
        state.syncing = false
    }
}

private const val MAX_PAGES = 60

@Composable
private fun App(state: AppState, session: IcloudSession) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val attachments = androidx.compose.runtime.remember { AttachmentStore(session, File(context.filesDir, "attachments")) }
    val c = LocalNotesColors.current
    LaunchedEffect(state.requestSync) {
        if (state.requestSync) {
            state.requestSync = false
            scope.launch { sync(state, session) }
        }
    }

    Box(Modifier.fillMaxSize().background(c.groupedBackground)) {
        // The WebView is always attached, so the page (and its session) stays alive. It is only
        // shown while the person signs in.
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            if (state.showLogin) {
                Row(
                    Modifier.fillMaxWidth().background(c.groupedBackground).padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { state.showLogin = false }) { Text("Avbryt", color = c.accent) }
                    Text(
                        "Logga in på iCloud",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        color = c.label,
                    )
                    Spacer(Modifier.width(80.dp))
                }
            }
            // MATCH_PARENT matters: with Compose's default WRAP_CONTENT the WebView resolves CSS
            // percentage heights to zero, and icloud.com (html/body height 100%) renders blank.
            AndroidView(factory = {
                session.webView.apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                }
            }, modifier = Modifier.fillMaxSize())
        }
        if (!state.showLogin) {
            NotesScreen(
                state,
                onRefresh = { scope.launch { sync(state, session) } },
                onSignIn = { state.showLogin = true },
                onSignOut = {
                    session.signOut()
                    attachments.clear()
                    state.notes = emptyList()
                    state.cacheFile.delete()
                    state.selectedId = null
                    state.syncedThisLaunch = false
                    state.message = "Utloggad. Anteckningarna är borttagna från plattan."
                },
                loadAttachments = { list -> attachments.load(list) },
                editorFor = { note, lines ->
                    NoteEditor(
                        note.id, lines, scope,
                        saver = { base, target -> NoteWriter.save(session, note.id, base, target) },
                        onSaved = { saved ->
                            val keep = state.notes.firstOrNull { it.id == saved.id }
                            val merged = saved.copy(folderId = saved.folderId ?: keep?.folderId)
                            state.notes = (listOf(merged) + state.notes.filter { it.id != saved.id })
                                .sortedByDescending { it.modified }
                            val snapshot = state.notes
                            scope.launch(Dispatchers.IO) { Notes.save(state.cacheFile, snapshot) }
                        },
                    )
                },
            )
        }
    }
}
