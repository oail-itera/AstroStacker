package id.ac.itera.astrostack.engine

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/** Transformasi similarity (geser + rotasi + skala) dari koordinat referensi ke koordinat frame. */
/** Pemetaan koordinat referensi -> koordinat frame. */
interface StarTransform {
    fun mapX(x: Double, y: Double): Double
    fun mapY(x: Double, y: Double): Double
}

class Similarity(val a: Double, val b: Double, val tx: Double, val ty: Double) : StarTransform {
    override fun mapX(x: Double, y: Double) = a * x - b * y + tx
    override fun mapY(x: Double, y: Double) = b * x + a * y + ty
    val scale: Double get() = hypot(a, b)
    val rotationDeg: Double get() = Math.toDegrees(atan2(b, a))

    companion object {
        val IDENTITY = Similarity(1.0, 0.0, 0.0, 0.0)
    }
}

/** Registrasi bintang dengan pencocokan segitiga (tahan geser dan rotasi medan). */
object Aligner {
    private class Tri(val v0: Int, val v1: Int, val v2: Int, val r1: Double, val r2: Double, val longest: Double)
    private class Cand(val r: Tri, val t: Tri, val d: Double)

    fun align(ref: List<Star>, tgt: List<Star>, tol: Double): Pair<Similarity, Int>? {
        if (ref.size < 4 || tgt.size < 4) return null
        val rt = triangles(ref, 20)
        val tt = triangles(tgt, 20)
        if (rt.isEmpty() || tt.isEmpty()) return null

        val cands = ArrayList<Cand>()
        for (t in tt) {
            var best: Tri? = null
            var bd = Double.MAX_VALUE
            for (r in rt) {
                val d1 = t.r1 - r.r1
                val d2 = t.r2 - r.r2
                val d = d1 * d1 + d2 * d2
                if (d < bd) { bd = d; best = r }
            }
            if (best != null && bd < 1e-4) {
                val sc = t.longest / best.longest
                if (sc in 0.9..1.1) cands.add(Cand(best, t, bd))
            }
        }
        if (cands.isEmpty()) return null
        cands.sortBy { it.d }

        var bestT: Similarity? = null
        var bestN = 0
        for (cd in cands.take(300)) {
            val pairs = listOf(
                ref[cd.r.v0] to tgt[cd.t.v0],
                ref[cd.r.v1] to tgt[cd.t.v1],
                ref[cd.r.v2] to tgt[cd.t.v2]
            )
            val t = fit(pairs) ?: continue
            if (abs(t.scale - 1.0) > 0.05) continue
            val n = matches(ref, tgt, t, tol).size
            if (n > bestN) { bestN = n; bestT = t }
        }
        var t = bestT ?: return null
        repeat(3) {
            val m = matches(ref, tgt, t, tol)
            if (m.size >= 3) fit(m)?.let { t = it }
        }
        val n = matches(ref, tgt, t, tol).size
        return if (n >= 6) t to n else null
    }

    private fun dist(a: Star, b: Star): Double = hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble())

    private fun triangles(s: List<Star>, n: Int): List<Tri> {
        val m = min(n, s.size)
        val out = ArrayList<Tri>()
        for (i in 0 until m) for (j in i + 1 until m) for (k in j + 1 until m) {
            // sisi di depan tiap titik: i <- jk, j <- ik, k <- ij
            val sides = arrayOf(dist(s[j], s[k]) to i, dist(s[i], s[k]) to j, dist(s[i], s[j]) to k)
            sides.sortBy { it.first }
            val s1 = sides[0].first
            val s2 = sides[1].first
            val s3 = sides[2].first
            if (s3 < 15.0) continue
            // segitiga hampir sama kaki membuat urutan titik ambigu
            if ((s2 - s1) / s3 < 0.02 || (s3 - s2) / s3 < 0.02) continue
            out.add(Tri(sides[0].second, sides[1].second, sides[2].second, s1 / s3, s2 / s3, s3))
        }
        return out
    }

    internal fun matches(ref: List<Star>, tgt: List<Star>, t: StarTransform, tol: Double): List<Pair<Star, Star>> {
        val out = ArrayList<Pair<Star, Star>>()
        val used = BooleanArray(tgt.size)
        val tol2 = tol * tol
        for (r in ref) {
            val x = t.mapX(r.x.toDouble(), r.y.toDouble())
            val y = t.mapY(r.x.toDouble(), r.y.toDouble())
            var bi = -1
            var bd = tol2
            for (j in tgt.indices) {
                if (used[j]) continue
                val dx = tgt[j].x - x
                val dy = tgt[j].y - y
                val d = dx * dx + dy * dy
                if (d < bd) { bd = d; bi = j }
            }
            if (bi >= 0) { used[bi] = true; out.add(r to tgt[bi]) }
        }
        return out
    }

    /** Kuadrat terkecil similarity: q = R*s*p + t. */
    private fun fit(p: List<Pair<Star, Star>>): Similarity? {
        if (p.size < 2) return null
        var mpx = 0.0; var mpy = 0.0; var mqx = 0.0; var mqy = 0.0
        for ((a, b) in p) { mpx += a.x; mpy += a.y; mqx += b.x; mqy += b.y }
        val n = p.size.toDouble()
        mpx /= n; mpy /= n; mqx /= n; mqy /= n
        var sxx = 0.0; var sa = 0.0; var sb = 0.0
        for ((a, b) in p) {
            val px = a.x - mpx; val py = a.y - mpy
            val qx = b.x - mqx; val qy = b.y - mqy
            sxx += px * px + py * py
            sa += px * qx + py * qy
            sb += px * qy - py * qx
        }
        if (sxx < 1e-9) return null
        val a = sa / sxx
        val b = sb / sxx
        return Similarity(a, b, mqx - (a * mpx - b * mpy), mqy - (b * mpx + a * mpy))
    }
}

object Warp {
    /** out(x,y) = src(T(x,y)) dengan interpolasi bilinear; di luar bidang = NaN (tidak ikut di-stack). */
    fun apply(src: FloatArray, w: Int, h: Int, t: StarTransform, out: FloatArray) {
        if (t !is Similarity) { applyGeneric(src, w, h, t, out); return }
        val a = t.a
        val b = t.b
        val maxX = (w - 1).toDouble()
        val maxY = (h - 1).toDouble()
        for (y in 0 until h) {
            val bx = -b * y + t.tx
            val by = a * y + t.ty
            var o = y * w
            for (x in 0 until w) {
                val sx = a * x + bx
                val sy = b * x + by
                if (sx < 0.0 || sy < 0.0 || sx > maxX || sy > maxY) {
                    out[o] = Float.NaN
                } else {
                    val x0 = sx.toInt()
                    val y0 = sy.toInt()
                    val x1 = if (x0 < w - 1) x0 + 1 else x0
                    val y1 = if (y0 < h - 1) y0 + 1 else y0
                    val fx = (sx - x0).toFloat()
                    val fy = (sy - y0).toFloat()
                    val r0 = y0 * w
                    val r1 = y1 * w
                    val top = src[r0 + x0] + (src[r0 + x1] - src[r0 + x0]) * fx
                    val bot = src[r1 + x0] + (src[r1 + x1] - src[r1 + x0]) * fx
                    out[o] = top + (bot - top) * fy
                }
                o++
            }
        }
    }

    /** Warp untuk model distorsi (polinomial): dihitung per piksel. */
    private fun applyGeneric(src: FloatArray, w: Int, h: Int, t: StarTransform, out: FloatArray) {
        val maxX = (w - 1).toDouble()
        val maxY = (h - 1).toDouble()
        val xy = DoubleArray(2)
        for (y in 0 until h) {
            var o = y * w
            for (x in 0 until w) {
                if (t is PolyTransform) t.map(x.toDouble(), y.toDouble(), xy)
                else { xy[0] = t.mapX(x.toDouble(), y.toDouble()); xy[1] = t.mapY(x.toDouble(), y.toDouble()) }
                val sx = xy[0]
                val sy = xy[1]
                if (sx < 0.0 || sy < 0.0 || sx > maxX || sy > maxY) {
                    out[o] = Float.NaN
                } else {
                    val x0 = sx.toInt()
                    val y0 = sy.toInt()
                    val x1 = if (x0 < w - 1) x0 + 1 else x0
                    val y1 = if (y0 < h - 1) y0 + 1 else y0
                    val fx = (sx - x0).toFloat()
                    val fy = (sy - y0).toFloat()
                    val r0 = y0 * w
                    val r1 = y1 * w
                    val top = src[r0 + x0] + (src[r0 + x1] - src[r0 + x0]) * fx
                    val bot = src[r1 + x0] + (src[r1 + x1] - src[r1 + x0]) * fx
                    out[o] = top + (bot - top) * fy
                }
                o++
            }
        }
    }
}
