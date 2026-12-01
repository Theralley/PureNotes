package io.github.theralley.purenotes

import android.media.MediaPlayer
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** A note as Notes shows it: styled lines, links, tables, pictures, scans, drawings, sound. */
@Composable
fun RichBody(
    lines: List<RichText.Line>,
    loadAttachments: suspend (Collection<RichText.Attachment>) -> Map<String, AttView>,
) {
    val atts = remember(lines) { mutableStateMapOf<String, AttView>() }
    LaunchedEffect(lines) {
        val all = lines.flatMap { it.attachments.values }
        if (all.isNotEmpty()) {
            all.forEach { if (it.id !in atts) atts[it.id] = AttView.Loading }
            atts.putAll(loadAttachments(all))
        }
    }
    val counters = IntArray(16)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (line in lines) {
            val level = line.indent.coerceIn(0, 15)
            if (line.kind == NoteText.NUMBERED) {
                counters[level]++
                for (k in level + 1 until counters.size) counters[k] = 0
            } else if (line.kind != NoteText.BULLETED && line.kind != NoteText.DASHED) {
                counters.fill(0)
            }
            RichLine(line, counters[level], atts)
        }
    }
}

@Composable
private fun RichLine(line: RichText.Line, number: Int, atts: Map<String, AttView>) {
    val c = LocalNotesColors.current
    val style = when (line.kind) {
        NoteText.TITLE -> Type.noteTitle
        NoteText.HEADING -> Type.title2
        NoteText.SUBHEADING -> Type.headline.copy(fontSize = 19.sp)
        NoteText.MONO -> Type.body.copy(fontFamily = FontFamily.Monospace, fontSize = 15.sp, lineHeight = 21.sp)
        else -> Type.body
    }
    val parts = remember(line, atts.toMap()) { parts(line, atts, c) }
    var content: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (part in parts) {
                when (part) {
                    is AnnotatedString -> SelectionContainer {
                        Text(part, style = style.copy(color = if (line.checked) c.secondaryLabel else c.label),
                            modifier = if (line.kind == NoteText.HEADING || line.kind == NoteText.SUBHEADING) Modifier.semantics { heading() } else Modifier)
                    }
                    is RichText.Attachment -> AttachmentBlock(atts[part.id] ?: AttView.Loading)
                }
            }
            if (parts.isEmpty()) Text(" ", style = style)
        }
    }
    val inner = content
    if (line.kind == NoteText.MONO) {
        content = {
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(c.searchFill).padding(horizontal = 10.dp, vertical = 4.dp)) { inner() }
        }
    }
    val marker: (@Composable () -> Unit)? = when (line.kind) {
        NoteText.CHECKLIST -> ({ Box(Modifier.padding(top = 1.dp)) { CheckCircle(line.checked) } })
        NoteText.BULLETED -> ({ Text(listOf("•", "◦", "▪")[line.indent % 3], style = Type.body, color = c.label) })
        NoteText.DASHED -> ({ Text("–", style = Type.body, color = c.label) })
        NoteText.NUMBERED -> ({ Text("$number.", style = Type.body, color = c.label) })
        else -> null
    }
    val top = when (line.kind) {
        NoteText.HEADING -> 10.dp
        NoteText.SUBHEADING -> 6.dp
        else -> 0.dp
    }
    val bar = c.separator
    Row(
        Modifier.padding(start = (line.indent * 24).dp, top = top).then(
            if (line.quote) Modifier.drawBehind {
                drawRoundRect(bar, size = androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
            }.padding(start = 15.dp) else Modifier
        ),
    ) {
        if (marker != null) {
            Box(Modifier.width(if (line.kind == NoteText.CHECKLIST) 32.dp else 26.dp)) { marker() }
        }
        Box(Modifier.weight(1f)) { content() }
    }
}

/** A line split into text (with formatting, links and inline hashtags) and block attachments. */
private fun parts(line: RichText.Line, atts: Map<String, AttView>, c: NotesColors): List<Any> {
    val out = ArrayList<Any>()
    var b = AnnotatedString.Builder()
    fun flush() {
        if (b.length > 0) out.add(b.toAnnotatedString())
        b = AnnotatedString.Builder()
    }
    val text = line.text
    var i = 0
    while (i < text.length) {
        if (text[i] == RichText.OBJECT) {
            val att = line.attachments[i]
            val view = att?.let { atts[it.id] }
            when {
                att == null -> {}
                view is AttView.Inline || att.uti.startsWith("com.apple.notes.inlinetextattachment") ->
                    b.withStyle(SpanStyle(color = c.accent, fontWeight = FontWeight.Medium)) { append((view as? AttView.Inline)?.text ?: "") }
                else -> {
                    flush()
                    out.add(att)
                }
            }
            i++
            continue
        }
        val span = line.spans.firstOrNull { i >= it.start && i < it.end }
        var j = i + 1
        while (j < text.length && text[j] != RichText.OBJECT && line.spans.firstOrNull { j >= it.start && j < it.end } == span) j++
        val seg = text.substring(i, j).replace('\u2028', '\n')
        if (span == null) {
            b.append(seg)
        } else {
            val deco = listOfNotNull(
                TextDecoration.Underline.takeIf { span.underline },
                TextDecoration.LineThrough.takeIf { span.strike },
            )
            val s = SpanStyle(
                fontWeight = if (span.bold) FontWeight.Bold else null,
                fontStyle = if (span.italic) FontStyle.Italic else null,
                textDecoration = if (deco.isEmpty()) null else TextDecoration.combine(deco),
            )
            val url = span.link?.takeIf { LINK.matches(it) }
            if (url != null) {
                b.withLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = c.accent, textDecoration = TextDecoration.Underline)))) {
                    withStyle(s) { append(seg) }
                }
            } else {
                b.withStyle(s) { append(seg) }
            }
        }
        i = j
    }
    flush()
    return out
}

private val LINK = Regex("^(https?://|mailto:|tel:)\\S+$", RegexOption.IGNORE_CASE)

@Composable
private fun AttachmentBlock(view: AttView) {
    val c = LocalNotesColors.current
    when (view) {
        AttView.Loading -> Box(
            Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(10.dp)).background(c.searchFill),
            contentAlignment = Alignment.Center,
        ) { CircularProgressIndicator(Modifier.size(28.dp), color = c.secondaryLabel, strokeWidth = 2.5.dp) }
        is AttView.Images -> {
            var open by remember { mutableStateOf(false) }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (bmp in view.pages) {
                    Image(
                        bmp.asImageBitmap(), contentDescription = view.title ?: "Bild",
                        contentScale = ContentScale.FillWidth,
                        // A small picture (an emoji, an icon) keeps its size instead of being blown up.
                        modifier = Modifier.widthIn(max = (bmp.width / 2).coerceAtLeast(48).dp).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .border(0.5.dp, c.separator, RoundedCornerShape(10.dp)).clickable { open = true },
                    )
                }
            }
            if (open) ImageViewer(view) { open = false }
        }
        is AttView.Table -> TableBlock(view.rows)
        is AttView.Inline -> Text(view.text, style = Type.body, color = c.accent)
        is AttView.Audio -> AudioChip(view)
        is AttView.Card -> Chip(Icons.Filled.Info, view.title, view.subtitle)
        is AttView.Failed -> Chip(Icons.Filled.Info, view.why, null)
    }
}

@Composable
private fun TableBlock(rows: List<List<String>>) {
    val c = LocalNotesColors.current
    val cols = rows.maxOfOrNull { it.size } ?: 0
    if (cols == 0) return
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fits = maxWidth >= (cols * 140).dp
        val shape = RoundedCornerShape(8.dp)
        Column(
            Modifier.then(if (fits) Modifier.fillMaxWidth() else Modifier.horizontalScroll(rememberScrollState()))
                .clip(shape).border(0.5.dp, c.separator, shape),
        ) {
            rows.forEachIndexed { r, row ->
                Row(Modifier.height(IntrinsicSize.Min)) {
                    for (k in 0 until cols) {
                        Box(
                            Modifier.then(if (fits) Modifier.weight(1f) else Modifier.width(180.dp)).fillMaxHeight()
                                .border(0.25.dp, c.separator).padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            SelectionContainer {
                                Text(row.getOrElse(k) { "" }, style = Type.subhead, color = c.label,
                                    fontWeight = if (r == 0) FontWeight.SemiBold else null)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioChip(view: AttView.Audio) {
    var playing by remember { mutableStateOf(false) }
    val player = remember(view.file) { MediaPlayer() }
    DisposableEffect(player) { onDispose { player.release() } }
    Chip(
        if (playing) Icons.Filled.Close else Icons.Filled.PlayArrow,
        view.title ?: "Ljudinspelning",
        if (playing) "Spelas, tryck för att stoppa" else "Tryck för att spela",
    ) {
        if (playing) {
            player.reset()
            playing = false
        } else {
            runCatching {
                player.reset()
                player.setDataSource(view.file.path)
                player.setOnCompletionListener { playing = false }
                player.prepare()
                player.start()
                playing = true
            }
        }
    }
}

@Composable
private fun Chip(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String?, onClick: (() -> Unit)? = null) {
    val c = LocalNotesColors.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(10.dp)).background(c.searchFill)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = c.accent, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, style = Type.headline.copy(fontSize = 15.sp), color = c.label)
            if (subtitle != null) Text(subtitle, style = Type.footnote, color = c.secondaryLabel)
        }
    }
}

@Composable
private fun ImageViewer(view: AttView.Images, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (bmp in view.pages) {
                    Image(bmp.asImageBitmap(), contentDescription = view.title, contentScale = ContentScale.FillWidth, modifier = Modifier.fillMaxWidth())
                }
            }
            IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(12.dp).size(48.dp)
                .clip(RoundedCornerShape(24.dp)).background(Color(0x66000000))
                .semantics { contentDescription = "Stäng" }) {
                Icon(Icons.Filled.Close, contentDescription = null, tint = Color.White)
            }
        }
    }
}
