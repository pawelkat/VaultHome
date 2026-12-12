package com.vaulthome.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.vaulthome.app.ttl.SubjectGroup
import com.vaulthome.app.ttl.Turtle
import com.vaulthome.app.ttl.TurtleDocument
import com.vaulthome.app.ttl.TurtleTerm
import com.vaulthome.app.ttl.TurtleTokenKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Comment = Color(0xFF6A9955)
private val Keyword = Color(0xFFC586C0)
private val IriColor = Color(0xFF4FC1FF)
private val Prefixed = Color(0xFF9CDCFE)
private val Literal = Color(0xFFCE9178)
private val Punct = Color(0xFF808080)
private val SubjectBg = Color(0xFF1A1A1A)

/**
 * Renders a Turtle file: [raw] is a highlighted monospace dump; otherwise triples
 * are grouped by subject. Tapping a token with a resolved IRI jumps to that subject's
 * definition in this file, or calls [onIri] (copy) when it is not defined here.
 *
 * The parse runs on [Dispatchers.Default], not the main thread. The grouped view is a [LazyColumn], so the caller
 * must not wrap it in a `verticalScroll`; the raw view is one Text and still needs one.
 */
@Composable
fun TtlNote(source: String, raw: Boolean, onIri: (String) -> Unit = {}) {
    val doc by produceState<TurtleDocument?>(null, source) {
        value = withContext(Dispatchers.Default) { Turtle.parse(source) }
    }
    val d = doc
    if (d == null) {
        Text("Parsing…", color = Muted, style = MaterialTheme.typography.bodySmall)
        return
    }
    val listState = rememberLazyListState()
    // Group index per jump target; the grouped list has [GROUPED_HEADER_ITEMS] items before the first group.
    val groupIndex = remember(d) { d.groups.mapIndexedNotNull { i, g -> g.subject.key()?.let { it to i } }.toMap() }
    val scope = rememberCoroutineScope()
    val onTokenNow by rememberUpdatedState<(String) -> Unit> { iri ->
        val index = groupIndex[iri]
        if (index != null && !raw) scope.launch { listState.animateScrollToItem(index + GROUPED_HEADER_ITEMS) }
        else onIri(iri)
    }
    // A stable callback, so the highlighted text below is built once per document, not on every recomposition.
    val onToken: (String) -> Unit = remember { { iri -> onTokenNow(iri) } }
    if (raw) {
        RawTtl(d, onToken)
    } else {
        GroupedTtl(d, listState, onToken)
    }
}

private const val GROUPED_HEADER_ITEMS = 2

@Composable
private fun RawTtl(doc: TurtleDocument, onIri: (String) -> Unit) {
    val text = remember(doc) { highlight(doc, onIri) }
    SelectionContainer {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, color = Ink),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun GroupedTtl(doc: TurtleDocument, listState: LazyListState, onIri: (String) -> Unit) {
    LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize()) {
        // Item 0: prefixes. Item 1: parse issues / empty hint. Then one item per subject group.
        item {
            if (doc.prefixes.isNotEmpty()) {
                Column {
                    Text("Prefixes", color = Muted, style = MaterialTheme.typography.labelSmall)
                    doc.prefixes.forEach { (name, iri) ->
                        Text(
                            "${name.ifEmpty { ":" }} → $iri",
                            color = Prefixed,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
        item {
            Column {
                if (doc.errors.isNotEmpty()) {
                    Text(
                        "Parsed with ${doc.errors.size} issue${if (doc.errors.size == 1) "" else "s"}; some triples may be missing.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                if (doc.groups.isEmpty() && doc.errors.isNotEmpty()) {
                    Text("Could not group triples. Switch to Raw to read the file.", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        itemsIndexed(doc.groups) { _, group -> SubjectBlock(group, onIri) }
    }
}

@Composable
private fun SubjectBlock(group: SubjectGroup, onIri: (String) -> Unit) {
    val mod = Modifier
        .fillMaxWidth()
        .background(SubjectBg)
        .padding(10.dp)
    Column(mod, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TermText(group.subject, onIri, headline = true)
        group.triples.forEach { triple ->
            Row(Modifier.fillMaxWidth().padding(start = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TermText(triple.predicate, onIri, modifier = Modifier.weight(0.4f, fill = false))
                TermText(triple.obj, onIri, modifier = Modifier.weight(0.6f))
            }
        }
    }
}

@Composable
private fun TermText(term: TurtleTerm, onIri: (String) -> Unit, headline: Boolean = false, modifier: Modifier = Modifier) {
    val color = when (term.kind) {
        com.vaulthome.app.ttl.TurtleTermKind.Iri -> IriColor
        com.vaulthome.app.ttl.TurtleTermKind.PrefixedName -> if (headline) Ink else Prefixed
        com.vaulthome.app.ttl.TurtleTermKind.Literal -> Literal
        com.vaulthome.app.ttl.TurtleTermKind.Blank, com.vaulthome.app.ttl.TurtleTermKind.Anon -> Muted
        com.vaulthome.app.ttl.TurtleTermKind.Collection -> Prefixed
    }
    val style = if (headline) {
        MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace, color = color, fontWeight = FontWeight.SemiBold)
    } else {
        MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, color = color)
    }
    val iri = term.resolvedIri
    if (iri != null) {
        val text = buildAnnotatedString {
            withLink(LinkAnnotation.Clickable(tag = iri, styles = TextLinkStyles(style = SpanStyle(color = color))) { onIri(iri) }) {
                append(term.display)
            }
        }
        Text(text, style = style, modifier = modifier)
    } else {
        Text(term.display, style = style, modifier = modifier)
    }
}

private fun highlight(doc: TurtleDocument, onIri: (String) -> Unit) = buildAnnotatedString {
    for (t in doc.tokens) {
        val color = when (t.kind) {
            TurtleTokenKind.Comment -> Comment
            TurtleTokenKind.PrefixKeyword, TurtleTokenKind.BaseKeyword, TurtleTokenKind.KeywordA -> Keyword
            TurtleTokenKind.Iri -> IriColor
            TurtleTokenKind.PrefixedName -> Prefixed
            TurtleTokenKind.Literal, TurtleTokenKind.LangTag -> Literal
            TurtleTokenKind.Boolean, TurtleTokenKind.Number -> Literal
            TurtleTokenKind.Punctuation, TurtleTokenKind.DatatypeMark -> Punct
            TurtleTokenKind.BlankNode -> Muted
            TurtleTokenKind.Error -> Color(0xFFD16969)
            TurtleTokenKind.Whitespace -> Ink
        }
        val iri = t.resolvedIri
        if (iri != null && t.kind != TurtleTokenKind.Whitespace && t.kind != TurtleTokenKind.Comment) {
            withLink(LinkAnnotation.Clickable(tag = iri, styles = TextLinkStyles(style = SpanStyle(color = color))) { onIri(iri) }) {
                append(t.text)
            }
        } else {
            withStyle(SpanStyle(color = color)) { append(t.text) }
        }
    }
}

private fun TurtleTerm.key(): String? = resolvedIri ?: display.takeIf {
    kind == com.vaulthome.app.ttl.TurtleTermKind.Blank || kind == com.vaulthome.app.ttl.TurtleTermKind.Anon
}
