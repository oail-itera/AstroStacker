package id.ac.itera.astrostack.engine

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Model distorsi polinomial (orde 2 atau 3) seperti DSS "bisquared/bicubic":
 *   x' = Σ ax_k · u^i v^j,  y' = Σ ay_k · u^i v^j,  i + j ≤ orde
 * dengan u, v = koordinat ternormalisasi terhadap pusat frame.
 * Menangani proyeksi lensa sudut lebar + distorsi barrel/pincushion.
 */
class PolyTransform(
    val order: Int,
    private val cx: Double,
    private val cy: Double,
    private val s: Double,
    private val ax: DoubleArray,
    private val ay: DoubleArray
) : StarTransform {

    fun map(x: Double, y: Double, out: DoubleArray) {
        val u = (x - cx) / s
        val v = (y - cy) / s
        val uu = u * u; val uv = u * v; val vv = v * v
        var rx = ax[0] + ax[1] * u + ax[2] * v + ax[3] * uu + ax[4] * uv + ax[5] * vv
        var ry = ay[0] + ay[1] * u + ay[2] * v + ay[3] * uu + ay[4] * uv + ay[5] * vv
        if (order >= 3) {
            rx += ax[6] * uu * u + ax[7] * uu * v + ax[8] * u * vv + ax[9] * vv * v
            ry += ay[6] * uu * u + ay[7] * uu * v + ay[8] * u * vv + ay[9] * vv * v
        }
        out[0] = rx; out[1] = ry
    }

    override fun mapX(x: Double, y: Double): Double { val o = DoubleArray(2); map(x, y, o); return o[0] }
    override fun mapY(x: Double, y: Double): Double { val o = DoubleArray(2); map(x, y, o); return o[1] }

    companion object {
        fun nTerms(order: Int) = (order + 1) * (order + 2) / 2

        private fun terms(order: Int, u: Double, v: Double, t: DoubleArray) {
            t[0] = 1.0; t[1] = u; t[2] = v; t[3] = u * u; t[4] = u * v; t[5] = v * v
            if (order >= 3) { t[6] = u * u * u; t[7] = u * u * v; t[8] = u * v * v; t[9] = v * v * v }
        }

        /** Kuadrat terkecil dari pasangan (bintang referensi -> bintang frame). */
        fun fit(pairs: List<Pair<Star, Star>>, order: Int, w: Int, h: Int): PolyTransform? {
            val n = nTerms(order)
            if (pairs.size < n + 4) return null
            val cx = w / 2.0
            val cy = h / 2.0
            val s = max(w, h) / 2.0
            val ata = Array(n) { DoubleArray(n) }
            val bx = DoubleArray(n)
            val by = DoubleArray(n)
            val t = DoubleArray(10)
            for ((r, q) in pairs) {
                terms(order, (r.x - cx) / s, (r.y - cy) / s, t)
                for (i in 0 until n) {
                    for (j in 0 until n) ata[i][j] += t[i] * t[j]
                    bx[i] += t[i] * q.x
                    by[i] += t[i] * q.y
                }
            }
            val ax = solve(ata, bx) ?: return null
            val ay = solve(ata, by) ?: return null
            return PolyTransform(order, cx, cy, s, ax, ay)
        }

        /** Eliminasi Gauss dengan pivot parsial. */
        private fun solve(a0: Array<DoubleArray>, b0: DoubleArray): DoubleArray? {
            val n = b0.size
            val a = Array(n) { a0[it].copyOf() }
            val b = b0.copyOf()
            for (c in 0 until n) {
                var piv = c
                for (r in c + 1 until n) if (abs(a[r][c]) > abs(a[piv][c])) piv = r
                if (abs(a[piv][c]) < 1e-12) return null
                if (piv != c) { val tr = a[c]; a[c] = a[piv]; a[piv] = tr; val tb = b[c]; b[c] = b[piv]; b[piv] = tb }
                for (r in c + 1 until n) {
                    val f = a[r][c] / a[c][c]
                    for (k in c until n) a[r][k] -= f * a[c][k]
                    b[r] -= f * b[c]
                }
            }
            val x = DoubleArray(n)
            for (r in n - 1 downTo 0) {
                var sum = b[r]
                for (k in r + 1 until n) sum -= a[r][k] * x[k]
                x[r] = sum / a[r][r]
            }
            return x
        }
    }
}

class RefineResult(val transform: StarTransform, val matched: Int, val rms: Double, val model: String)

object DistortionRefiner {
    /**
     * Mulai dari similarity (cocok untuk tengah frame), lalu perluas wilayah pencocokan
     * dari tengah ke tepi sambil menaikkan orde model. Bintang diam (cap waktu, latar depan)
     * otomatis tidak cocok karena tidak mengikuti gerak langit.
     */
    /** [maxOrder]: 1 = similarity saja (geser + putar), 2 = hingga kuadrat, 3 = hingga kubik (otomatis). */
    fun refine(ref: List<Star>, tgt: List<Star>, init: Similarity, w: Int, h: Int, tol: Double, maxOrder: Int = 3): RefineResult {
        val cx = w / 2.0
        val cy = h / 2.0
        val rMax = hypot(cx, cy)
        var t: StarTransform = init
        var model = "similarity"
        var best = Aligner.matches(ref, tgt, init, tol)
        for (frac in doubleArrayOf(0.45, 0.65, 0.8, 0.9, 1.0, 1.0)) {
            if (maxOrder < 2) break
            val sub = ref.filter { hypot(it.x - cx, it.y - cy) <= frac * rMax }
            var m = Aligner.matches(sub, tgt, t, tol * 1.5)
            val order = when {
                m.size >= 40 -> 3
                m.size >= 16 -> 2
                else -> 0
            }.coerceAtMost(maxOrder)
            if (order == 0) continue
            var p = PolyTransform.fit(m, order, w, h) ?: continue
            // buang pasangan dengan sisa besar lalu hitung ulang
            val res = residuals(m, p)
            val rms = sqrt(res.sumOf { it * it } / res.size)
            val keep = m.filterIndexed { i, _ -> res[i] <= max(3 * rms, 0.5) }
            if (keep.size >= PolyTransform.nTerms(order) + 4) {
                PolyTransform.fit(keep, order, w, h)?.let { p = it; m = keep }
            }
            t = p
            model = if (order == 3) "kubik" else "kuadrat"
            best = m
        }
        val finalM = Aligner.matches(ref, tgt, t, tol)
        val res = residuals(finalM, t)
        val rms = if (res.isEmpty()) 0.0 else sqrt(res.sumOf { it * it } / res.size)
        return RefineResult(t, max(finalM.size, best.size), rms, model)
    }

    private fun residuals(m: List<Pair<Star, Star>>, t: StarTransform): DoubleArray =
        DoubleArray(m.size) { i ->
            val (r, q) = m[i]
            hypot(t.mapX(r.x.toDouble(), r.y.toDouble()) - q.x, t.mapY(r.x.toDouble(), r.y.toDouble()) - q.y)
        }

    /**
     * Pilih faktor binning deteksi bintang (1–3) dengan mencoba menyelaraskan dua frame
     * (sebaiknya pasangan dengan pergeseran terbesar). Bintang tidak fokus/besar dan frame ber-noise
     * lebih mudah dicocokkan pada gambar yang diperkecil. Mengembalikan (faktor, bintang cocok).
     */
    fun chooseDetectionBin(a: Plane, b: Plane, area: Float, tol: Double): Pair<Int, Int> {
        var best = 1
        var bestN = -1
        for (f in 1..3) {
            val sa = StarDetector.detectBinned(a, f, 4000)
            val sb = StarDetector.detectBinned(b, f, 4000)
            val n = matchCount(sa, sb, a.w, a.h, area, tol * f)
            // faktor lebih besar hanya dipilih bila jelas lebih baik
            if (n > bestN * 1.15 + 2) { best = f; bestN = n }
        }
        return best to max(0, bestN)
    }

    private fun matchCount(sa: List<Star>, sb: List<Star>, w: Int, h: Int, area: Float, tol: Double): Int {
        val x0 = (1f - area) / 2f * w; val x1 = (1f + area) / 2f * w
        val y0 = (1f - area) / 2f * h; val y1 = (1f + area) / 2f * h
        val seedA = sa.filter { it.x in x0..x1 && it.y in y0..y1 }.take(80)
        val seedB = sb.filter { it.x in x0..x1 && it.y in y0..y1 }.take(80)
        val sim = Aligner.align(seedA, seedB, tol) ?: return 0
        return refine(spread(sa, w, h, 700), spread(sb, w, h, 700), sim.first, w, h, tol).matched
    }

    /** Pilih bintang merata di seluruh frame (grid), bukan hanya yang paling terang. */
    fun spread(stars: List<Star>, w: Int, h: Int, max: Int, gx: Int = 8, gy: Int = 6): List<Star> {
        val cells = Array(gx * gy) { ArrayList<Star>() }
        for (s in stars) {   // sudah urut dari paling terang
            val ix = (s.x / w * gx).toInt().coerceIn(0, gx - 1)
            val iy = (s.y / h * gy).toInt().coerceIn(0, gy - 1)
            cells[iy * gx + ix].add(s)
        }
        val out = ArrayList<Star>(max)
        var k = 0
        while (out.size < max) {
            var any = false
            for (c in cells) if (k < c.size) { out.add(c[k]); any = true; if (out.size >= max) break }
            if (!any) break
            k++
        }
        return out
    }
}
