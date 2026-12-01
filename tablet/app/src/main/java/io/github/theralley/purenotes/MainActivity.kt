package io.github.theralley.purenotes

import android.os.Bundle
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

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
            val dark = isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                App(state, session)
            }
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
        state.message = "${unique.size} anteckningar hämtade från iCloud"
    } catch (e: IcloudSession.SignedOut) {
        state.message = "Logga in på iCloud för att hämta anteckningarna"
        state.showLogin = true
    } catch (e: Exception) {
        state.message = "Kunde inte hämta: ${e.message ?: e.javaClass.simpleName}"
    } finally {
        state.syncing = false
    }
}

private const val MAX_PAGES = 60

@Composable
private fun App(state: AppState, session: IcloudSession) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(state.requestSync) {
        if (state.requestSync) {
            state.requestSync = false
            scope.launch { sync(state, session) }
        }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // The WebView is always attached, so the page (and its session) stays alive. It is only
        // shown while the person signs in.
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            if (state.showLogin) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Logga in på iCloud. Inloggningen stannar i appen.",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    TextButton(onClick = { state.showLogin = false }) { Text("Stäng") }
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
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                NotesScreen(state, onSync = {
                    if (session.account == null) state.showLogin = true else scope.launch { sync(state, session) }
                }, onSignOut = {
                    session.signOut()
                    state.notes = emptyList()
                    state.cacheFile.delete()
                    state.selectedId = null
                    state.syncedThisLaunch = false
                    state.message = "Utloggad. Anteckningarna är borttagna från plattan."
                })
            }
        }
    }
}

@Composable
private fun NotesScreen(state: AppState, onSync: () -> Unit, onSignOut: () -> Unit) {
    val selected = state.notes.firstOrNull { it.id == state.selectedId }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val wide = maxWidth >= 840.dp
        if (wide) {
            Row(Modifier.fillMaxSize()) {
                NoteList(state, onSync, onSignOut, Modifier.width(380.dp).fillMaxHeight())
                VerticalDivider()
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    if (selected != null) NoteDetail(selected, showBack = false) { state.selectedId = null }
                    else Text(
                        "Välj en anteckning",
                        Modifier.align(Alignment.Center),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else if (selected != null) {
            BackHandler { state.selectedId = null }
            NoteDetail(selected, showBack = true) { state.selectedId = null }
        } else {
            NoteList(state, onSync, onSignOut, Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun NoteList(state: AppState, onSync: () -> Unit, onSignOut: () -> Unit, modifier: Modifier) {
    var menu by remember { mutableStateOf(false) }
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Anteckningar", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f))
            TextButton(onClick = onSync, enabled = !state.syncing) {
                Text(if (state.signedIn) "Uppdatera" else "Logga in")
            }
            if (state.signedIn) TextButton(onClick = { menu = !menu }) { Text("…") }
        }
        if (menu) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.End) {
                Button(onClick = { menu = false; onSignOut() }) { Text("Logga ut och rensa plattan") }
            }
        }
        if (state.syncing) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
            Text("Hämtar… ${state.syncCount}", Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall)
        }
        state.message?.let {
            Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedTextField(
            value = state.query,
            onValueChange = { state.query = it },
            placeholder = { Text("Sök") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        )
        val q = state.query.trim()
        val shown = if (q.isEmpty()) state.notes else state.notes.filter {
            it.title.contains(q, true) || (it.body?.contains(q, true) ?: false)
        }
        if (state.notes.isEmpty() && !state.syncing) {
            Text(
                "Inga anteckningar ännu. Tryck på \"Logga in\" och logga in med ditt Apple-ID.",
                Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(Modifier.fillMaxSize()) {
            for ((group, notes) in grouped(shown)) {
                item(key = "h-$group") {
                    Text(group.uppercase(), Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(notes, key = { it.id }) { note ->
                    NoteRow(note, note.id == state.selectedId) { state.selectedId = note.id }
                    HorizontalDivider(Modifier.padding(start = 16.dp))
                }
            }
        }
    }
}

@Composable
private fun NoteRow(note: Note, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.background
    Column(Modifier.fillMaxWidth().background(bg).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text((if (note.locked) "🔒 " else "") + note.title.ifBlank { "Ny anteckning" },
            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row {
            Text(shortDate(note.modified), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Text(note.snippet.ifBlank { note.body?.lineSequence()?.firstOrNull { it.isNotBlank() }.orEmpty() },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun NoteDetail(note: Note, showBack: Boolean, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
        if (showBack) TextButton(onClick = onBack) { Text("‹ Anteckningar") }
        Text(longDate(note.modified), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(4.dp))
        SelectionContainer {
            Column {
                Text(note.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(vertical = 8.dp))
                when {
                    note.locked -> Text("Låst anteckning. Den kan bara öppnas på en Apple-enhet.")
                    note.body == null -> Text("Texten i den här anteckningen kunde inte läsas.")
                    else -> Text(note.body, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

private fun grouped(notes: List<Note>): List<Pair<String, List<Note>>> {
    val now = System.currentTimeMillis()
    val day = 24L * 3600 * 1000
    val out = LinkedHashMap<String, MutableList<Note>>()
    val month = SimpleDateFormat("LLLL yyyy", Locale("sv", "SE"))
    for (n in notes) {
        val age = now - n.modified
        val key = when {
            age < day -> "Senaste dygnet"
            age < 7 * day -> "Senaste 7 dagarna"
            age < 30 * day -> "Senaste 30 dagarna"
            else -> month.format(Date(n.modified))
        }
        out.getOrPut(key) { mutableListOf() }.add(n)
    }
    return out.map { it.key to it.value }
}

private fun shortDate(ms: Long): String {
    val cal = Calendar.getInstance()
    val today = cal.get(Calendar.DAY_OF_YEAR) to cal.get(Calendar.YEAR)
    cal.timeInMillis = ms
    val same = (cal.get(Calendar.DAY_OF_YEAR) to cal.get(Calendar.YEAR)) == today
    return SimpleDateFormat(if (same) "HH:mm" else "yyyy-MM-dd", Locale("sv", "SE")).format(Date(ms))
}

private fun longDate(ms: Long): String =
    SimpleDateFormat("d MMMM yyyy 'kl.' HH:mm", Locale("sv", "SE")).format(Date(ms))
