package com.vaulthome.app.ttl

/**
 * A small Turtle (RDF) tokenizer and triple grouping pass for VaultHome's TTL view.
 * Not a complete Turtle/SPARQL parser: enough to highlight a vault ontology file and
 * group triples by subject. Prefixed names and IRIs carry a [resolvedIri] so a later
 * link-jump can look them up without changing the token shape.
 */
object Turtle {
    const val RDF_TYPE = "http://www.w3.org/1999/02/22-rdf-syntax-ns#type"
    const val RDF_NIL = "http://www.w3.org/1999/02/22-rdf-syntax-ns#nil"

    fun parse(source: String): TurtleDocument = Parser(source).parse()

    fun tokenize(source: String): List<TurtleToken> = Lexer(source).lex()
}

enum class TurtleTokenKind {
    PrefixKeyword,
    BaseKeyword,
    Iri,
    PrefixedName,
    BlankNode,
    Literal,
    LangTag,
    DatatypeMark,
    KeywordA,
    Boolean,
    Number,
    Comment,
    Punctuation,
    Whitespace,
    Error,
}

data class TurtleToken(
    val kind: TurtleTokenKind,
    val text: String,
    val start: Int,
    val end: Int,
    val resolvedIri: String? = null,
)

enum class TurtleTermKind { Iri, PrefixedName, Blank, Literal, Collection, Anon }

data class TurtleTerm(
    val display: String,
    val resolvedIri: String?,
    val kind: TurtleTermKind,
    val sourceStart: Int? = null,
)

data class TurtleTriple(
    val subject: TurtleTerm,
    val predicate: TurtleTerm,
    val obj: TurtleTerm,
)

data class SubjectGroup(
    val subject: TurtleTerm,
    val triples: List<TurtleTriple>,
)

data class TurtleDocument(
    val tokens: List<TurtleToken>,
    val prefixes: Map<String, String>,
    val base: String?,
    val triples: List<TurtleTriple>,
    val groups: List<SubjectGroup>,
    /** Resolved IRI or blank id -> first group index. Used to jump to a subject's definition in this file. */
    val subjectIndex: Map<String, Int>,
    val errors: List<String>,
) {
    fun groupFor(iri: String): SubjectGroup? = subjectIndex[iri]?.let { groups.getOrNull(it) }
}

private class Lexer(private val s: String) {
    private val out = mutableListOf<TurtleToken>()
    private var i = 0
    private val n = s.length

    fun lex(): List<TurtleToken> {
        while (i < n) {
            val c = s[i]
            when {
                c.isWhitespace() -> ws()
                c == '#' -> comment()
                c == '<' -> iri()
                c == '"' || c == '\'' -> literal(c)
                c == '@' -> atWord()
                c == '^' && peek() == '^' -> emit(TurtleTokenKind.DatatypeMark, i, i + 2).also { i += 2 }
                c == '_' && peek() == ':' -> blank()
                c in ".;,[]()" -> emit(TurtleTokenKind.Punctuation, i, i + 1).also { i++ }
                startsNumber() -> number()
                isNameStart(c) || c == ':' -> word()
                else -> emit(TurtleTokenKind.Error, i, i + 1).also { i++ }
            }
        }
        return out
    }

    private fun peek(): Char? = if (i + 1 < n) s[i + 1] else null

    private fun emit(kind: TurtleTokenKind, start: Int, end: Int) {
        out += TurtleToken(kind, s.substring(start, end), start, end)
    }

    private fun ws() {
        val start = i
        while (i < n && s[i].isWhitespace()) i++
        emit(TurtleTokenKind.Whitespace, start, i)
    }

    private fun comment() {
        val start = i
        while (i < n && s[i] != '\n') i++
        emit(TurtleTokenKind.Comment, start, i)
    }

    private fun iri() {
        val start = i
        i++ // <
        while (i < n && s[i] != '>') {
            if (s[i] == '\\' && i + 1 < n) i += 2 else i++
        }
        if (i < n && s[i] == '>') i++
        emit(TurtleTokenKind.Iri, start, i)
    }

    private fun literal(quote: Char) {
        val start = i
        val long = i + 2 < n && s[i + 1] == quote && s[i + 2] == quote
        if (long) i += 3 else i++
        if (long) {
            while (i < n) {
                if (s[i] == quote && i + 2 < n && s[i + 1] == quote && s[i + 2] == quote) {
                    i += 3
                    break
                }
                if (s[i] == '\\' && i + 1 < n) i += 2 else i++
            }
        } else {
            while (i < n && s[i] != quote && s[i] != '\n') {
                if (s[i] == '\\' && i + 1 < n) i += 2 else i++
            }
            if (i < n && s[i] == quote) i++
        }
        emit(TurtleTokenKind.Literal, start, i)
    }

    private fun atWord() {
        val start = i
        i++ // @
        while (i < n && (s[i].isLetterOrDigit() || s[i] == '-' || s[i] == '_')) i++
        val word = s.substring(start, i)
        val kind = when (word.lowercase()) {
            "@prefix" -> TurtleTokenKind.PrefixKeyword
            "@base" -> TurtleTokenKind.BaseKeyword
            else -> TurtleTokenKind.LangTag
        }
        emit(kind, start, i)
    }

    private fun blank() {
        val start = i
        i += 2 // _:
        while (i < n && isLocalChar(s[i])) i++
        emit(TurtleTokenKind.BlankNode, start, i)
    }

    private fun startsNumber(): Boolean {
        val c = s[i]
        if (c.isDigit()) return true
        if ((c == '+' || c == '-') && i + 1 < n && (s[i + 1].isDigit() || s[i + 1] == '.')) return true
        if (c == '.' && i + 1 < n && s[i + 1].isDigit()) return true
        return false
    }

    private fun number() {
        val start = i
        if (s[i] == '+' || s[i] == '-') i++
        while (i < n && s[i].isDigit()) i++
        if (i < n && s[i] == '.') {
            i++
            while (i < n && s[i].isDigit()) i++
        }
        if (i < n && (s[i] == 'e' || s[i] == 'E')) {
            i++
            if (i < n && (s[i] == '+' || s[i] == '-')) i++
            while (i < n && s[i].isDigit()) i++
        }
        emit(TurtleTokenKind.Number, start, i)
    }

    private fun word() {
        val start = i
        // SPARQL PREFIX / BASE, booleans, 'a', or a prefixed name (prefix:local or :local).
        if (s[i] != ':') {
            while (i < n && isPnChar(s[i])) i++
            // Don't keep a trailing '.' — it ends a statement.
            while (i > start && s[i - 1] == '.') i--
        }
        val head = s.substring(start, i)
        if (i < n && s[i] == ':') {
            i++
            while (i < n && isLocalChar(s[i])) i++
            while (i > start && s[i - 1] == '.') i--
            emit(TurtleTokenKind.PrefixedName, start, i)
            return
        }
        val kind = when (head.lowercase()) {
            "prefix" -> TurtleTokenKind.PrefixKeyword
            "base" -> TurtleTokenKind.BaseKeyword
            "true", "false" -> TurtleTokenKind.Boolean
            "a" -> TurtleTokenKind.KeywordA
            else -> TurtleTokenKind.Error
        }
        emit(kind, start, i)
    }

    private fun isNameStart(c: Char) = c.isLetter() || c == '_'

    private fun isPnChar(c: Char) = c.isLetterOrDigit() || c == '_' || c == '-' || c == '.'

    private fun isLocalChar(c: Char) =
        c.isLetterOrDigit() || c == '_' || c == '-' || c == '.' || c == '/' || c == '\\' || c == '%'
}

private class Parser(private val source: String) {
    private val rawTokens = Lexer(source).lex()
    private val sig = rawTokens.filter { it.kind != TurtleTokenKind.Whitespace && it.kind != TurtleTokenKind.Comment }
    private var i = 0
    private val prefixes = linkedMapOf<String, String>()
    private var base: String? = null
    private val triples = mutableListOf<TurtleTriple>()
    private val errors = mutableListOf<String>()
    private var bnodes = 0
    private val resolved = rawTokens.toMutableList()
    /** Token start offset -> index in [resolved] (same order as [rawTokens]); keeps [annotate] O(1) instead of a scan per call. */
    private val indexByStart = HashMap<Int, Int>().also { m -> rawTokens.forEachIndexed { idx, t -> m.putIfAbsent(t.start, idx) } }

    fun parse(): TurtleDocument {
        while (!done()) {
            if (at(TurtleTokenKind.PrefixKeyword)) prefixDirective()
            else if (at(TurtleTokenKind.BaseKeyword)) baseDirective()
            else statement()
        }
        applyResolutions()
        val groups = triples.groupBy({ it.subject.key() }, { it })
            .entries
            .map { (key, rows) -> SubjectGroup(rows.first().subject, rows) }
        val subjectIndex = LinkedHashMap<String, Int>()
        groups.forEachIndexed { idx, g ->
            val key = g.subject.key()
            if (key != null) subjectIndex.putIfAbsent(key, idx)
        }
        return TurtleDocument(
            tokens = resolved,
            prefixes = prefixes.toMap(),
            base = base,
            triples = triples.toList(),
            groups = groups,
            subjectIndex = subjectIndex,
            errors = errors.toList(),
        )
    }

    private fun TurtleTerm.key(): String? = resolvedIri ?: display.takeIf { kind == TurtleTermKind.Blank || kind == TurtleTermKind.Anon }

    private fun prefixDirective() {
        val kw = consume()
        val nameTok = if (at(TurtleTokenKind.PrefixedName)) consume() else {
            error("expected prefix name"); recover(); return
        }
        val iriTok = if (at(TurtleTokenKind.Iri)) consume() else {
            error("expected prefix IRI"); recover(); return
        }
        expectDot()
        val name = nameTok.text.trimEnd(':')
        val iri = unbracket(iriTok.text)
        prefixes[name] = iri
        annotate(nameTok, iri)
        annotate(iriTok, iri)
        annotate(kw, iri)
    }

    private fun baseDirective() {
        consume()
        val iriTok = if (at(TurtleTokenKind.Iri)) consume() else {
            error("expected base IRI"); recover(); return
        }
        expectDot()
        base = unbracket(iriTok.text)
        annotate(iriTok, base)
    }

    private fun statement() {
        val subject = parseResource() ?: run { recover(); return }
        predicateObjectList(subject)
        // A trailing '.' is required for top-level statements, but a blank-node
        // property list used as a statement may already have been closed with ']'.
        if (atPunct('.')) consume()
    }

    private fun predicateObjectList(subject: TurtleTerm) {
        while (!done() && !atPunct('.') && !atPunct(']')) {
            val pred = parsePredicate() ?: run { recover(); return }
            objectList(subject, pred)
            if (atPunct(';')) {
                consume()
                // Turtle allows a trailing ';' before '.' or ']'.
                continue
            }
            break
        }
    }

    private fun objectList(subject: TurtleTerm, pred: TurtleTerm) {
        while (true) {
            val obj = parseObject() ?: run { recover(); return }
            triples += TurtleTriple(subject, pred, obj)
            if (atPunct(',')) {
                consume()
                continue
            }
            break
        }
    }

    private fun parsePredicate(): TurtleTerm? {
        val t = peek() ?: return error("expected predicate")
        return when (t.kind) {
            TurtleTokenKind.KeywordA -> {
                consume()
                val term = TurtleTerm("a", Turtle.RDF_TYPE, TurtleTermKind.PrefixedName, t.start)
                annotate(t, Turtle.RDF_TYPE)
                term
            }
            TurtleTokenKind.Iri, TurtleTokenKind.PrefixedName -> parseResource()
            else -> error("expected predicate, got ${t.kind} '${t.text}'")
        }
    }

    private fun parseResource(): TurtleTerm? {
        val t = peek() ?: return error("expected resource")
        return when (t.kind) {
            TurtleTokenKind.Iri -> {
                consume()
                val iri = resolveIri(unbracket(t.text))
                annotate(t, iri)
                TurtleTerm(t.text, iri, TurtleTermKind.Iri, t.start)
            }
            TurtleTokenKind.PrefixedName -> {
                consume()
                val iri = resolvePrefixed(t.text)
                annotate(t, iri)
                TurtleTerm(t.text, iri, TurtleTermKind.PrefixedName, t.start)
            }
            TurtleTokenKind.BlankNode -> {
                consume()
                annotate(t, t.text)
                TurtleTerm(t.text, t.text, TurtleTermKind.Blank, t.start)
            }
            TurtleTokenKind.Punctuation if t.text == "[" -> parseBlankNodePropertyList()
            TurtleTokenKind.Punctuation if t.text == "(" -> parseCollection()
            else -> error("expected subject/object, got ${t.kind} '${t.text}'")
        }
    }

    private fun parseObject(): TurtleTerm? {
        val t = peek() ?: return error("expected object")
        return when (t.kind) {
            TurtleTokenKind.Literal, TurtleTokenKind.Number, TurtleTokenKind.Boolean -> parseLiteral()
            else -> parseResource()
        }
    }

    private fun parseLiteral(): TurtleTerm? {
        val t = consume()
        var display = t.text
        var iri: String? = null
        if (t.kind == TurtleTokenKind.Literal) {
            if (at(TurtleTokenKind.LangTag)) {
                val lang = consume()
                display = t.text + lang.text
            } else if (at(TurtleTokenKind.DatatypeMark)) {
                consume()
                val dt = peek()
                if (dt != null && (dt.kind == TurtleTokenKind.Iri || dt.kind == TurtleTokenKind.PrefixedName)) {
                    consume()
                    val dtIri = if (dt.kind == TurtleTokenKind.Iri) resolveIri(unbracket(dt.text)) else resolvePrefixed(dt.text)
                    annotate(dt, dtIri)
                    display = t.text + "^^" + dt.text
                    iri = dtIri
                }
            }
        }
        return TurtleTerm(display, iri, TurtleTermKind.Literal, t.start)
    }

    private fun parseBlankNodePropertyList(): TurtleTerm {
        val open = consume() // [
        val id = freshBlank()
        val subject = TurtleTerm(id, id, TurtleTermKind.Anon, open.start)
        if (!atPunct(']')) predicateObjectList(subject)
        if (atPunct(']')) consume() else error("expected ']'")
        return subject
    }

    private fun parseCollection(): TurtleTerm {
        val open = consume() // (
        val items = mutableListOf<TurtleTerm>()
        while (!done() && !atPunct(')')) {
            val item = parseObject() ?: break
            items += item
        }
        if (atPunct(')')) consume() else error("expected ')'")
        val display = items.joinToString(prefix = "(", postfix = ")", separator = " ") { it.display }
        // Keep the collection as one object; a later pass can expand rdf:first/rest if needed.
        return TurtleTerm(display, Turtle.RDF_NIL.takeIf { items.isEmpty() }, TurtleTermKind.Collection, open.start)
    }

    private fun resolvePrefixed(text: String): String? {
        val cut = text.indexOf(':')
        if (cut < 0) return null
        val prefix = text.substring(0, cut)
        val local = text.substring(cut + 1)
        val ns = prefixes[prefix] ?: return null
        return ns + local
    }

    private fun resolveIri(iri: String): String {
        val b = base
        if (b == null || iri.contains(':') && !iri.startsWith("#")) return iri
        return if (iri.startsWith("#") || iri.startsWith("/")) {
            // Too rough for a full RFC 3986 join; enough for ontology files that use absolute IRIs.
            b.substringBefore('#') + iri
        } else {
            b.substringBeforeLast('/') + "/" + iri
        }
    }

    private fun applyResolutions() {
        // Fill resolvedIri on highlight tokens the statement walk may have missed.
        val filled = resolved.map { t ->
            val iri = t.resolvedIri ?: when (t.kind) {
                TurtleTokenKind.KeywordA -> Turtle.RDF_TYPE
                TurtleTokenKind.PrefixedName -> resolvePrefixed(t.text)
                TurtleTokenKind.Iri -> resolveIri(unbracket(t.text))
                TurtleTokenKind.BlankNode -> t.text
                else -> null
            }
            if (iri != null && t.resolvedIri == null) t.copy(resolvedIri = iri) else t
        }
        resolved.clear()
        resolved.addAll(filled)
    }

    private fun annotate(token: TurtleToken, iri: String?) {
        if (iri == null) return
        val hit = indexByStart[token.start]?.takeIf { resolved[it].end == token.end && resolved[it].kind == token.kind }
        val idx = hit ?: resolved.indexOfFirst { it.start == token.start && it.end == token.end && it.kind == token.kind }
        if (idx >= 0) resolved[idx] = resolved[idx].copy(resolvedIri = iri)
    }

    private fun freshBlank(): String = "_:b${++bnodes}"

    private fun unbracket(text: String) = text.removePrefix("<").removeSuffix(">")

    private fun peek(): TurtleToken? = sig.getOrNull(i)

    private fun consume(): TurtleToken = sig[i++]

    private fun done() = i >= sig.size

    private fun at(kind: TurtleTokenKind) = peek()?.kind == kind

    private fun atPunct(c: Char) = peek()?.kind == TurtleTokenKind.Punctuation && peek()?.text == c.toString()

    private fun expectDot() {
        if (atPunct('.')) consume() else error("expected '.'")
    }

    private fun error(msg: String): TurtleTerm? {
        val here = peek()?.let { " at ${it.start} '${it.text}'" } ?: " at end"
        errors += msg + here
        return null
    }

    private fun recover() {
        while (!done() && !atPunct('.')) consume()
        if (atPunct('.')) consume()
    }
}
