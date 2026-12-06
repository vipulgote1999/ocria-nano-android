package ocria

/**
 * Geometry ported from LiteParse's `ocr/ocria/img.rs` and `det.rs`
 * (Apache-2.0, © LlamaIndex): min-area rectangles via convex hull + rotating
 * calipers, `boxPoints`, and quad corner ordering.
 */
object Geom {

    data class P(val x: Double, val y: Double)

    data class RotRect(val cx: Double, val cy: Double, val w: Double, val h: Double, val angle: Double)

    private fun cross(o: P, a: P, b: P): Double =
        (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

    /** Smallest-area rectangle around the points, as `cv2.minAreaRect` / LiteParse's version. */
    fun minAreaRect(points: List<P>): RotRect {
        val p = points.sortedWith(compareBy({ it.x }, { it.y })).distinct()
        if (p.size == 1) return RotRect(p[0].x, p[0].y, 0.0, 0.0, 0.0)
        if (p.isEmpty()) return RotRect(0.0, 0.0, 0.0, 0.0, 0.0)

        // monotone chain
        val hull = ArrayList<P>(p.size * 2)
        for (q in p) {
            while (hull.size >= 2 && cross(hull[hull.size - 2], hull[hull.size - 1], q) <= 0.0) hull.removeAt(hull.size - 1)
            hull.add(q)
        }
        val lower = hull.size + 1
        for (q in p.asReversed().drop(1)) {
            while (hull.size >= lower && cross(hull[hull.size - 2], hull[hull.size - 1], q) <= 0.0) hull.removeAt(hull.size - 1)
            hull.add(q)
        }
        hull.removeAt(hull.size - 1)

        var bestArea = Double.MAX_VALUE
        var best: RotRect? = null
        for (i in hull.indices) {
            val a = hull[i]
            val b = hull[(i + 1) % hull.size]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val len = kotlin.math.hypot(dx, dy)
            if (len == 0.0) continue
            val ux = dx / len
            val uy = dy / len
            val vx = -uy
            val vy = ux
            var u0 = Double.POSITIVE_INFINITY
            var u1 = Double.NEGATIVE_INFINITY
            var v0 = Double.POSITIVE_INFINITY
            var v1 = Double.NEGATIVE_INFINITY
            for (q in hull) {
                val pu = q.x * ux + q.y * uy
                val pv = q.x * vx + q.y * vy
                if (pu < u0) u0 = pu
                if (pu > u1) u1 = pu
                if (pv < v0) v0 = pv
                if (pv > v1) v1 = pv
            }
            val area = (u1 - u0) * (v1 - v0)
            if (area < bestArea) {
                bestArea = area
                val cu = (u0 + u1) / 2.0
                val cv = (v0 + v1) / 2.0
                best = RotRect(
                    cx = cu * ux + cv * vx,
                    cy = cu * uy + cv * vy,
                    w = u1 - u0,
                    h = v1 - v0,
                    angle = Math.toDegrees(kotlin.math.atan2(uy, ux)),
                )
            }
        }
        return best ?: RotRect(p[0].x, p[0].y, 0.0, 0.0, 0.0)
    }

    /** `cv2.boxPoints`: TL-ish corner order from the rotated rect. */
    fun boxPoints(r: RotRect): List<P> {
        val a = Math.toRadians(r.angle)
        val b = Math.cos(a) * 0.5
        val c = Math.sin(a) * 0.5
        val p0 = P(r.cx - c * r.h - b * r.w, r.cy + b * r.h - c * r.w)
        val p1 = P(r.cx + c * r.h - b * r.w, r.cy - b * r.h - c * r.w)
        val p2 = P(2.0 * r.cx - p0.x, 2.0 * r.cy - p0.y)
        val p3 = P(2.0 * r.cx - p1.x, 2.0 * r.cy - p1.y)
        return listOf(p0, p1, p2, p3)
    }

    fun norm(x: Double, y: Double): Double = kotlin.math.hypot(x, y)

    /**
     * Corners as [top-left, top-right, bottom-right, bottom-left] along the line's long axis,
     * matching LiteParse's `order_quad`.
     */
    fun orderQuad(q: List<P>): List<P> {
        val cx = (q[0].x + q[1].x + q[2].x + q[3].x) / 4.0
        val cy = (q[0].y + q[1].y + q[2].y + q[3].y) / 4.0
        val e1 = P(q[1].x - q[0].x, q[1].y - q[0].y)
        val e2 = P(q[2].x - q[1].x, q[2].y - q[1].y)
        val n1 = norm(e1.x, e1.y)
        val n2 = norm(e2.x, e2.y)
        val long: P
        val short: P
        if (n1 >= n2) { long = e1; short = e2 } else { long = e2; short = e1 }
        var u = if (norm(long.x, long.y) < 1.5 * norm(short.x, short.y) &&
            kotlin.math.abs(short.x) > kotlin.math.abs(long.x)
        ) short else long
        val n = norm(u.x, u.y) + 1e-6
        u = P(u.x / n, u.y / n)
        if (u.x < 0.0) u = P(-u.x, -u.y)
        val v = P(-u.y, u.x)
        val a = q.map { (it.x - cx) * u.x + (it.y - cy) * u.y }
        val b = q.map { (it.x - cx) * v.x + (it.y - cy) * v.y }
        fun pick(max: Boolean, f: (Int) -> Double): Int {
            var best = 0
            for (i in 1 until 4) {
                if ((max && f(i) > f(best)) || (!max && f(i) < f(best))) best = i
            }
            return best
        }
        val tl = pick(false) { a[it] + b[it] }
        val tr = pick(true) { a[it] - b[it] }
        val br = pick(true) { a[it] + b[it] }
        val bl = pick(false) { a[it] - b[it] }
        return listOf(q[tl], q[tr], q[br], q[bl])
    }

    fun extent(q: List<P>): DoubleArray {
        var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE
        var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
        for (p in q) {
            if (p.x < x0) x0 = p.x
            if (p.y < y0) y0 = p.y
            if (p.x > x1) x1 = p.x
            if (p.y > y1) y1 = p.y
        }
        return doubleArrayOf(x0, y0, x1, y1)
    }

    /** A quad's height: its left edge. */
    fun quadH(q: List<P>): Double = norm(q[3].x - q[0].x, q[3].y - q[0].y)

    fun centre(q: List<P>): P = P(
        (q[0].x + q[1].x + q[2].x + q[3].x) / 4.0,
        (q[0].y + q[1].y + q[2].y + q[3].y) / 4.0,
    )

    /** Axis-aligned box of a quad. */
    fun aabb(q: List<P>): BBox {
        val e = extent(q)
        return BBox.fromLtrb(e[0], e[1], e[2], e[3])
    }
}
