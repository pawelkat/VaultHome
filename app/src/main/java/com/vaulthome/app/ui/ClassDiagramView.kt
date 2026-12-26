@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.vaulthome.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vaulthome.app.graph.ClassDiagram
import com.vaulthome.app.graph.CachedClassDiagram
import com.vaulthome.app.graph.ClassDiagramCache
import com.vaulthome.app.graph.ClassDiagramFingerprint
import com.vaulthome.app.graph.ClassDiagramSource
import com.vaulthome.app.graph.ClassDiagramExtractor
import com.vaulthome.app.graph.ClassDiagramLayout
import com.vaulthome.app.graph.ClassDiagramLoader
import com.vaulthome.app.graph.ClassDiagramSearch
import com.vaulthome.app.graph.DiagramAxis
import com.vaulthome.app.graph.DiagramClass
import com.vaulthome.app.graph.DiagramEdgeKind
import com.vaulthome.app.graph.DiagramLayoutResult
import com.vaulthome.app.graph.DiagramMatchKind
import com.vaulthome.app.graph.DiagramNamespace
import com.vaulthome.app.graph.DiagramRect
import com.vaulthome.app.graph.TripleInspector
import com.vaulthome.app.graph.VaultGraphSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

private val CanvasBg = Color(0xFF0B0B0B)
private val CardBg = Color(0xFF161616)
private val CardBorder = Color(0xFF3A3A3A)
private val EdgeColor = Color(0xFF7A7A7A)
private val InheritColor = Color(0xFFBDBDBD)
private val SelectColor = Color(0xFFFFD54F)
private val MatchColor = Color(0xFF4FC3F7)
private val LinkBlue = Color(0xFF8AB4F8)

fun axisColor(axis: DiagramAxis): Color = when (axis) {
    DiagramAxis.HARDWARE -> Color(0xFF3D6FB5)
    DiagramAxis.AGENT -> Color(0xFF8E5BB5)
    DiagramAxis.SOFTWARE -> Color(0xFF3E8E6E)
    DiagramAxis.PROJECT -> Color(0xFFB58A3D)
    DiagramAxis.SYNC -> Color(0xFF3D9AB5)
    DiagramAxis.DRIFT -> Color(0xFFB5503D)
    DiagramAxis.OTHER -> Color(0xFF555555)
}

private const val BOX_W = 230f
private const val HEADER_H = 40f
private const val ATTR_H = 17f
private const val PAD = 6f
private const val MAX_ATTRS = 5

private fun shownAttrs(c: DiagramClass) = min(c.attributes.size, MAX_ATTRS)

fun classBoxSize(c: DiagramClass): Pair<Float, Float> {
    val n = shownAttrs(c)
    val more = if (c.attributes.size > MAX_ATTRS) 1 else 0
    val rows = if (n + more == 0) 1 else n + more
    return BOX_W to (HEADER_H + PAD + rows * ATTR_H + PAD)
}

private enum class DiagramFilter(val label: String) {
    ALL("All"), HARDWARE("Hardware"), AGENTS("Agents"), SOFTWARE("Software"), PROJECTS("Projects"),
    SYNC("Sync"), DRIFT("Drift"), OTHER("Other"), VAULT("vault:"), ZORG("zorg:");

    fun accepts(c: DiagramClass): Boolean = when (this) {
        ALL -> true
        HARDWARE -> c.axis == DiagramAxis.HARDWARE
        AGENTS -> c.axis == DiagramAxis.AGENT
        SOFTWARE -> c.axis == DiagramAxis.SOFTWARE
        PROJECTS -> c.axis == DiagramAxis.PROJECT
        SYNC -> c.axis == DiagramAxis.SYNC
        DRIFT -> c.axis == DiagramAxis.DRIFT
        OTHER -> c.axis == DiagramAxis.OTHER
        VAULT -> c.namespace == DiagramNamespace.VAULT
        ZORG -> c.namespace == DiagramNamespace.ZORG
    }
}

private class Camera {
    var scale by mutableStateOf(1f)
    var ox by mutableStateOf(0f)
    var oy by mutableStateOf(0f)
}

/** Focus request: centre [iri] (null = fit all). */
private data class FocusReq(val iri: String?, val seq: Int)

/**
 * Graph page "Diagram" view: UML class diagram of the ontology schema with integrated search.
 * Instances appear only in the inspector of the selected class.
 */
@Composable
fun ClassDiagramView(
    sync: VaultGraphSync?,
    reloadKey: Any?,
    onOpenFile: (String) -> Unit,
    onInspectFile: (String) -> Unit = {},
    previewDiagram: ClassDiagram? = null,
) {
    // Process-level + disk cache: a diagram built earlier in this process is shown at once (tab switch, coming
    // back to the Graph page); the effect below only rebuilds it when the graph fingerprint changed.
    val appCtx = LocalContext.current.applicationContext
    val cache = remember(sync) {
        if (previewDiagram != null) null
        else ClassDiagramCache.shared(sync?.cacheDir ?: java.io.File(appCtx.cacheDir, VaultGraphSync.DIR))
    }
    val peeked = remember(cache) { cache?.peek() }
    var diagram by remember { mutableStateOf(previewDiagram ?: peeked?.load?.diagram) }
    var fingerprint by remember { mutableStateOf(peeked?.fingerprint) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(previewDiagram == null && peeked == null) }
    LaunchedEffect(sync, reloadKey, previewDiagram) {
        if (previewDiagram != null) { diagram = previewDiagram; loading = false; return@LaunchedEffect }
        if (sync == null) { loading = false; error = "The graph is not available."; return@LaunchedEffect }
        if (diagram == null) loading = true
        val cached = withContext(Dispatchers.IO) {
            if (sync.backendOrNull() == null) runCatching { sync.sync() }
            // Under the sync lock, so the fingerprint and the extracted triples describe the same store.
            sync.withBackend { b ->
                val fp = ClassDiagramFingerprint.of(b.loadedFiles().map { it.path to (b.fileHash(it.path) ?: "") })
                if (cache != null) cache.getOrBuild(fp) { ClassDiagramLoader.load(b) }
                else CachedClassDiagram(fp, ClassDiagramLoader.load(b), ClassDiagramSource.BUILT)
            }
        }
        if (cached == null) {
            if (diagram == null) diagram = ClassDiagram.EMPTY
            error = "The graph is not loaded yet."
        } else {
            diagram = cached.load.diagram
            fingerprint = cached.fingerprint
            error = cached.load.error
        }
        loading = false
    }

    val d = diagram
    if (d == null || (loading && d.classes.isEmpty())) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text("  Building class diagram…", color = Muted)
        }
        return
    }
    if (d.classes.isEmpty()) {
        Text(error ?: "No ontology classes in the graph. Sync the vault, then reload.", color = if (error != null) Color(0xFFE57373) else Muted, modifier = Modifier.padding(12.dp))
        return
    }
    DiagramContent(d, sync, onOpenFile, cache, fingerprint)
}

@Composable
private fun DiagramContent(
    d: ClassDiagram,
    sync: VaultGraphSync?,
    onOpenFile: (String) -> Unit,
    cache: ClassDiagramCache? = null,
    fingerprint: String? = null,
) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(DiagramFilter.ALL) }
    var selected by remember { mutableStateOf<String?>(null) }
    var focus by remember { mutableStateOf(FocusReq(null, 0)) }
    var showMatches by remember { mutableStateOf(false) }

    val visible = remember(d, filter) { d.classes.filter { filter.accepts(it) }.map { it.iri }.toSet() }
    val layout = remember(d, visible, fingerprint) {
        val compute = { ClassDiagramLayout.layout(d, visible) { classBoxSize(it) } }
        if (cache != null) cache.layout(fingerprint, filter.name, compute) else compute()
    }
    val matches = remember(d, query, visible) { ClassDiagramSearch.search(d, query, visible) }
    val matchClasses = remember(matches) { matches.map { it.classIri }.toSet() }

    fun focusOn(iri: String) {
        selected = iri
        if (iri !in visible) filter = DiagramFilter.ALL
        focus = FocusReq(iri, focus.seq + 1)
    }

    Column(Modifier.fillMaxSize()) {
        // Integrated search bar.
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF1C1C1C)).border(1.dp, Color(0xFF333333), RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("⌕ ", color = Muted)
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) Text("Search classes, attributes, relations, IRIs", color = Muted, style = MaterialTheme.typography.bodyMedium)
                BasicTextField(
                    value = query,
                    onValueChange = { query = it; showMatches = it.isNotBlank() },
                    singleLine = true,
                    textStyle = TextStyle(color = Ink, fontSize = 15.sp),
                    cursorBrush = SolidColor(Ink),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        matches.firstOrNull()?.let { focusOn(it.classIri) }
                        showMatches = false
                    }),
                    modifier = Modifier.fillMaxWidth().testTag("diagram-search"),
                )
            }
            if (query.isNotBlank()) {
                Text(
                    "${matches.size}" + if (matches.size >= 40) "+" else "",
                    color = if (matches.isEmpty()) Color(0xFFE57373) else MatchColor,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 6.dp).clickable { showMatches = !showMatches }.testTag("diagram-match-count"),
                )
                Text("✕", color = Muted, modifier = Modifier.clickable { query = ""; showMatches = false }.padding(horizontal = 6.dp))
            }
        }
        if (showMatches && query.isNotBlank() && matches.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                matches.take(20).forEach { m ->
                    val prefix = when (m.kind) {
                        DiagramMatchKind.CLASS -> ""
                        DiagramMatchKind.ATTRIBUTE -> "· "
                        DiagramMatchKind.RELATION -> "→ "
                    }
                    val cls = d.byIri[m.classIri]?.name ?: m.classIri
                    Text(
                        prefix + m.text + if (m.kind != DiagramMatchKind.CLASS) "  ($cls)" else "",
                        color = Ink,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xFF242424))
                            .border(1.dp, axisColor(d.byIri[m.classIri]?.axis ?: DiagramAxis.OTHER), RoundedCornerShape(12.dp))
                            .clickable { focusOn(m.classIri); showMatches = false }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                            .testTag("diagram-match:${m.classIri}"),
                    )
                }
            }
        }
        // Filter row + Fit / reset zoom.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clipToBounds().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DiagramFilter.entries.forEach { f ->
                    val n = d.classes.count { f.accepts(it) }
                    if (n == 0 && f != DiagramFilter.ALL) return@forEach
                    FilterChip(
                        selected = filter == f,
                        onClick = { filter = f; focus = FocusReq(null, focus.seq + 1) },
                        label = { Text("${f.label} $n") },
                        modifier = Modifier.testTag("diagram-filter:${f.name}"),
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${visible.size} classes · ${d.edges.count { it.kind == DiagramEdgeKind.SUBCLASS && it.from in visible }} inheritance · " +
                    "${d.edges.count { it.kind == DiagramEdgeKind.RELATION && it.from in visible && it.to in visible }} relations",
                color = Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text("Fit", color = LinkBlue, style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.clickable { focus = FocusReq(null, focus.seq + 1) }.padding(horizontal = 10.dp, vertical = 4.dp).testTag("diagram-fit"))
            Text("1:1", color = LinkBlue, style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.clickable { focus = FocusReq("__reset__", focus.seq + 1) }.padding(horizontal = 10.dp, vertical = 4.dp).testTag("diagram-reset"))
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp)) {
            DiagramCanvas(
                d, layout, visible, selected, matchClasses, focus,
                onTap = { iri -> selected = iri },
            )
            val sel = selected?.let { d.byIri[it] }
            if (sel != null) {
                ClassInspector(
                    d, sel, sync, onOpenFile,
                    onSelectClass = { focusOn(it) },
                    onClose = { selected = null },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
    }
}

@Composable
private fun DiagramCanvas(
    d: ClassDiagram,
    layout: DiagramLayoutResult,
    visible: Set<String>,
    selected: String?,
    matchClasses: Set<String>,
    focus: FocusReq,
    onTap: (String?) -> Unit,
) {
    val cam = remember { Camera() }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val measurer = rememberTextMeasurer(cacheSize = 512)
    val density = LocalDensity.current.density
    val neighbors = remember(d, selected) { selected?.let { d.neighborhood(it) } }

    fun fitAll() {
        if (viewport.width == 0 || layout.boxes.isEmpty()) return
        val b = layout.bounds
        val pad = 24f * density
        val s = min((viewport.width - 2 * pad) / max(b.w, 1f), (viewport.height - 2 * pad) / max(b.h, 1f)).coerceIn(0.05f, 1.5f)
        cam.scale = s
        cam.ox = viewport.width / 2f - b.cx * s
        cam.oy = viewport.height / 2f - b.cy * s
    }

    fun targetFor(iri: String): Triple<Float, Float, Float>? {
        val r = layout.boxes[iri] ?: return null
        val s = max(cam.scale, 0.9f).coerceAtMost(1.6f)
        // Centre in the part of the canvas not covered by the inspector.
        return Triple(s, viewport.width / 2f - r.cx * s, viewport.height * 0.36f - r.cy * s)
    }

    var fittedFor by remember { mutableStateOf<DiagramLayoutResult?>(null) }
    LaunchedEffect(layout, viewport) {
        if (viewport.width > 0 && fittedFor !== layout) { fitAll(); fittedFor = layout }
    }
    LaunchedEffect(focus.seq) {
        if (focus.seq == 0 || viewport.width == 0) return@LaunchedEffect
        val iri = focus.iri
        if (iri == null) { fitAll(); return@LaunchedEffect }
        if (iri == "__reset__") {
            val cx = (viewport.width / 2f - cam.ox) / cam.scale
            val cy = (viewport.height / 2f - cam.oy) / cam.scale
            cam.scale = 1f
            cam.ox = viewport.width / 2f - cx
            cam.oy = viewport.height / 2f - cy
            return@LaunchedEffect
        }
        val t = targetFor(iri) ?: return@LaunchedEffect
        val s0 = cam.scale; val x0 = cam.ox; val y0 = cam.oy
        val anim = Animatable(0f)
        anim.animateTo(1f, tween(420)) {
            val p = value
            cam.scale = s0 + (t.first - s0) * p
            cam.ox = x0 + (t.second - x0) * p
            cam.oy = y0 + (t.third - y0) * p
        }
    }
    // Selection from a search on a class hidden by the filter changes the layout; re-focus after it.
    LaunchedEffect(layout) {
        val iri = focus.iri
        if (focus.seq > 0 && iri != null && iri != "__reset__" && fittedFor === layout) {
            targetFor(iri)?.let { cam.scale = it.first; cam.ox = it.second; cam.oy = it.third }
        }
    }

    Canvas(
        Modifier.fillMaxSize().clipToBounds().background(CanvasBg).testTag("diagram-canvas")
            .onSizeChanged { viewport = it }
            .pointerInput(Unit) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val ns = (cam.scale * zoom).coerceIn(0.04f, 3f)
                    val k = ns / cam.scale
                    cam.ox = centroid.x - (centroid.x - cam.ox) * k + pan.x
                    cam.oy = centroid.y - (centroid.y - cam.oy) * k + pan.y
                    cam.scale = ns
                }
            }
            .pointerInput(layout) {
                detectTapGestures { p ->
                    val wx = (p.x - cam.ox) / cam.scale
                    val wy = (p.y - cam.oy) / cam.scale
                    val hit = layout.boxes.entries.firstOrNull { it.value.contains(wx, wy) }?.key
                    onTap(hit)
                }
            },
    ) {
        val s = cam.scale
        val viewL = -cam.ox / s; val viewT = -cam.oy / s
        val viewR = (size.width - cam.ox) / s; val viewB = (size.height - cam.oy) / s
        fun sx(x: Float) = x * s + cam.ox
        fun sy(y: Float) = y * s + cam.oy

        // Connectors first, boxes on top.
        for (e in d.edges) {
            val a = layout.boxes[e.from] ?: continue
            val b = layout.boxes[e.to] ?: continue
            if (max(a.right, b.right) < viewL || min(a.x, b.x) > viewR || max(a.bottom, b.bottom) < viewT || min(a.y, b.y) > viewB) continue
            val highlighted = selected != null && (e.from == selected || e.to == selected)
            val dim = selected != null && !highlighted
            val alpha = if (dim) 0.18f else 1f
            if (e.kind == DiagramEdgeKind.SUBCLASS) {
                drawInheritance(a, b, s, ::sx, ::sy, InheritColor.copy(alpha = if (highlighted) 1f else alpha), highlighted)
            } else {
                drawRelation(a, b, s, ::sx, ::sy, (if (highlighted) SelectColor else EdgeColor).copy(alpha = alpha))
                if ((highlighted || s >= 0.75f) && !dim) {
                    val mid = Offset((sx(a.cx) + sx(b.cx)) / 2, (sy(a.cy) + sy(b.cy)) / 2)
                    drawPill(measurer, e.label, mid, s, if (highlighted) SelectColor else Color(0xFFAAAAAA))
                }
            }
        }

        for ((iri, r) in layout.boxes) {
            if (r.right < viewL || r.x > viewR || r.bottom < viewT || r.y > viewB) continue
            val c = d.byIri[iri] ?: continue
            val dim = neighbors != null && iri !in neighbors
            drawClassBox(
                measurer, c, r, s, ::sx, ::sy, density,
                selected = iri == selected,
                matched = iri in matchClasses,
                dim = dim,
            )
        }
    }
}

private typealias Map1 = (Float) -> Float

private fun DrawScope.drawClassBox(
    m: TextMeasurer, c: DiagramClass, r: DiagramRect, s: Float, sx: Map1, sy: Map1, density: Float,
    selected: Boolean, matched: Boolean, dim: Boolean,
) {
    val a = if (dim) 0.3f else 1f
    val x = sx(r.x); val y = sy(r.y); val w = r.w * s; val h = r.h * s
    val radius = CornerRadius(6f * density * s.coerceAtMost(1f))
    drawRoundRect(CardBg.copy(alpha = a), Offset(x, y), Size(w, h), radius)
    val header = axisColor(c.axis)
    clipRect(x, y, x + w, y + h) {
        drawRoundRect(header.copy(alpha = 0.85f * a), Offset(x, y), Size(w, HEADER_H * s), radius)
        drawRect(header.copy(alpha = 0.85f * a), Offset(x, y + HEADER_H * s / 2), Size(w, HEADER_H * s / 2))
    }
    val border = when {
        selected -> SelectColor
        matched -> MatchColor
        else -> CardBorder
    }
    drawRoundRect(border.copy(alpha = if (dim && !matched) 0.3f else 1f), Offset(x, y), Size(w, h), radius,
        style = Stroke(width = if (selected || matched) 2.5f * density else 1f * density))
    drawLine(CardBorder.copy(alpha = a), Offset(x, y + HEADER_H * s), Offset(x + w, y + HEADER_H * s), 1f * density)

    if (s < 0.22f) return
    fun text(str: String, px: Float, py: Float, sizeSp: Float, color: Color, bold: Boolean = false, italic: Boolean = false, maxW: Float = w - 12f * density * s, mono: Boolean = false) {
        if (str.isEmpty()) return
        val style = TextStyle(
            color = color.copy(alpha = color.alpha * a),
            fontSize = (sizeSp * s / density).sp,
            fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
            fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
        )
        val res = m.measure(AnnotatedString(str), style, maxLines = 1, overflow = TextOverflow.Ellipsis,
            constraints = androidx.compose.ui.unit.Constraints(maxWidth = max(1f, maxW).toInt()))
        drawText(res, topLeft = Offset(px, py))
    }
    val padX = 8f * s
    val stereo = "«${c.namespace.prefix.ifEmpty { "class" }}»"
    text(stereo, x + padX, y + 3f * s, 10f, Color(0xFFE0E0E0), italic = true)
    text(c.name, x + padX, y + 18f * s, 14f, Color.White, bold = true, maxW = w - 2 * padX)

    val attrs = c.attributes
    if (attrs.isEmpty()) {
        text("(no attributes)", x + padX, y + (HEADER_H + PAD) * s, 11f, Color(0xFF777777), italic = true, mono = true)
        return
    }
    val n = shownAttrs(c)
    for (i in 0 until n) {
        val at = attrs[i]
        val inh = if (at.inheritedFrom != null) "↑ " else "+ "
        val color = if (at.inheritedFrom != null) Color(0xFF9E9E9E) else Color(0xFFD6D6D6)
        text("$inh${at.name}: ${at.range}", x + padX, y + (HEADER_H + PAD + i * ATTR_H) * s, 11.5f, color, mono = true)
    }
    if (attrs.size > MAX_ATTRS) {
        text("+${attrs.size - MAX_ATTRS} more", x + padX, y + (HEADER_H + PAD + n * ATTR_H) * s, 11f, Color(0xFF8AB4F8), mono = true)
    }
}

/** Point where the segment from the rect centre toward (tx, ty) leaves the rect. */
private fun borderPoint(r: DiagramRect, tx: Float, ty: Float): Offset {
    val dx = tx - r.cx; val dy = ty - r.cy
    if (dx == 0f && dy == 0f) return Offset(r.cx, r.cy)
    val sx = if (dx != 0f) (r.w / 2) / kotlin.math.abs(dx) else Float.POSITIVE_INFINITY
    val sy = if (dy != 0f) (r.h / 2) / kotlin.math.abs(dy) else Float.POSITIVE_INFINITY
    val t = min(sx, sy)
    return Offset(r.cx + dx * t, r.cy + dy * t)
}

private fun DrawScope.drawInheritance(child: DiagramRect, parent: DiagramRect, s: Float, sx: Map1, sy: Map1, color: Color, strong: Boolean) {
    val from = if (parent.cy <= child.cy) Offset(child.cx, child.y) else borderPoint(child, parent.cx, parent.cy)
    val to = if (parent.cy <= child.cy) Offset(parent.cx, parent.bottom) else borderPoint(parent, child.cx, child.cy)
    val p1 = Offset(sx(from.x), sy(from.y))
    val p2 = Offset(sx(to.x), sy(to.y))
    val len = 13f * s.coerceIn(0.5f, 1.5f)
    val half = 8f * s.coerceIn(0.5f, 1.5f)
    // Direction into the parent.
    val vx = p2.x - p1.x; val vy = p2.y - p1.y
    val n = sqrt(vx * vx + vy * vy).coerceAtLeast(0.001f)
    val ux = vx / n; val uy = vy / n
    val base = Offset(p2.x - ux * len, p2.y - uy * len)
    val path = Path()
    if (parent.cy <= child.cy && kotlin.math.abs(child.cx - parent.cx) > 1f) {
        val midY = (p1.y + base.y) / 2
        path.moveTo(p1.x, p1.y); path.lineTo(p1.x, midY); path.lineTo(base.x, midY); path.lineTo(base.x, base.y)
    } else {
        path.moveTo(p1.x, p1.y); path.lineTo(base.x, base.y)
    }
    drawPath(path, color, style = Stroke(width = (if (strong) 2.2f else 1.4f) * density))
    val tri = Path().apply {
        moveTo(p2.x, p2.y)
        lineTo(base.x - uy * half, base.y + ux * half)
        lineTo(base.x + uy * half, base.y - ux * half)
        close()
    }
    drawPath(tri, CardBg)
    drawPath(tri, color, style = Stroke(width = 1.4f * density))
}

private fun DrawScope.drawRelation(from: DiagramRect, to: DiagramRect, s: Float, sx: Map1, sy: Map1, color: Color) {
    if (from == to) {
        // self relation: small loop at the top-right corner
        val x = sx(from.right); val y = sy(from.y)
        drawArc(color, -60f, 300f, false, Offset(x - 18f * s, y - 12f * s), Size(26f * s, 22f * s), style = Stroke(1.4f * density))
        return
    }
    val a = borderPoint(from, to.cx, to.cy)
    val b = borderPoint(to, from.cx, from.cy)
    val p1 = Offset(sx(a.x), sy(a.y))
    val p2 = Offset(sx(b.x), sy(b.y))
    drawLine(color, p1, p2, 1.3f * density)
    val vx = p2.x - p1.x; val vy = p2.y - p1.y
    val n = sqrt(vx * vx + vy * vy).coerceAtLeast(0.001f)
    val ux = vx / n; val uy = vy / n
    val len = 11f * s.coerceIn(0.5f, 1.5f)
    val half = 5f * s.coerceIn(0.5f, 1.5f)
    val base = Offset(p2.x - ux * len, p2.y - uy * len)
    val tri = Path().apply {
        moveTo(p2.x, p2.y)
        lineTo(base.x - uy * half, base.y + ux * half)
        lineTo(base.x + uy * half, base.y - ux * half)
        close()
    }
    drawPath(tri, color)
}

private fun DrawScope.drawPill(m: TextMeasurer, label: String, center: Offset, s: Float, color: Color) {
    if (label.isEmpty()) return
    val style = TextStyle(color = color, fontSize = (10.5f * s.coerceIn(0.7f, 1.3f) / density).sp)
    val res = m.measure(AnnotatedString(label), style, maxLines = 1)
    val w = res.size.width + 10f; val h = res.size.height + 2f
    val tl = Offset(center.x - w / 2, center.y - h / 2)
    drawRoundRect(Color(0xEE111111), tl, Size(w, h), CornerRadius(h / 2))
    drawRoundRect(color.copy(alpha = 0.5f), tl, Size(w, h), CornerRadius(h / 2), style = Stroke(1f))
    drawText(res, topLeft = Offset(tl.x + 5f, tl.y + 1f))
}

@Composable
private fun ClassInspector(
    d: ClassDiagram,
    c: DiagramClass,
    sync: VaultGraphSync?,
    onOpenFile: (String) -> Unit,
    onSelectClass: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInstances by remember(c.iri) { mutableStateOf(false) }
    var instanceDetail by remember(c.iri) { mutableStateOf<String?>(null) }
    var detailTriples by remember(c.iri) { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    LaunchedEffect(instanceDetail) {
        val iri = instanceDetail
        detailTriples = if (iri == null) emptyList() else withContext(Dispatchers.IO) { ClassDiagramLoader.instanceTriples(sync?.backendOrNull(), iri) }
    }
    val instances = d.instancesOf(c.iri)
    val outgoing = d.edges.filter { it.kind == DiagramEdgeKind.RELATION && it.from == c.iri }
    val incoming = d.edges.filter { it.kind == DiagramEdgeKind.RELATION && it.to == c.iri && it.from != c.iri }
    fun name(iri: String): String {
        val local = ClassDiagramExtractor.localName(iri)
        val clash = d.classes.count { it.name == local } > 1
        if (!clash) return local
        val ns = DiagramNamespace.of(iri)
        if (ns.prefix.isNotEmpty()) return "${ns.prefix}:$local"
        val p = TripleInspector.prefixed(iri)
        return p?.second ?: local
    }
    Column(
        modifier.fillMaxWidth().heightIn(max = 340.dp).clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
            .background(Color(0xFF141414)).border(1.dp, axisColor(c.axis), RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
            .testTag("diagram-inspector"),
    ) {
        Row(Modifier.fillMaxWidth().background(axisColor(c.axis).copy(alpha = 0.5f)).padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("«${c.namespace.prefix}» ${c.axis.label}", color = Color(0xFFE0E0E0), style = MaterialTheme.typography.labelSmall, fontStyle = FontStyle.Italic)
                Text(c.name + if (c.label != c.name) "  · ${c.label}" else "", color = Color.White, style = MaterialTheme.typography.titleSmall)
            }
            Text("✕", color = Ink, modifier = Modifier.clickable(onClick = onClose).padding(8.dp).testTag("diagram-inspector-close"))
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(c.iri, color = Muted, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
            c.comment?.let { Text(it, color = Ink, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp)) }
            if (c.superClasses.isNotEmpty()) LinkRow("Superclasses", c.superClasses.map { name(it) to it }, onSelectClass)
            if (c.subClasses.isNotEmpty()) LinkRow("Subclasses", c.subClasses.map { name(it) to it }, onSelectClass)
            if (c.attributes.isNotEmpty()) {
                SectionTitle("Attributes (${c.attributes.size})")
                c.attributes.forEach { a ->
                    Text(
                        (if (a.inheritedFrom != null) "↑ " else "+ ") + "${a.name}: ${a.range}" +
                            (a.inheritedFrom?.let { "   (from ${name(it)})" } ?: ""),
                        color = if (a.inheritedFrom != null) Muted else Ink,
                        fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (outgoing.isNotEmpty()) LinkRow("Outgoing relations", outgoing.map { "${it.label} → ${name(it.to)}" to it.to }, onSelectClass)
            if (incoming.isNotEmpty()) LinkRow("Incoming relations", incoming.map { "${name(it.from)} · ${it.label} →" to it.from }, onSelectClass)

            // Instances only for the selected class, collapsed until tapped.
            Text(
                (if (showInstances) "▾ " else "▸ ") + "Instances (${instances.size})",
                color = LinkBlue, style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.clickable { showInstances = !showInstances }.padding(vertical = 6.dp).testTag("diagram-instances-toggle"),
            )
            if (showInstances) {
                if (instances.isEmpty()) Text("No instances of this class in the vault graph.", color = Muted, style = MaterialTheme.typography.bodySmall)
                instances.forEach { inst ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                inst.label + "  :" + inst.types.joinToString(", ") { name(it) },
                                color = Ink, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f)
                                    .clickable { instanceDetail = if (instanceDetail == inst.iri) null else inst.iri },
                            )
                            inst.notePath?.let { p ->
                                Text("Open note", color = LinkBlue, style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.clickable { onOpenFile(p) }.padding(horizontal = 6.dp, vertical = 2.dp))
                            }
                        }
                        if (instanceDetail == inst.iri) {
                            Text(inst.iri, color = Muted, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
                            detailTriples.forEach { (p, o) ->
                                Text(
                                    "${short(p)}  ${short(o)}",
                                    color = Color(0xFFBFBFBF), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun short(term: String): String {
    val p = TripleInspector.prefixed(term)
    return p?.second ?: term
}

@Composable
private fun SectionTitle(t: String) {
    Text(t, color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp, bottom = 2.dp))
}

@Composable
private fun LinkRow(title: String, links: List<Pair<String, String>>, onSelect: (String) -> Unit) {
    SectionTitle(title)
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        links.forEach { (text, iri) ->
            Text(
                text, color = LinkBlue, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.clickable { onSelect(iri) }.padding(vertical = 3.dp).testTag("diagram-link:$iri"),
            )
        }
    }
}
