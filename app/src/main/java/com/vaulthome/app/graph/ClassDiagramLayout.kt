package com.vaulthome.app.graph

/** Axis-aligned box in diagram units. */
data class DiagramRect(val x: Float, val y: Float, val w: Float, val h: Float) {
    val right: Float get() = x + w
    val bottom: Float get() = y + h
    val cx: Float get() = x + w / 2
    val cy: Float get() = y + h / 2
    fun contains(px: Float, py: Float) = px >= x && px <= right && py >= y && py <= bottom
    fun overlaps(o: DiagramRect, gap: Float = 0f) =
        x < o.right + gap && o.x < right + gap && y < o.bottom + gap && o.y < bottom + gap
    fun translated(dx: Float, dy: Float) = copy(x = x + dx, y = y + dy)
}

data class DiagramLayoutResult(
    val boxes: Map<String, DiagramRect>,
    /** Inheritance layer (0 = top, roots) per class. */
    val layers: Map<String, Int>,
) {
    val bounds: DiagramRect
        get() {
            if (boxes.isEmpty()) return DiagramRect(0f, 0f, 1f, 1f)
            val l = boxes.values.minOf { it.x }
            val t = boxes.values.minOf { it.y }
            val r = boxes.values.maxOf { it.right }
            val b = boxes.values.maxOf { it.bottom }
            return DiagramRect(l, t, r - l, b - t)
        }

    companion object {
        val EMPTY = DiagramLayoutResult(emptyMap(), emptyMap())
    }
}

/**
 * Deterministic layered (Sugiyama-style) layout for the UML class diagram: superclasses above their subclasses,
 * weakly connected groups packed side by side into bands, ordering by barycenter sweeps, and a final
 * separation pass that guarantees no two boxes overlap.
 */
object ClassDiagramLayout {
    const val H_GAP = 28f
    const val V_GAP = 64f
    const val GROUP_GAP = 56f
    const val MAX_ROW_WIDTH = 2400f
    const val MAX_LAYER_WIDTH = 1500f

    /** Box size in diagram units; the UI measures text, tests pass fixed sizes. */
    fun interface Sizer {
        fun size(c: DiagramClass): Pair<Float, Float>
    }

    fun layout(diagram: ClassDiagram, visible: Set<String>? = null, sizer: Sizer): DiagramLayoutResult {
        val classes = diagram.classes.filter { visible == null || it.iri in visible }.sortedBy { it.iri }
        if (classes.isEmpty()) return DiagramLayoutResult.EMPTY
        val ids = classes.map { it.iri }
        val idSet = ids.toSet()
        val size = classes.associate { it.iri to sizer.size(it) }

        // Inheritance edges inside the visible set: parent -> children.
        val parents = ids.associateWith { mutableListOf<String>() }
        val children = ids.associateWith { mutableListOf<String>() }
        val related = ids.associateWith { mutableSetOf<String>() }
        for (e in diagram.edges) {
            if (e.from !in idSet || e.to !in idSet || e.from == e.to) continue
            related.getValue(e.from) += e.to
            related.getValue(e.to) += e.from
            if (e.kind == DiagramEdgeKind.SUBCLASS) {
                parents.getValue(e.from) += e.to
                children.getValue(e.to) += e.from
            }
        }

        // Layers: longest path from the roots; cycles are broken by ignoring back edges.
        val layer = HashMap<String, Int>()
        val state = HashMap<String, Int>() // 1 visiting, 2 done
        fun depth(c: String): Int {
            layer[c]?.let { return it }
            state[c] = 1
            var d = 0
            for (p in parents.getValue(c).sorted()) {
                if (state[p] == 1) continue
                d = maxOf(d, depth(p) + 1)
            }
            state[c] = 2
            layer[c] = d
            return d
        }
        ids.forEach { depth(it) }

        // Weakly connected groups (through inheritance and relations), ordered by their top class name.
        val group = HashMap<String, Int>()
        var g = 0
        for (start in ids) {
            if (start in group) continue
            val stack = ArrayDeque(listOf(start))
            group[start] = g
            while (stack.isNotEmpty()) {
                val x = stack.removeLast()
                for (n in related.getValue(x).sorted()) if (n !in group) { group[n] = g; stack.addLast(n) }
            }
            g++
        }
        val groups = (0 until g).map { gi -> ids.filter { group[it] == gi } }
            .sortedWith(compareBy<List<String>>({ -(it.size) }, { it.minOf { c -> diagram.byIri[c]?.name?.lowercase() ?: c } }))

        val boxes = HashMap<String, DiagramRect>()
        var bandTop = 0f
        var cursorX = 0f
        var bandHeight = 0f
        for (grp in groups) {
            val placed = layoutGroup(grp, layer, parents, children, related, size, diagram)
            val w = placed.values.maxOf { it.right } - placed.values.minOf { it.x }
            val h = placed.values.maxOf { it.bottom } - placed.values.minOf { it.y }
            if (cursorX > 0f && cursorX + w > MAX_ROW_WIDTH) {
                bandTop += bandHeight + GROUP_GAP
                cursorX = 0f
                bandHeight = 0f
            }
            val minX = placed.values.minOf { it.x }
            val minY = placed.values.minOf { it.y }
            for ((k, r) in placed) boxes[k] = r.translated(cursorX - minX, bandTop - minY)
            cursorX += w + GROUP_GAP
            bandHeight = maxOf(bandHeight, h)
        }
        separate(boxes)
        return DiagramLayoutResult(boxes, ids.associateWith { layer.getValue(it) })
    }

    private fun layoutGroup(
        grp: List<String>,
        layer: Map<String, Int>,
        parents: Map<String, List<String>>,
        children: Map<String, List<String>>,
        related: Map<String, Set<String>>,
        size: Map<String, Pair<Float, Float>>,
        diagram: ClassDiagram,
    ): Map<String, DiagramRect> {
        val minLayer = grp.minOf { layer.getValue(it) }
        // A wide inheritance layer wraps into several rows of at most MAX_LAYER_WIDTH.
        val rows = mutableListOf<MutableList<String>>()
        for ((_, members) in grp.groupBy { layer.getValue(it) - minLayer }.toSortedMap()) {
            var cur = mutableListOf<String>()
            var w = 0f
            for (c in members.sortedBy { diagram.byIri[it]?.name?.lowercase() ?: it }) {
                val cw = size.getValue(c).first
                if (cur.isNotEmpty() && w + H_GAP + cw > MAX_LAYER_WIDTH) {
                    rows += cur; cur = mutableListOf(); w = 0f
                }
                w += if (cur.isEmpty()) cw else H_GAP + cw
                cur += c
            }
            if (cur.isNotEmpty()) rows += cur
        }
        fun name(c: String) = diagram.byIri[c]?.name?.lowercase() ?: c

        fun positions(row: List<String>): Map<String, Float> {
            var x = 0f
            val out = HashMap<String, Float>()
            for (c in row) {
                val w = size.getValue(c).first
                out[c] = x + w / 2
                x += w + H_GAP
            }
            return out
        }

        // Barycenter sweeps: order each row by the mean position of its neighbours in the adjacent row.
        repeat(4) { sweep ->
            val order = if (sweep % 2 == 0) rows.indices.toList() else rows.indices.reversed().toList()
            for (i in order) {
                val ref = if (sweep % 2 == 0) i - 1 else i + 1
                if (ref !in rows.indices) continue
                val refPos = positions(rows[ref])
                val row = rows[i]
                val bary = row.associateWith { c ->
                    val ns = related.getValue(c).filter { it in refPos }
                    if (ns.isEmpty()) null else ns.map { refPos.getValue(it) }.average().toFloat()
                }
                val cur = positions(row)
                row.sortWith(compareBy({ bary[it] ?: cur.getValue(it) }, { name(it) }))
            }
        }

        val out = HashMap<String, DiagramRect>()
        var y = 0f
        for (row in rows) {
            val rowH = row.maxOf { size.getValue(it).second }
            var x = 0f
            for (c in row) {
                val (w, h) = size.getValue(c)
                out[c] = DiagramRect(x, y, w, h)
                x += w + H_GAP
            }
            y += rowH + V_GAP
        }
        // Centre rows and pull boxes toward their parents' centres without changing order or overlapping.
        val widest = rows.maxOf { row -> row.sumOf { size.getValue(it).first.toDouble() }.toFloat() + H_GAP * (row.size - 1) }
        for (row in rows) {
            val rowW = row.sumOf { size.getValue(it).first.toDouble() }.toFloat() + H_GAP * (row.size - 1)
            val shift = (widest - rowW) / 2
            for (c in row) out[c] = out.getValue(c).translated(shift, 0f)
        }
        repeat(3) {
            for (row in rows) {
                for ((i, c) in row.withIndex()) {
                    val ps = parents.getValue(c).mapNotNull { out[it]?.cx }
                    if (ps.isEmpty()) continue
                    val want = ps.average().toFloat()
                    val r = out.getValue(c)
                    val leftLimit = if (i == 0) Float.NEGATIVE_INFINITY else out.getValue(row[i - 1]).right + H_GAP
                    val rightLimit = if (i == row.lastIndex) Float.POSITIVE_INFINITY else out.getValue(row[i + 1]).x - H_GAP
                    val nx = want.coerceIn(leftLimit + r.w / 2, rightLimit + r.w / 2) - r.w / 2
                    if (nx.isFinite()) out[c] = r.copy(x = nx)
                }
            }
        }
        @Suppress("UNUSED_VARIABLE") val unused = children
        return out
    }

    /** Push overlapping boxes apart (right / down). Deterministic; keeps the layered order mostly intact. */
    fun separate(boxes: MutableMap<String, DiagramRect>, gap: Float = 8f) {
        val keys = boxes.keys.sorted()
        repeat(50) {
            var moved = false
            for (i in keys.indices) for (j in i + 1 until keys.size) {
                val a = boxes.getValue(keys[i])
                val b = boxes.getValue(keys[j])
                if (!a.overlaps(b, gap)) continue
                moved = true
                val overlapX = minOf(a.right, b.right) - maxOf(a.x, b.x) + gap
                val overlapY = minOf(a.bottom, b.bottom) - maxOf(a.y, b.y) + gap
                if (overlapX < overlapY) {
                    val (left, right) = if (a.cx <= b.cx) keys[i] to keys[j] else keys[j] to keys[i]
                    boxes[right] = boxes.getValue(right).translated(overlapX, 0f)
                    @Suppress("UNUSED_VARIABLE") val l = left
                } else {
                    val lower = if (a.cy <= b.cy) keys[j] else keys[i]
                    boxes[lower] = boxes.getValue(lower).translated(0f, overlapY)
                }
            }
            if (!moved) return
        }
    }
}

enum class DiagramMatchKind { CLASS, ATTRIBUTE, RELATION }

data class DiagramMatch(
    /** Class box to focus. */
    val classIri: String,
    val kind: DiagramMatchKind,
    val text: String,
    val detail: String,
    val score: Int,
)

/** Search across class names, labels, IRIs, attribute names and object-property names. */
object ClassDiagramSearch {
    fun search(diagram: ClassDiagram, query: String, visible: Set<String>? = null, limit: Int = 40): List<DiagramMatch> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val out = mutableListOf<DiagramMatch>()
        fun score(vararg fields: String): Int {
            var best = 0
            for (f in fields) {
                val v = f.lowercase()
                val s = when {
                    v == q -> 100
                    v.startsWith(q) -> 80
                    v.split(' ', '_', '-', ':').any { it.startsWith(q) } -> 70
                    v.contains(q) -> 50
                    else -> 0
                }
                best = maxOf(best, s)
            }
            return best
        }
        val classes = diagram.classes.filter { visible == null || it.iri in visible }
        for (c in classes) {
            val s = score(c.name, c.label, c.iri)
            if (s > 0) out += DiagramMatch(c.iri, DiagramMatchKind.CLASS, c.name, c.namespace.prefix, s + 5)
            for (a in c.attributes) {
                if (a.inheritedFrom != null) continue
                val sa = score(a.name, a.property)
                if (sa > 0) out += DiagramMatch(c.iri, DiagramMatchKind.ATTRIBUTE, "${a.name}: ${a.range}", c.name, sa)
            }
        }
        val visibleSet = classes.map { it.iri }.toSet()
        for (e in diagram.edges) {
            if (e.kind != DiagramEdgeKind.RELATION || e.from !in visibleSet) continue
            val s = score(e.label, e.property ?: "")
            if (s > 0) {
                val from = diagram.byIri[e.from]?.name ?: e.from
                val to = diagram.byIri[e.to]?.name ?: e.to
                out += DiagramMatch(e.from, DiagramMatchKind.RELATION, e.label, "$from → $to", s)
            }
        }
        return out.distinctBy { Triple(it.classIri, it.kind, it.text + it.detail) }
            .sortedWith(compareByDescending<DiagramMatch> { it.score }.thenBy { it.kind.ordinal }.thenBy { it.text.lowercase() }.thenBy { it.detail })
            .take(limit)
    }
}
