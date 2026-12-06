package ocria

/**
 * Table reconstruction from LayoutNet's logits.
 *
 * Ported from LiteParse's `table_model/decode.rs` (Apache-2.0, © LlamaIndex): average-linkage
 * clustering over the same-table head, cells from the same-cell head with a stacked-neighbour
 * override, rows and columns from the row/column heads with spanning-header bridging, and a
 * greedy grid placement. The reference's rule-lattice refinement and wrapped-row folding are
 * not ported (they need ruling lines and PDF text runs).
 */
object TableDecode {

    const val CELL_MARGIN = 1.5f
    const val STACK_GAP = 0.8
    const val GATE = 3.0

    data class Cell(
        val r0: Int, val c0: Int, val r1: Int, val c1: Int,
        val text: String, val bx: DoubleArray,
    )

    data class Grid(
        val cells: List<Cell>,
        val headRows: List<Int>,
        val nRows: Int,
        val nCols: Int,
    )

    /** Average-linkage clustering: merge while the mean logit of a pair exceeds `thresh`. */
    fun avgLink(p: DoubleArray, n: Int, thresh: Double): List<MutableList<Int>> {
        if (n == 0) return emptyList()
        val clusterOf = IntArray(n) { it }
        val members = ArrayList<MutableList<Int>>(n)
        for (i in 0 until n) members.add(mutableListOf(i))
        val alive = BooleanArray(n) { true }
        val sums = p.copyOf()
        val sizes = IntArray(n) { 1 }
        var live = n
        while (live > 1) {
            var bestMean = Double.NEGATIVE_INFINITY
            var ba = -1
            var bb = -1
            for (a in 0 until n) {
                if (!alive[a]) continue
                for (b in a + 1 until n) {
                    if (!alive[b]) continue
                    val mean = sums[a * n + b] / (sizes[a].toDouble() * sizes[b])
                    if (mean > bestMean) { bestMean = mean; ba = a; bb = b }
                }
            }
            if (ba < 0 || bestMean <= thresh) break
            // merge bb into ba
            members[ba].addAll(members[bb])
            members[bb] = mutableListOf()
            sizes[ba] += sizes[bb]
            sizes[bb] = 0
            alive[bb] = false
            clusterOf[bb] = ba
            for (k in 0 until n) {
                if (!alive[k] || k == ba) continue
                sums[ba * n + k] += sums[bb * n + k]
                sums[k * n + ba] = sums[ba * n + k]
            }
            live--
        }
        return members.filter { it.isNotEmpty() }
    }

    /** Units positive with two groups that are negative with each other (a spanning header). */
    private fun bridges(p: DoubleArray, n: Int): List<Int> {
        val out = ArrayList<Int>()
        for (i in 0 until n) {
            val nb = (0 until n).filter { it != i && p[i * n + it] > 0.0 }
            if (nb.size < 2) continue
            var tot = 0
            var negc = 0
            for (a in nb.indices) {
                for (b in a + 1 until nb.size) {
                    tot++
                    if (p[nb[a] * n + nb[b]] < -1.0) negc++
                }
            }
            if (tot > 0 && negc.toDouble() / tot > 0.3) out.add(i)
        }
        return out
    }

    /** Rows/columns: linkage over the non-bridging units, bridging units join what they span. */
    fun spanLink(p: DoubleArray, n: Int): List<MutableList<Int>> {
        val br = bridges(p, n)
        val core = (0 until n).filter { it !in br }
        if (core.isEmpty()) return avgLink(p, n, 0.0)
        val m = core.size
        val sub = DoubleArray(m * m)
        for (a in 0 until m) for (b in 0 until m) sub[a * m + b] = p[core[a] * n + core[b]]
        val groups = avgLink(sub, m, 0.0).map { g ->
            g.map { core[it] }.toMutableList()
        }.toMutableList()
        for (i in br) {
            val means = groups.map { g -> g.sumOf { j -> p[i * n + j] } / g.size }
            var hit = means.indices.filter { means[it] > 0.0 }
            if (hit.isEmpty()) {
                var best = 0
                for (k in 1 until means.size) if (means[k] > means[best]) best = k
                hit = listOf(best)
            }
            for (k in hit) groups[k].add(i)
        }
        for (g in groups) g.sort()
        return groups
    }

    private fun bboxOf(units: List<LayoutNet.Unit>, idx: List<Int>): DoubleArray {
        val b = doubleArrayOf(Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE)
        for (i in idx) {
            val u = units[i].bx
            if (u[0] < b[0]) b[0] = u[0]
            if (u[1] < b[1]) b[1] = u[1]
            if (u[2] > b[2]) b[2] = u[2]
            if (u[3] > b[3]) b[3] = u[3]
        }
        return b
    }

    private fun medianH(units: List<LayoutNet.Unit>): Double {
        if (units.isEmpty()) return 1.0
        val hs = units.map { it.bx[3] - it.bx[1] }.sorted()
        return hs[hs.size / 2].coerceAtLeast(1.0)
    }

    /** `decode_tables`: groups of unit indices, one per table. */
    fun decodeTables(units: List<LayoutNet.Unit>, l: LayoutNet.Logits, thresh: Float = 0f): List<List<Int>> {
        val n = units.size
        val on = (0 until n).filter { l.node(it, 0) > thresh }
        if (on.size < 2) return emptyList()
        val m = on.size
        val p = DoubleArray(m * m)
        for (a in 0 until m) for (b in 0 until m) {
            p[a * m + b] = l.pairHead(0, on[a], on[b]).toDouble()
        }
        var groups = avgLink(p, m, 0.0)
            .filter { it.size >= 2 }
            .map { g -> g.map { on[it] }.toMutableList() }
            .toMutableList()
        val hm = medianH(units)

        // stacked pieces that line up across and sit within 3 lines merge back
        var merged = true
        while (merged && groups.size > 1) {
            merged = false
            outer@ for (a in groups.indices) {
                for (b in groups.indices) {
                    if (a == b) continue
                    val aa = bboxOf(units, groups[a])
                    val bb = bboxOf(units, groups[b])
                    val gap = bb[1] - aa[3]
                    val ov = minOf(aa[2], bb[2]) - maxOf(aa[0], bb[0])
                    if (gap >= 0.0 && gap < 3.0 * 1.4 * hm &&
                        ov > 0.7 * minOf(aa[2] - aa[0], bb[2] - bb[0])
                    ) {
                        groups[a].addAll(groups[b])
                        groups[a].sort()
                        groups.removeAt(b)
                        merged = true
                        break@outer
                    }
                }
            }
        }
        // a small group lying mostly inside a bigger table's box (grown by a line) joins it
        merged = true
        while (merged && groups.size > 1) {
            merged = false
            groups.sortByDescending { it.size }
            outer2@ for (s in groups.indices.reversed()) {
                val sb = bboxOf(units, groups[s])
                val area = ((sb[2] - sb[0]) * (sb[3] - sb[1])).coerceAtLeast(1e-6)
                for (k in groups.indices) {
                    if (k == s) continue
                    val gb = bboxOf(units, groups[k])
                    val grown = doubleArrayOf(
                        gb[0] - 1.4 * hm, gb[1] - 1.4 * hm, gb[2] + 1.4 * hm, gb[3] + 1.4 * hm,
                    )
                    val ix = maxOf(0.0, minOf(sb[2], grown[2]) - maxOf(sb[0], grown[0]))
                    val iy = maxOf(0.0, minOf(sb[3], grown[3]) - maxOf(sb[1], grown[1]))
                    if (ix * iy > 0.8 * area && groups[k].size > groups[s].size) {
                        groups[k].addAll(groups[s])
                        groups[k].sort()
                        groups.removeAt(s)
                        merged = true
                        break@outer2
                    }
                }
            }
        }
        return groups
    }

    /** One table's grid (`decode_grid`): cells, header rows and the grid size. */
    fun decodeGrid(units: List<LayoutNet.Unit>, idx: List<Int>, l: LayoutNet.Logits): Grid {
        val m = idx.size
        if (m == 0) return Grid(emptyList(), emptyList(), 0, 0)
        val bxs = idx.map { units[it].bx }
        val hh = bxs.map { maxOf(it[3] - it[1], 1e-3) }
        fun pr(k: Int, a: Int, b: Int) = l.pairHead(k, idx[a], idx[b])

        val cellP = DoubleArray(m * m)
        val forced = BooleanArray(m * m)
        for (a in 0 until m) {
            for (b in 0 until m) {
                val vgap = maxOf(bxs[b][1] - bxs[a][3], bxs[a][1] - bxs[b][3])
                val xov = minOf(bxs[a][2], bxs[b][2]) - maxOf(bxs[a][0], bxs[b][0])
                val bothHdr = l.node(idx[a], 1) > 0f && l.node(idx[b], 1) > 0f
                val lim = (if (bothHdr) STACK_GAP else STACK_GAP) * minOf(hh[a], hh[b])
                val stacked = vgap < lim && vgap > -0.5 * hh[a] && xov > 0.0
                val f = if (stacked) minOf(pr(1, a, b), pr(2, a, b)) - CELL_MARGIN else Float.NEGATIVE_INFINITY
                forced[a * m + b] = f > 0f
                cellP[a * m + b] = maxOf(pr(3, a, b), f).toDouble()
            }
        }
        var cells = avgLink(cellP, m, 0.0).map { it.toMutableList() }.toMutableList()
        if (cells.size > 1) {
            val of = IntArray(m)
            for ((k, g) in cells.withIndex()) for (i in g) of[i] = k
            val parent = IntArray(cells.size) { it }
            fun root(x0: Int): Int {
                var x = x0
                while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }
                return x
            }
            for (a in 0 until m) for (b in 0 until m) {
                if (!forced[a * m + b]) continue
                val ra = root(of[a]); val rb = root(of[b])
                if (ra != rb) parent[ra] = rb
            }
            val keys = ArrayList<Int>()
            val merged = ArrayList<MutableList<Int>>()
            for ((k, g) in cells.withIndex()) {
                val r = root(k)
                val at = keys.indexOf(r)
                if (at >= 0) merged[at].addAll(g) else { keys.add(r); merged.add(g) }
            }
            for (g in merged) g.sort()
            cells = merged
        }

        var cb = cells.map { cellBBox(units, idx, it) }
        val nc = cells.size
        fun cellLogits(k: Int, lo: Int, hi: Int): DoubleArray {
            val out = DoubleArray(nc * nc)
            for (a in 0 until nc) for (b in a + 1 until nc) {
                var s = 0.0
                for (i in cells[a]) for (j in cells[b]) s += pr(k, i, j).toDouble()
                var v = s / (cells[a].size.toDouble() * cells[b].size)
                if (minOf(cb[a][hi], cb[b][hi]) - maxOf(cb[a][lo], cb[b][lo]) <= 0.0) v -= GATE
                out[a * nc + b] = v
                out[b * nc + a] = v
            }
            return out
        }
        var rows: List<MutableList<Int>>
        var cols: List<MutableList<Int>>
        if (nc > 1) {
            rows = spanLink(cellLogits(1, 1, 3), nc)
            cols = spanLink(cellLogits(2, 0, 2), nc)
        } else {
            rows = listOf(mutableListOf(0)); cols = listOf(mutableListOf(0))
        }
        fun meanOf(g: MutableList<Int>, f: (Int) -> Double) = g.sumOf { f(it) } / g.size
        fun ycen(k: Int) = (cb[k][1] + cb[k][3]) / 2.0
        fun xcen(k: Int) = (cb[k][0] + cb[k][2]) / 2.0
        rows = rows.sortedBy { meanOf(it) { k -> ycen(k) } }
        cols = cols.sortedBy { meanOf(it) { k -> xcen(k) } }

        val rIn = List(nc) { mutableListOf<Int>() }
        val cIn = List(nc) { mutableListOf<Int>() }
        for ((k, g) in rows.withIndex()) for (c in g) rIn[c].add(k)
        for ((k, g) in cols.withIndex()) for (c in g) cIn[c].add(k)

        val nRows0 = rows.size
        val nCols0 = cols.size
        val placed = ArrayList<Cell>()
        val owner = IntArray(nRows0 * nCols0) { -1 }
        val order = (0 until nc).sortedWith(compareBy({ rIn[it].min() }, { cIn[it].min() }))
        for (c in order) {
            var r0 = rIn[c].min(); var r1 = rIn[c].max()
            var c0 = cIn[c].min(); var c1 = cIn[c].max()
            val boxes = cells[c].map { units[idx[it]].bx }
            val text = readingOrder(boxes).joinToString(" ") { units[idx[cells[c][it]]].text }
            val span = ArrayList<Pair<Int, Int>>()
            for (r in r0..r1) for (q in c0..c1) span.add(r to q)
            if (span.any { (r, q) -> owner[r * nCols0 + q] >= 0 }) {
                val free = span.firstOrNull { (r, q) -> owner[r * nCols0 + q] < 0 }
                if (free != null) {
                    r0 = free.first; r1 = free.first; c0 = free.second; c1 = free.second
                } else {
                    val o = owner[r0 * nCols0 + c0]
                    placed[o] = placed[o].copy(text = placed[o].text + " " + text)
                    continue
                }
            }
            val pi = placed.size
            placed.add(Cell(r0, c0, r1, c1, text, cb[c]))
            for (r in r0..r1) for (q in c0..c1) owner[r * nCols0 + q] = pi
        }

        val headRows = rows.indices.filter { k ->
            val us = rows[k].flatMap { cells[it] }
            val pos = us.count { l.node(idx[it], 1) > 0f }
            pos.toDouble() / us.size > 0.5
        }
        return Grid(placed, headRows, nRows0, nCols0)
    }

    private fun cellBBox(units: List<LayoutNet.Unit>, idx: List<Int>, cell: List<Int>): DoubleArray {
        val b = doubleArrayOf(Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE)
        for (i in cell) {
            val u = units[idx[i]].bx
            if (u[0] < b[0]) b[0] = u[0]
            if (u[1] < b[1]) b[1] = u[1]
            if (u[2] > b[2]) b[2] = u[2]
            if (u[3] > b[3]) b[3] = u[3]
        }
        return b
    }

    /** Box indices in reading order: lines top to bottom, left to right within a line. */
    fun readingOrder(boxes: List<DoubleArray>): List<Int> {
        val idx = boxes.indices.sortedBy { (boxes[it][1] + boxes[it][3]) / 2 }
        val lines = ArrayList<MutableList<Int>>()
        var y0 = Double.NaN
        var y1 = Double.NaN
        for (i in idx) {
            val b = boxes[i]
            val ifOverlap = if (lines.isEmpty()) 0.0 else minOf(y1, b[3]) - maxOf(y0, b[1])
            val minH = if (lines.isEmpty()) 0.0 else minOf(y1 - y0, b[3] - b[1])
            if (!lines.isEmpty() && ifOverlap > 0.5 * minH) {
                y0 = minOf(y0, b[1]); y1 = maxOf(y1, b[3])
                lines.last().add(i)
            } else {
                lines.add(mutableListOf(i)); y0 = b[1]; y1 = b[3]
            }
        }
        return lines.flatMap { l -> l.sortedBy { boxes[it][0] } }
    }

    // --------------------------------------------------------------- rendering

    /** HTML table with rowspan/colspan when cells span (Markdown cannot express a span). */
    fun toHtml(grid: Grid): String {
        if (grid.cells.isEmpty() || grid.nRows == 0 || grid.nCols == 0) return ""
        val owner = Array(grid.nRows) { arrayOfNulls<Pair<Cell, Boolean>>(grid.nCols) }
        for (c in grid.cells) {
            val isHead = grid.headRows.contains(c.r0) && (c.r0..c.r1).all { grid.headRows.contains(it) }
            val span = (c.r1 - c.r0 + 1) * (c.c1 - c.c0 + 1)
            owner[c.r0][c.c0] = c to (isHead && span == 1)
        }
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val sb = StringBuilder("<table>\n")
        for (r in 0 until grid.nRows) {
            sb.append("<tr>\n")
            for (q in 0 until grid.nCols) {
                val cell = grid.cells.firstOrNull { it.r0 == r && it.c0 == q } ?: continue
                val tag = if (grid.headRows.contains(r)) "th" else "td"
                val attrs = buildString {
                    if (cell.r1 > cell.r0) append(" rowspan=\"${cell.r1 - cell.r0 + 1}\"")
                    if (cell.c1 > cell.c0) append(" colspan=\"${cell.c1 - cell.c0 + 1}\"")
                }
                sb.append("<$tag$attrs>").append(esc(cell.text)).append("</$tag>\n")
            }
            sb.append("</tr>\n")
        }
        sb.append("</table>")
        return sb.toString()
    }

    /** Markdown table when no cell spans, else HTML. */
    fun toMarkdown(grid: Grid): String {
        if (grid.cells.isEmpty()) return ""
        val spans = grid.cells.any { it.r1 > it.r0 || it.c1 > it.c0 }
        if (spans) return toHtml(grid)
        val sb = StringBuilder()
        for (r in 0 until grid.nRows) {
            val row = (0 until grid.nCols).map { q ->
                grid.cells.firstOrNull { it.r0 == r && it.c0 == q }?.text?.replace("|", "\\|") ?: ""
            }
            sb.append("| ").append(row.joinToString(" | ")).append(" |\n")
            if (r == 0) sb.append("|").append(" --- |".repeat(grid.nCols)).append("\n")
        }
        return sb.toString().trimEnd()
    }
}
