package io.github.theralley.purenotes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Lines that continue on Enter, as lists do in Notes. */
private val LIST_KINDS = setOf("checklist", "dashed", "bulleted", "numbered")

private const val LEVEL_SP = 24
private const val MARKER_SP = 26
private const val CHECK_SP = 30
private const val QUOTE_SP = 15

/** How far a line's text starts from the left, in sp: its level, its quote, its marker. */
private fun inset(p: NoteDoc.Paragraph): Int =
    p.indent.coerceAtMost(8) * LEVEL_SP + (if (p.quote) QUOTE_SP else 0) + when (p.kind) {
        "checklist" -> CHECK_SP
        "dashed", "bulleted", "numbered" -> MARKER_SP
        else -> 0
    }

/** What a numbered line shows in front: its place among the numbered lines above it. */
private fun numbers(lines: List<NoteDoc.Paragraph>): List<Int> {
    val counters = IntArray(101)
    return lines.map { p ->
        val level = p.indent.coerceIn(0, 100)
        when (p.kind) {
            "numbered" -> {
                counters[level]++
                for (k in level + 1 until counters.size) counters[k] = 0
                counters[level]
            }
            "bulleted", "dashed", "checklist" -> 0
            else -> {
                counters.fill(0)
                0
            }
        }
    }
}

/**
 * The text after the title, editable, drawn as Notes draws it: headings, lists with their
 * markers, checkboxes, indents, block quotes, and the formatting of text already saved.
 */
@Composable
internal fun EditableBody(editor: NoteEditor) {
    val c = LocalNotesColors.current
    val density = LocalDensity.current
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var tapY by remember { mutableStateOf<Float?>(null) }
    val transform = remember(editor.lines, c) { LineStyles(editor.lines, c) }
    val body = editor.lines.drop(1)
    val numbers = remember(editor.lines) { numbers(body) }
    Box(Modifier.fillMaxWidth()) {
        BasicTextField(
            value = editor.field,
            onValueChange = { v ->
                applyEdit(editor, tappedLineEnd(v, editor.field, layout, tapY))
                tapY = null
            },
            textStyle = Type.body.copy(color = c.label),
            cursorBrush = SolidColor(c.accent),
            visualTransformation = transform,
            onTextLayout = { layout = it },
            modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        tapY = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).position.y
                    }
                }
                .semantics { contentDescription = "Anteckningens text" },
        )
        val l = layout
        if (l != null) {
            var at = 0
            val length = l.layoutInput.text.length
            for ((k, p) in body.withIndex()) {
                if (at > length) break
                val first = l.getLineForOffset(at)
                val last = l.getLineForOffset(minOf(at + p.text.length, length))
                val top = with(density) { l.getLineTop(first).toDp() }
                val bottom = with(density) { l.getLineBottom(last).toDp() }
                val firstBottom = with(density) { l.getLineBottom(first).toDp() }
                val level = with(density) { (p.indent.coerceAtMost(8) * LEVEL_SP).sp.toDp() }
                if (p.quote) {
                    Box(
                        Modifier.offset(x = level, y = top).width(3.dp).height(bottom - top)
                            .clip(RoundedCornerShape(2.dp)).background(c.separator)
                    )
                }
                val x = level + (if (p.quote) with(density) { QUOTE_SP.sp.toDp() } else 0.dp)
                when (p.kind) {
                    "checklist" -> {
                        val index = k + 1
                        Box(
                            Modifier.offset(x = x - 8.dp, y = (top + firstBottom) / 2 - 20.dp).size(40.dp)
                                .clip(CircleShape)
                                .clickable { toggleChecked(editor, index) }
                                .semantics { contentDescription = (if (p.checked) "Klar: " else "Inte klar: ") + p.text },
                            contentAlignment = Alignment.Center,
                        ) { CheckCircle(p.checked) }
                    }
                    "bulleted", "dashed", "numbered" -> {
                        val mark = when (p.kind) {
                            "bulleted" -> listOf("•", "◦", "▪")[p.indent % 3]
                            "dashed" -> "–"
                            else -> "${numbers[k]}."
                        }
                        Text(mark, Modifier.offset(x = x, y = top), style = Type.body, color = c.label)
                    }
                }
                at += p.text.length + 1
            }
        }
    }
}

/**
 * A tap past the end of a line puts the cursor after the line's (hidden) break, which is where
 * the next line starts. If the tap was on the line above that, the cursor goes back to the end
 * of the line that was tapped.
 */
private fun tappedLineEnd(v: TextFieldValue, old: TextFieldValue, layout: TextLayoutResult?, tapY: Float?): TextFieldValue {
    if (layout == null || tapY == null || v.text != old.text || !v.selection.collapsed || v.selection == old.selection) return v
    val s = v.selection.start
    if (s <= 0 || s > v.text.length || v.text[s - 1] != '\n') return v
    val tapped = layout.getLineForVerticalPosition(tapY)
    return if (tapped < layout.getLineForOffset(s)) v.copy(selection = TextRange(s - 1)) else v
}

/** The lines' looks, laid over the plain text the person edits. */
private class LineStyles(
    val lines: List<NoteDoc.Paragraph>,
    val c: NotesColors,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        // Every line is a paragraph of its own. Compose already starts a new line at each
        // paragraph, so the line breaks are shown as zero-width spaces: a real one inside a
        // paragraph would add an empty line. Same length, so offsets map one to one.
        // A last line that is still empty has no paragraph of its own to start a line, so the
        // break before it stays a real one.
        val shown = text.text.replace('\n', '\u200B').let { if (text.text.endsWith('\n')) it.dropLast(1) + "\n" else it }
        val b = AnnotatedString.Builder(AnnotatedString(shown, text.spanStyles))
        var at = 0
        for ((i, p) in lines.withIndex()) {
            if (i == 0) continue
            val end = at + p.text.length
            if (end > text.length) break
            val inset = inset(p)
            val paragraphEnd = minOf(end + 1, text.length)
            if (paragraphEnd > at) {
                b.addStyle(
                    if (inset > 0) ParagraphStyle(textIndent = TextIndent(firstLine = inset.sp, restLine = inset.sp)) else ParagraphStyle(),
                    at, paragraphEnd,
                )
            }
            if (end > at) {
                when (p.kind) {
                    "title" -> b.addStyle(SpanStyle(fontWeight = FontWeight.Bold), at, end)
                    "heading" -> b.addStyle(SpanStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold), at, end)
                    "subheading" -> b.addStyle(SpanStyle(fontSize = 19.sp, fontWeight = FontWeight.SemiBold), at, end)
                    "mono" -> b.addStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 15.sp, background = c.searchFill), at, end)
                    "checklist" -> if (p.checked) b.addStyle(SpanStyle(color = c.secondaryLabel), at, end)
                }
                var k = 0
                while (k < p.format.size) {
                    val s = p.format[k]
                    var e = k + 1
                    while (e < p.format.size && p.format[e] == s) e++
                    val a = at + k
                    val z = minOf(at + e, end)
                    k = e
                    if (s == NoteDoc.Fmt.PLAIN || a >= z) continue
                    val deco = listOfNotNull(
                        TextDecoration.Underline.takeIf { s.underline || s.link != null },
                        TextDecoration.LineThrough.takeIf { s.strike },
                    )
                    b.addStyle(
                        SpanStyle(
                            fontWeight = if (s.bold) FontWeight.Bold else null,
                            fontStyle = if (s.italic) FontStyle.Italic else null,
                            textDecoration = if (deco.isEmpty()) null else TextDecoration.combine(deco),
                            color = if (s.link != null) c.accent else androidx.compose.ui.graphics.Color.Unspecified,
                        ),
                        a, z,
                    )
                }
            }
            at = end + 1
        }
        return TransformedText(b.toAnnotatedString(), OffsetMapping.Identity)
    }
}

internal fun toggleChecked(editor: NoteEditor, index: Int) {
    val lines = editor.lines.toMutableList()
    val p = lines.getOrNull(index) ?: return
    if (p.kind != "checklist") return
    lines[index] = p.copy(checked = !p.checked)
    editor.change(lines, editor.field)
}

/** The lines the cursor or selection is on, by their index in the note (the title is 0). */
private fun selectedLines(editor: NoteEditor): IntRange {
    val text = editor.field.text
    val a = editor.field.selection.min.coerceIn(0, text.length)
    val z = editor.field.selection.max.coerceIn(0, text.length)
    return (text.substring(0, a).count { it == '\n' } + 1)..(text.substring(0, z).count { it == '\n' } + 1)
}

private fun changeLines(editor: NoteEditor, change: (NoteDoc.Paragraph) -> NoteDoc.Paragraph) {
    val lines = editor.lines.toMutableList()
    for (i in selectedLines(editor)) {
        val p = lines.getOrNull(i) ?: continue
        lines[i] = change(p)
    }
    if (lines != editor.lines) editor.change(lines, editor.field)
}

/** The checklist button: the lines with the cursor become checklist items, or plain text again. */
internal fun toggleChecklistAtCursor(editor: NoteEditor) {
    val first = editor.lines.getOrNull(selectedLines(editor).first) ?: return
    val toList = first.kind != "checklist"
    changeLines(editor) { p -> if (toList) p.copy(kind = "checklist", checked = false) else p.copy(kind = "body", checked = false) }
}

private fun setKind(editor: NoteEditor, kind: String) =
    changeLines(editor) { p -> p.copy(kind = kind, checked = p.checked && kind == "checklist") }

/** Notes' "Aa" menu: what kind of line the cursor is on, and its level. */
@Composable
internal fun FormatMenu(editor: NoteEditor) {
    val c = LocalNotesColors.current
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.semantics { contentDescription = "Format" }) {
            Text("Aa", style = Type.headline, color = c.accent)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val current = editor.lines.getOrNull(selectedLines(editor).first)
            fun item(label: String, style: androidx.compose.ui.text.TextStyle, selected: Boolean, action: () -> Unit) =
                @Composable {
                    DropdownMenuItem(
                        text = { Text(label, style = style, color = if (selected) c.accent else c.label) },
                        onClick = { action(); open = false },
                    )
                }
            item("Rubrik", Type.title2, current?.kind == "heading") { setKind(editor, "heading") }()
            item("Underrubrik", Type.headline, current?.kind == "subheading") { setKind(editor, "subheading") }()
            item("Brödtext", Type.body, current?.kind == "body") { setKind(editor, "body") }()
            item("Fast bredd", Type.body.copy(fontFamily = FontFamily.Monospace), current?.kind == "mono") { setKind(editor, "mono") }()
            HorizontalDivider()
            item("•  Punktlista", Type.body, current?.kind == "bulleted") { setKind(editor, "bulleted") }()
            item("–  Strecklista", Type.body, current?.kind == "dashed") { setKind(editor, "dashed") }()
            item("1.  Numrerad lista", Type.body, current?.kind == "numbered") { setKind(editor, "numbered") }()
            item("◯  Checklista", Type.body, current?.kind == "checklist") { setKind(editor, "checklist") }()
            HorizontalDivider()
            item("Öka indrag", Type.body, false) { changeLines(editor) { p -> if (p.kind == "title") p else if (p.indent >= 8) p else p.copy(indent = p.indent + 1) } }()
            item("Minska indrag", Type.body, false) { changeLines(editor) { p -> p.copy(indent = maxOf(p.indent - 1, 0)) } }()
            item(if (current?.quote == true) "Ta bort citat" else "Citat", Type.body, current?.quote == true) {
                val on = current?.quote != true
                changeLines(editor) { p -> if (p.kind == "title") p else p.copy(quote = on) }
            }()
        }
    }
}

/**
 * Typing: the new text's lines are matched to the old ones so each keeps its kind, level and
 * tick. A line made by Enter continues the list it was made from; after a heading it is body
 * text. Enter on an empty list item ends the list instead (or steps it out a level), as in Notes.
 */
internal fun applyEdit(editor: NoteEditor, value: TextFieldValue) {
    val oldText = editor.field.text
    if (value.text == oldText) {
        if (value.selection != editor.field.selection) editor.typing = null
        editor.field = value
        return
    }
    val lines = editor.lines
    if (value.text.length == oldText.length + 1 && value.selection.collapsed) {
        val p = value.selection.start - 1
        if (p >= 0 && value.text[p] == '\n' && value.text.removeRange(p, p + 1) == oldText) {
            val index = oldText.substring(0, p).count { it == '\n' } + 1
            val line = lines.getOrNull(index)
            if (line != null && line.kind in LIST_KINDS && line.text.isEmpty()) {
                val out = lines.toMutableList()
                out[index] = if (line.indent > 0) line.copy(indent = line.indent - 1)
                else NoteDoc.Paragraph("", "body", quote = line.quote)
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
                    out.add(
                        when {
                            from == null -> NoteDoc.Paragraph(t, "body")
                            from.kind in LIST_KINDS || from.kind == "mono" ->
                                NoteDoc.Paragraph(t, from.kind, false, from.indent, from.quote)
                            else -> NoteDoc.Paragraph(t, "body", false, if (from.kind == "body") from.indent else 0, from.quote)
                        }
                    )
                }
            }
        }
    }
    editor.change(withFormats(out, newFormats(editor, oldText, value.text)), value)
}

/** Each character of the body's text with its format; a line break is plain. */
internal fun bodyFormats(lines: List<NoteDoc.Paragraph>): MutableList<NoteDoc.Fmt> {
    val out = ArrayList<NoteDoc.Fmt>()
    for ((i, p) in lines.drop(1).withIndex()) {
        if (i > 0) out.add(NoteDoc.Fmt.PLAIN)
        for (k in p.text.indices) out.add(p.fmt(k))
    }
    return out
}

/** [lines] with the body's formats from [formats], one per character of the body's text. */
internal fun withFormats(lines: List<NoteDoc.Paragraph>, formats: List<NoteDoc.Fmt>?): List<NoteDoc.Paragraph> {
    if (formats == null || formats.size != NoteEditor.bodyText(lines).length) return lines
    var q = 0
    return lines.mapIndexed { i, p ->
        if (i == 0) p else {
            val f = NoteDoc.Fmt.of(formats.subList(q, q + p.text.length))
            q += p.text.length + 1
            p.copy(format = f)
        }
    }
}

/**
 * The formats after one change of the text: what stayed keeps its format. Typed text takes the
 * format chosen for it, else that of the text it replaced, else that of the character before it
 * (without its link), as in Notes.
 */
private fun newFormats(editor: NoteEditor, old: String, new: String): List<NoteDoc.Fmt>? {
    val before = bodyFormats(editor.lines)
    if (before.size != old.length) return null
    var pre = 0
    while (pre < old.length && pre < new.length && old[pre] == new[pre]) pre++
    var suf = 0
    while (suf < old.length - pre && suf < new.length - pre && old[old.length - 1 - suf] == new[new.length - 1 - suf]) suf++
    val gone = old.length - pre - suf
    val carry = editor.typing
        ?: if (gone > 0 && old[pre] != '\n') before[pre]
        else if (pre > 0 && old[pre - 1] != '\n') before[pre - 1].copy(link = null)
        else NoteDoc.Fmt.PLAIN
    val typed = new.substring(pre, new.length - suf)
    return before.subList(0, pre) + typed.map { if (it == '\n') NoteDoc.Fmt.PLAIN else carry } +
        before.subList(old.length - suf, old.length)
}

/** The format at the cursor: what is chosen for typing, else that of the character before it. */
private fun formatHere(editor: NoteEditor): NoteDoc.Fmt {
    editor.typing?.let { return it }
    val at = editor.field.selection.start
    val text = editor.field.text
    return if (at > 0 && at <= text.length && text[at - 1] != '\n') bodyFormats(editor.lines)[at - 1].copy(link = null)
    else NoteDoc.Fmt.PLAIN
}

/** Whether the selection (or the cursor's typing format) has [has]. */
private fun selectionHas(editor: NoteEditor, has: (NoteDoc.Fmt) -> Boolean): Boolean {
    val sel = editor.field.selection
    if (sel.collapsed) return has(formatHere(editor))
    val text = editor.field.text
    val formats = bodyFormats(editor.lines)
    val chars = (sel.min until minOf(sel.max, text.length)).filter { text[it] != '\n' }
    return chars.isNotEmpty() && chars.all { has(formats[it]) }
}

/**
 * Bold, italic, underline or strikethrough on the selection, or off when all of it has it.
 * With nothing selected it is chosen for the next typed text.
 */
internal fun toggleMark(editor: NoteEditor, has: (NoteDoc.Fmt) -> Boolean, set: (NoteDoc.Fmt, Boolean) -> NoteDoc.Fmt) {
    val sel = editor.field.selection
    if (sel.collapsed) {
        val now = formatHere(editor)
        editor.typing = set(now, !has(now))
        return
    }
    val text = editor.field.text
    val formats = bodyFormats(editor.lines)
    if (formats.size != text.length) return
    val chars = (sel.min until minOf(sel.max, text.length)).filter { text[it] != '\n' }
    if (chars.isEmpty()) return
    val on = !chars.all { has(formats[it]) }
    for (i in chars) formats[i] = set(formats[i], on)
    editor.change(withFormats(editor.lines, formats), editor.field)
}

/** The characters a link is set on: the selection, or the whole link the cursor is in. */
private fun linkRange(editor: NoteEditor): IntRange? {
    val sel = editor.field.selection
    val text = editor.field.text
    if (!sel.collapsed) return sel.min until minOf(sel.max, text.length)
    val formats = bodyFormats(editor.lines)
    val at = sel.start
    val probe = listOf(at - 1, at).firstOrNull { it in formats.indices && formats[it].link != null } ?: return null
    val link = formats[probe].link
    var a = probe
    var z = probe + 1
    while (a > 0 && formats[a - 1].link == link && text[a - 1] != '\n') a--
    while (z < formats.size && formats[z].link == link && text[z] != '\n') z++
    return a until z
}

/** The link already on the selection or at the cursor, if any. */
private fun linkHere(editor: NoteEditor): String? {
    val r = linkRange(editor) ?: return null
    val formats = bodyFormats(editor.lines)
    return r.firstNotNullOfOrNull { formats.getOrNull(it)?.link }
}

/** Sets [url] as the link on the selection (or the link at the cursor); null takes it away. */
internal fun setLink(editor: NoteEditor, url: String?) {
    val r = linkRange(editor) ?: return
    val text = editor.field.text
    val formats = bodyFormats(editor.lines)
    if (formats.size != text.length) return
    for (i in r) if (text[i] != '\n') formats[i] = formats[i].copy(link = url)
    editor.change(withFormats(editor.lines, formats), editor.field)
}

/** "notes.apple.com" becomes "https://notes.apple.com"; a link with a scheme stays as it is. */
internal fun normalLink(raw: String): String? {
    val s = raw.trim()
    if (s.isEmpty() || s.any { it.isWhitespace() }) return null
    return if (Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(s)) s else "https://$s"
}

/** Bold, italic, underline, strikethrough and link, as in the keyboard bar of Notes. */
@Composable
internal fun MarkButtons(editor: NoteEditor) {
    val c = LocalNotesColors.current
    @Composable
    fun mark(label: String, name: String, style: androidx.compose.ui.text.TextStyle, has: (NoteDoc.Fmt) -> Boolean, set: (NoteDoc.Fmt, Boolean) -> NoteDoc.Fmt) {
        val on = selectionHas(editor, has)
        TextButton(
            onClick = { toggleMark(editor, has, set) },
            modifier = Modifier.semantics { contentDescription = name + if (on) " (på)" else "" },
        ) { Text(label, style = style, color = if (on) c.accent else c.secondaryLabel) }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        mark("F", "Fetstil", Type.headline.copy(fontWeight = FontWeight.Bold), { it.bold }) { f, on -> f.copy(bold = on) }
        mark("K", "Kursiv", Type.headline.copy(fontStyle = FontStyle.Italic, fontWeight = FontWeight.Normal), { it.italic }) { f, on -> f.copy(italic = on) }
        mark("U", "Understruken", Type.headline.copy(textDecoration = TextDecoration.Underline, fontWeight = FontWeight.Normal), { it.underline }) { f, on -> f.copy(underline = on) }
        mark("S", "Genomstruken", Type.headline.copy(textDecoration = TextDecoration.LineThrough, fontWeight = FontWeight.Normal), { it.strike }) { f, on -> f.copy(strike = on) }
        LinkButton(editor)
    }
}

@Composable
private fun LinkButton(editor: NoteEditor) {
    val c = LocalNotesColors.current
    var open by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf("") }
    val existing = linkHere(editor)
    val usable = !editor.field.selection.collapsed || existing != null
    TextButton(
        onClick = { url = existing ?: ""; open = true },
        enabled = usable,
        modifier = Modifier.semantics { contentDescription = if (existing != null) "Ändra länk" else "Lägg till länk" },
    ) { Text("Länk", style = Type.headline, color = if (!usable) c.separator else if (existing != null) c.accent else c.secondaryLabel) }
    if (open) {
        val ok = normalLink(url)
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(if (existing != null) "Ändra länk" else "Lägg till länk") },
            text = {
                OutlinedTextField(
                    value = url, onValueChange = { url = it }, singleLine = true,
                    placeholder = { Text("https://") },
                )
            },
            confirmButton = {
                TextButton(onClick = { setLink(editor, ok); open = false }, enabled = ok != null) { Text("Klar") }
            },
            dismissButton = {
                Row {
                    if (existing != null) TextButton(onClick = { setLink(editor, null); open = false }) { Text("Ta bort länk") }
                    TextButton(onClick = { open = false }) { Text("Avbryt") }
                }
            },
        )
    }
}
