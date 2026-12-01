package io.github.theralley.purenotes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.offset
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/*
 * The look follows Apple Notes on iPad, using the iOS/iPadOS system colours and text styles
 * (Human Interface Guidelines: grouped background colours, Dynamic Type sizes). Type is the
 * platform's own system face: Apple's SF fonts are not ours to ship.
 *
 * Contrast (WCAG): accent #946000 on white 5.3:1, on grouped #F2F2F7 4.8:1; dark accent #FFD60A on
 * #1C1C1E 12.1:1; secondary #6D6D72 on white 5.1:1, dark #8E8E93 on #1C1C1E 5.2:1.
 */
@Immutable
data class NotesColors(
    val groupedBackground: Color,
    val card: Color,
    val label: Color,
    val secondaryLabel: Color,
    val separator: Color,
    val accent: Color,
    val selection: Color,
    val searchFill: Color,
    val destructive: Color,
)

private val Light = NotesColors(
    groupedBackground = Color(0xFFF2F2F7),
    card = Color.White,
    label = Color.Black,
    secondaryLabel = Color(0xFF6D6D72),
    separator = Color(0xFFC6C6C8),
    accent = Color(0xFF946000),
    selection = Color(0xFFFFF4CC),
    searchFill = Color(0x1F767680),
    destructive = Color(0xFFD70015),
)

private val Dark = NotesColors(
    groupedBackground = Color.Black,
    card = Color(0xFF1C1C1E),
    label = Color.White,
    secondaryLabel = Color(0xFF8E8E93),
    separator = Color(0xFF38383A),
    accent = Color(0xFFFFD60A),
    selection = Color(0xFF4A3B00),
    searchFill = Color(0x3D767680),
    destructive = Color(0xFFFF6961),
)

val LocalNotesColors = staticCompositionLocalOf { Light }

internal object Type {
    val largeTitle = TextStyle(fontSize = 34.sp, lineHeight = 41.sp, fontWeight = FontWeight.Bold)
    val title2 = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
    val noteTitle = TextStyle(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)
    val headline = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    val body = TextStyle(fontSize = 17.sp, lineHeight = 24.sp)
    val subhead = TextStyle(fontSize = 15.sp, lineHeight = 20.sp)
    val footnote = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
}

@Composable
fun NotesTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val c = if (dark) Dark else Light
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = c.accent,
        background = c.groupedBackground,
        surface = c.card,
        onSurface = c.label,
        onBackground = c.label,
        surfaceContainer = c.card,
    )
    CompositionLocalProvider(LocalNotesColors provides c) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

@Composable
fun NotesScreen(
    state: AppState,
    onRefresh: () -> Unit,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    editorFor: (Note, List<NoteDoc.Paragraph>) -> NoteEditor,
    loadAttachments: suspend (Collection<RichText.Attachment>) -> Map<String, AttView>,
) {
    val c = LocalNotesColors.current
    val selected = state.notes.firstOrNull { it.id == state.selectedId }
    BoxWithConstraints(Modifier.fillMaxSize().background(c.groupedBackground).safeDrawingPadding()) {
        // A two-pane split view, like Mail. Portrait on this tablet
        // is 753 dp, so the split starts at 700 dp.
        val wide = maxWidth >= 700.dp
        val listWidth = if (maxWidth >= 1000.dp) 380.dp else 320.dp
        if (wide) {
            Row(Modifier.fillMaxSize()) {
                NoteList(state, onRefresh, onSignIn, onSignOut,
                    Modifier.width(listWidth).fillMaxHeight())
                Box(Modifier.width(1.dp).fillMaxHeight().background(c.separator))
                Box(Modifier.weight(1f).fillMaxHeight().background(c.card)) {
                    if (selected != null) NoteDetail(selected, showBack = false, state.signedIn, editorFor, loadAttachments) { state.selectedId = null }
                    else EmptyDetail(state)
                }
            }
        } else if (selected != null) {
            BackHandler { state.selectedId = null }
            Box(Modifier.fillMaxSize().background(c.card)) {
                NoteDetail(selected, showBack = true, state.signedIn, editorFor, loadAttachments) { state.selectedId = null }
            }
        } else {
            NoteList(state, onRefresh, onSignIn, onSignOut, Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun EmptyDetail(state: AppState) {
    val c = LocalNotesColors.current
    Text(
        if (state.notes.isEmpty()) "" else "Ingen anteckning vald",
        Modifier.fillMaxSize().padding(top = 200.dp),
        style = Type.subhead, color = c.secondaryLabel, textAlign = TextAlign.Center,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NoteList(
    state: AppState,
    onRefresh: () -> Unit,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier,
) {
    val c = LocalNotesColors.current
    var confirmSignOut by remember { mutableStateOf(false) }

    Column(modifier) {
        // Toolbar: actions on the current view, monochrome in the accent.
        Row(
            Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            if (!state.signedIn) {
                TextButton(onClick = onSignIn) { Text("Logga in", style = Type.headline, color = c.accent) }
            }
            MoreMenu(state, onRefresh, onSignIn, onAskSignOut = { confirmSignOut = true })
        }
        Text(
            "Anteckningar", style = Type.largeTitle, color = c.label,
            modifier = Modifier.padding(horizontal = 20.dp).semantics { heading() },
        )
        SearchField(state.query, { state.query = it }, Modifier.padding(horizontal = 16.dp, vertical = 10.dp))

        val q = state.query.trim()
        val shown = if (q.isEmpty()) state.notes else state.notes.filter {
            it.title.contains(q, true) || (it.body?.contains(q, true) ?: false)
        }

        PullToRefreshBox(
            isRefreshing = state.syncing,
            onRefresh = { if (state.signedIn) onRefresh() else onSignIn() },
            modifier = Modifier.weight(1f),
        ) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                if (state.notes.isEmpty() && !state.syncing) {
                    item {
                        Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Inga anteckningar", style = Type.title2, color = c.label)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Logga in med ditt Apple-konto för att läsa dina anteckningar från iCloud.",
                                style = Type.subhead, color = c.secondaryLabel, textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(12.dp))
                            TextButton(onClick = onSignIn) { Text("Logga in", style = Type.headline, color = c.accent) }
                        }
                    }
                } else if (shown.isEmpty() && q.isNotEmpty()) {
                    item {
                        Text("Inga träffar för \"$q\"", Modifier.fillMaxWidth().padding(32.dp),
                            style = Type.subhead, color = c.secondaryLabel, textAlign = TextAlign.Center)
                    }
                }
                for ((group, notes) in grouped(shown)) {
                    item(key = "h-$group") {
                        Text(group, style = Type.title2, color = c.label,
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 8.dp)
                                .semantics { heading() })
                    }
                    // Inset grouped section: one rounded card per group.
                    item(key = "g-$group") {
                        Column(
                            Modifier.padding(horizontal = 16.dp).fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp)).background(c.card),
                        ) {
                            notes.forEachIndexed { i, note ->
                                NoteRow(note, note.id == state.selectedId) { state.selectedId = note.id }
                                if (i < notes.lastIndex) {
                                    Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(0.5.dp).background(c.separator))
                                }
                            }
                        }
                    }
                }
            }
        }
        StatusBar(state)
    }

    if (confirmSignOut) {
        // A destructive, irreversible action gets a warning and a Cancel.
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Logga ut från iCloud?") },
            text = { Text("Inloggningen och kopian av anteckningarna tas bort från den här plattan. Anteckningarna i iCloud påverkas inte.") },
            confirmButton = {
                TextButton(onClick = { confirmSignOut = false; onSignOut() }) {
                    Text("Logga ut", color = c.destructive, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmSignOut = false }) { Text("Avbryt", color = c.accent) }
            },
            containerColor = c.card,
        )
    }
}

@Composable
private fun MoreMenu(state: AppState, onRefresh: () -> Unit, onSignIn: () -> Unit, onAskSignOut: () -> Unit) {
    val c = LocalNotesColors.current
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Filled.MoreVert, contentDescription = "Fler alternativ", tint = c.accent,
                modifier = Modifier.rotate(90f))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = c.card) {
            if (state.signedIn) {
                DropdownMenuItem(text = { Text("Uppdatera från iCloud") }, enabled = !state.syncing,
                    onClick = { open = false; onRefresh() })
                DropdownMenuItem(text = { Text("Logga ut…", color = c.destructive) },
                    onClick = { open = false; onAskSignOut() })
            } else {
                DropdownMenuItem(text = { Text("Logga in på iCloud") }, onClick = { open = false; onSignIn() })
            }
        }
    }
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit, modifier: Modifier) {
    val c = LocalNotesColors.current
    Row(
        modifier.fillMaxWidth().heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp)).background(c.searchFill)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = c.secondaryLabel, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Box(Modifier.weight(1f).padding(vertical = 9.dp)) {
            if (value.isEmpty()) Text("Sök", style = Type.body, color = c.secondaryLabel)
            BasicTextField(
                value = value, onValueChange = onChange, singleLine = true,
                textStyle = Type.body.copy(color = c.label),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Sök i anteckningar" },
            )
        }
        if (value.isNotEmpty()) {
            IconButton(onClick = { onChange("") }, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Filled.Clear, contentDescription = "Rensa sökningen", tint = c.secondaryLabel,
                    modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun NoteRow(note: Note, selected: Boolean, onClick: () -> Unit) {
    val c = LocalNotesColors.current
    Column(
        Modifier.fillMaxWidth().background(if (selected) c.selection else c.card)
            .clickable(onClick = onClick).heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (note.locked) {
                Icon(Icons.Filled.Lock, contentDescription = "Låst", tint = c.secondaryLabel, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(note.title.ifBlank { "Ny anteckning" }, style = Type.headline, color = c.label,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(2.dp))
        Row {
            Text(shortDate(note.modified), style = Type.subhead, color = c.label.copy(alpha = 0.85f))
            Spacer(Modifier.width(8.dp))
            Text(
                previewOf(note), style = Type.subhead, color = c.secondaryLabel,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun previewOf(note: Note): String = when {
    note.locked -> "Låst"
    else -> note.snippet.replace("\ufffc", "").ifBlank {
        note.body?.lineSequence()?.map { it.replace("\ufffc", "").trim() }?.firstOrNull { it.isNotEmpty() } ?: "Ingen ytterligare text"
    }
}

@Composable
private fun StatusBar(state: AppState) {
    val c = LocalNotesColors.current
    val text = when {
        state.syncing -> if (state.syncCount > 0) "Hämtar… ${state.syncCount}" else "Hämtar från iCloud…"
        state.message != null -> state.message!!
        else -> countLabel(state.notes.size)
    }
    Box(Modifier.fillMaxWidth().background(c.groupedBackground).padding(vertical = 10.dp)) {
        Text(text, Modifier.align(Alignment.Center), style = Type.footnote, color = c.secondaryLabel,
            textAlign = TextAlign.Center, maxLines = 2)
    }
}

private fun countLabel(n: Int) = if (n == 1) "1 anteckning" else "$n anteckningar"

@Composable
private fun NoteDetail(
    note: Note,
    showBack: Boolean,
    signedIn: Boolean,
    editorFor: (Note, List<NoteDoc.Paragraph>) -> NoteEditor,
    loadAttachments: suspend (Collection<RichText.Attachment>) -> Map<String, AttView>,
    onBack: () -> Unit,
) {
    val c = LocalNotesColors.current
    // The note as ICLOUD-SDK reads it. Only a note it may change gets an editor.
    val doc = remember(note.id, note.packed) {
        note.packed?.let { p -> runCatching { NoteDoc.parse(p) }.getOrNull() }
    }
    val editable = signedIn && !note.locked && doc != null && doc.readOnly == null
    val editor = if (editable && doc != null) remember(note.id) { editorFor(note, doc.paragraphs()) } else null
    if (editor != null && doc != null) {
        LaunchedEffect(note.packed) { editor.reload(doc.paragraphs()) }
        DisposableEffect(note.id) { onDispose { editor.flush() } }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (showBack) {
                Row(
                    Modifier.heightIn(min = 44.dp).clickable(onClick = onBack).padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.KeyboardArrowLeft, contentDescription = null, tint = c.accent, modifier = Modifier.size(32.dp))
                    Text("Anteckningar", style = Type.body, color = c.accent)
                }
            }
            Spacer(Modifier.weight(1f))
            if (editor != null) {
                IconButton(onClick = { toggleChecklistAtCursor(editor) }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = "Checklista på den här raden", tint = c.accent)
                }
            }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 28.dp)) {
                Text(longDate(note.modified), Modifier.fillMaxWidth(), style = Type.footnote,
                    color = c.secondaryLabel, textAlign = TextAlign.Center)
                val status = editor?.status
                if (status != null) {
                    Text(status, Modifier.fillMaxWidth().padding(top = 4.dp), style = Type.footnote,
                        color = if (editor.failed) c.destructive else c.secondaryLabel, textAlign = TextAlign.Center)
                }
                Spacer(Modifier.height(14.dp))
                Text(note.title, style = Type.noteTitle, color = c.label, modifier = Modifier.semantics { heading() })
                Spacer(Modifier.height(10.dp))
                when {
                    note.locked -> Text("Den här anteckningen är låst. Öppna den på en Apple-enhet.",
                        style = Type.body, color = c.secondaryLabel)
                    editor != null -> EditableBody(editor)
                    note.body == null -> Text("Texten i den här anteckningen kunde inte läsas.",
                        style = Type.body, color = c.secondaryLabel)
                    else -> {
                        val rich = remember(note.id, note.packed) {
                            note.packed?.let { p -> runCatching { RichText.body(RichText.decode(p)) }.getOrNull() }
                        }
                        val why = when {
                            !signedIn -> "Logga in på iCloud för att ändra anteckningen."
                            doc?.readOnly != null || doc == null -> "Ändra den här anteckningen på en Apple-enhet: den har " +
                                (if (rich != null) readOnlyReason(rich) else "innehåll som appen inte kan skriva") + "."
                            else -> null
                        }
                        if (why != null) {
                            Text(why, Modifier.padding(bottom = 12.dp), style = Type.footnote, color = c.secondaryLabel)
                        }
                        when {
                            rich != null -> RichBody(rich, loadAttachments)
                            note.lines != null -> SelectionContainer { StyledLines(note.lines) }
                            else -> SelectionContainer { Text(note.body, style = Type.body, color = c.label) }
                        }
                    }
                }
                Spacer(Modifier.height(48.dp))
            }
        }
    }
}

/** The text after the title, editable, with Notes' round checkboxes in front of checklist lines. */
@Composable
private fun EditableBody(editor: NoteEditor) {
    val c = LocalNotesColors.current
    val density = LocalDensity.current
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val transform = remember(editor.lines, c) { LineStyles(editor.lines, c) }
    Box(Modifier.fillMaxWidth()) {
        BasicTextField(
            value = editor.field,
            onValueChange = { applyEdit(editor, it) },
            textStyle = Type.body.copy(color = c.label),
            cursorBrush = SolidColor(c.accent),
            visualTransformation = transform,
            onTextLayout = { layout = it },
            modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp)
                .semantics { contentDescription = "Anteckningens text" },
        )
        val l = layout
        if (l != null) {
            var at = 0
            val length = l.layoutInput.text.length
            for ((k, p) in editor.lines.drop(1).withIndex()) {
                if (at > length) break
                if (p.kind == "checklist") {
                    val line = l.getLineForOffset(at)
                    val mid = (l.getLineTop(line) + l.getLineBottom(line)) / 2
                    val index = k + 1
                    Box(
                        Modifier.offset(x = (-8).dp, y = with(density) { mid.toDp() } - 20.dp).size(40.dp)
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .clickable { toggleChecked(editor, index) }
                            .semantics {
                                contentDescription = (if (p.checked) "Klar: " else "Inte klar: ") + p.text
                            },
                        contentAlignment = Alignment.Center,
                    ) { CheckCircle(p.checked) }
                }
                at += p.text.length + 1
            }
        }
    }
}

/** Checklist lines indented past their checkbox, ticked ones dimmed, extra title lines bold. */
private class LineStyles(val lines: List<NoteDoc.Paragraph>, val c: NotesColors) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val b = AnnotatedString.Builder(text)
        var at = 0
        for (p in lines.drop(1)) {
            val end = at + p.text.length
            if (end > text.length) break
            val paragraphEnd = minOf(end + 1, text.length)
            if (p.kind == "checklist") {
                if (paragraphEnd > at) {
                    b.addStyle(ParagraphStyle(textIndent = TextIndent(firstLine = 30.sp, restLine = 30.sp)), at, paragraphEnd)
                }
                if (p.checked && end > at) b.addStyle(SpanStyle(color = c.secondaryLabel), at, end)
            } else if (p.kind == "title" && end > at) {
                b.addStyle(SpanStyle(fontWeight = FontWeight.Bold), at, end)
            }
            at = end + 1
        }
        return TransformedText(b.toAnnotatedString(), OffsetMapping.Identity)
    }
}

private fun toggleChecked(editor: NoteEditor, index: Int) {
    val lines = editor.lines.toMutableList()
    val p = lines.getOrNull(index) ?: return
    if (p.kind != "checklist") return
    lines[index] = p.copy(checked = !p.checked)
    editor.change(lines, editor.field)
}

/** The checklist button: the line with the cursor becomes a checklist item, or plain text again. */
private fun toggleChecklistAtCursor(editor: NoteEditor) {
    val text = editor.field.text
    val cursor = editor.field.selection.start.coerceIn(0, text.length)
    val index = text.substring(0, cursor).count { it == '\n' } + 1
    val lines = editor.lines.toMutableList()
    val p = lines.getOrNull(index) ?: return
    lines[index] = if (p.kind == "checklist") NoteDoc.Paragraph(p.text, "body") else NoteDoc.Paragraph(p.text, "checklist")
    editor.change(lines, editor.field)
}

/**
 * Typing: the new text's lines are matched to the old ones so each keeps its kind and tick. A
 * line made by Enter continues the list it was made from, and Enter on an empty checklist item
 * ends the list instead, as in Notes.
 */
private fun applyEdit(editor: NoteEditor, value: TextFieldValue) {
    val oldText = editor.field.text
    if (value.text == oldText) {
        editor.field = value
        return
    }
    val lines = editor.lines
    if (value.text.length == oldText.length + 1 && value.selection.collapsed) {
        val p = value.selection.start - 1
        if (p >= 0 && value.text[p] == '\n' && value.text.removeRange(p, p + 1) == oldText) {
            val index = oldText.substring(0, p).count { it == '\n' } + 1
            val line = lines.getOrNull(index)
            if (line != null && line.kind == "checklist" && line.text.isEmpty()) {
                val out = lines.toMutableList()
                out[index] = NoteDoc.Paragraph("", "body")
                editor.change(out, TextFieldValue(oldText, TextRange(p)))
                return
            }
        }
    }
    val old = lines.drop(1)
    val texts = value.text.split("\n")
    val out = mutableListOf(lines[0])
    for (op in SequenceMatcher(old.map { it.text }, texts).opcodes()) {
        when (op.tag) {
            "equal" -> for (k in 0 until op.i2 - op.i1) out.add(old[op.i1 + k])
            "replace", "insert" -> for (k in 0 until op.j2 - op.j1) {
                val t = texts[op.j1 + k]
                if (op.tag == "replace" && k < op.i2 - op.i1) {
                    out.add(old[op.i1 + k].copy(text = t))
                } else {
                    val from = if (out.size > 1) out.last() else old.getOrNull(op.i1)
                    out.add(NoteDoc.Paragraph(t, if (from?.kind == "checklist") "checklist" else "body"))
                }
            }
        }
    }
    editor.change(out, value)
}

/** A note's lines as Notes draws them: checklists with round checkboxes, lists, headings. */
@Composable
private fun StyledLines(lines: List<NoteText.Line>) {
    val c = LocalNotesColors.current
    var number = 0
    Column {
        for (line in lines) {
            number = if (line.kind == NoteText.NUMBERED) number + 1 else 0
            val indent = (line.indent * 24).dp
            when (line.kind) {
                NoteText.CHECKLIST -> Row(
                    Modifier.padding(start = indent, top = 3.dp, bottom = 3.dp)
                        .semantics(mergeDescendants = true) {
                            contentDescription = (if (line.checked) "Klar: " else "Inte klar: ") + line.text
                        },
                    verticalAlignment = Alignment.Top,
                ) {
                    CheckCircle(line.checked)
                    Spacer(Modifier.width(10.dp))
                    Text(line.text, style = Type.body,
                        color = if (line.checked) c.secondaryLabel else c.label,
                        modifier = Modifier.padding(top = 1.dp))
                }
                NoteText.BULLETED, NoteText.DASHED, NoteText.NUMBERED -> Row(Modifier.padding(start = indent)) {
                    val marker = when (line.kind) {
                        NoteText.BULLETED -> "•"
                        NoteText.DASHED -> "–"
                        else -> "$number."
                    }
                    Text(marker, style = Type.body, color = c.label, modifier = Modifier.width(26.dp))
                    Text(line.text, style = Type.body, color = c.label)
                }
                NoteText.HEADING -> Text(line.text, style = Type.title2, color = c.label,
                    modifier = Modifier.padding(top = 8.dp, bottom = 2.dp).semantics { heading() })
                NoteText.SUBHEADING -> Text(line.text, style = Type.headline.copy(fontSize = 19.sp), color = c.label,
                    modifier = Modifier.padding(top = 6.dp, bottom = 2.dp).semantics { heading() })
                NoteText.TITLE -> Text(line.text, style = Type.noteTitle, color = c.label)
                NoteText.MONO -> Text(line.text,
                    style = Type.body.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 15.sp),
                    color = c.label, modifier = Modifier.padding(start = indent))
                else -> Text(line.text.ifEmpty { " " }, style = Type.body, color = c.label,
                    modifier = Modifier.padding(start = indent))
            }
        }
    }
}

@Composable
internal fun CheckCircle(checked: Boolean) {
    val c = LocalNotesColors.current
    Box(
        Modifier.padding(top = 1.dp).size(22.dp).clip(androidx.compose.foundation.shape.CircleShape)
            .then(
                if (checked) Modifier.background(c.accent)
                else Modifier.border(1.5.dp, c.secondaryLabel, androidx.compose.foundation.shape.CircleShape)
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) Icon(Icons.Filled.Check, contentDescription = null, tint = c.card, modifier = Modifier.size(16.dp))
    }
}

private fun grouped(notes: List<Note>): List<Pair<String, List<Note>>> {
    // Calendar days, as Notes groups them: today, yesterday, then the previous 7 and 30 days.
    val day = 24L * 3600 * 1000
    val midnight = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val out = LinkedHashMap<String, MutableList<Note>>()
    val month = SimpleDateFormat("LLLL yyyy", Locale("sv", "SE"))
    for (n in notes) {
        val key = when {
            n.modified >= midnight -> "I dag"
            n.modified >= midnight - day -> "I går"
            n.modified >= midnight - 7 * day -> "Föregående 7 dagar"
            n.modified >= midnight - 30 * day -> "Föregående 30 dagar"
            else -> month.format(Date(n.modified)).replaceFirstChar { it.uppercase() }
        }
        out.getOrPut(key) { mutableListOf() }.add(n)
    }
    return out.map { it.key to it.value }
}

private val sv = Locale("sv", "SE")

private fun shortDate(ms: Long): String {
    val then = Calendar.getInstance().apply { timeInMillis = ms }
    val now = Calendar.getInstance()
    val sameYear = then.get(Calendar.YEAR) == now.get(Calendar.YEAR)
    val days = ((now.timeInMillis - ms) / (24L * 3600 * 1000)).toInt()
    return when {
        sameYear && then.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR) ->
            SimpleDateFormat("HH:mm", sv).format(Date(ms))
        sameYear && now.get(Calendar.DAY_OF_YEAR) - then.get(Calendar.DAY_OF_YEAR) == 1 -> "i går"
        days < 7 -> SimpleDateFormat("EEEE", sv).format(Date(ms))
        else -> SimpleDateFormat("yyyy-MM-dd", sv).format(Date(ms))
    }
}

private fun longDate(ms: Long): String = SimpleDateFormat("d MMMM yyyy 'kl.' HH:mm", sv).format(Date(ms))

/** What in a note this app shows but cannot write, in words. */
private fun readOnlyReason(lines: List<RichText.Line>): String {
    val what = LinkedHashSet<String>()
    for (l in lines) {
        for (a in l.attachments.values) what.add(
            when {
                a.uti == "com.apple.notes.table" -> "tabeller"
                a.uti.contains("hashtag") || a.uti.contains("inlinetextattachment") -> "taggar"
                a.uti.contains("audio") -> "ljud"
                else -> "bilagor"
            }
        )
        when (l.kind) {
            NoteText.HEADING, NoteText.SUBHEADING -> what.add("rubriker")
            NoteText.BULLETED, NoteText.DASHED, NoteText.NUMBERED -> what.add("listor")
            NoteText.MONO -> what.add("kodstycken")
        }
        if (l.quote) what.add("citat")
        if (l.spans.any { it.link != null }) what.add("länkar")
        if (l.spans.any { it.bold || it.italic || it.underline || it.strike }) what.add("teckenformat")
    }
    if (what.isEmpty()) return "formatering som appen inte kan skriva"
    val list = what.toList()
    return if (list.size == 1) list[0] else list.dropLast(1).joinToString(", ") + " och " + list.last()
}
