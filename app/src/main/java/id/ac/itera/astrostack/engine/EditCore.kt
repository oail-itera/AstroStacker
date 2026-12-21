package id.ac.itera.astrostack.engine

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** Gambar RGB float kecil untuk pratinjau dan perhitungan otomatis. */
class Rgb(val w: Int, val h: Int, val r: FloatArray, val g: FloatArray, val b: FloatArray)

data class EditParams(
    /** Kurangi latar tiap kanal agar langit netral (abu-abu). */
    val neutralize: Boolean = true,
    /** White balance: pengali kanal merah dan biru (hijau = 1). */
    val gainR: Float = 1f,
    val gainB: Float = 1f,
    /** SCNR average neutral: 0 = mati, 1 = penuh. */
    val scnr: Float = 0f,
    /** Stretch: titik hitam, midtone (MTF, 0.5 = tanpa stretch), titik putih. */
    val black: Float = 0f,
    val mid: Float = 0.5f,
    val white: Float = 1f,
    val saturation: Float = 1f,
    /** Background extraction: hapus gradien latar (polusi cahaya, vignetting, airglow). */
    val bgExtract: Boolean = false,
    val bgDegree: Int = 2,
    val bgTolerance: Float = 1f,
    /** 0 = polinomial, 1 = RBF (thin-plate spline, seperti Siril). */
    val bgMethod: Int = 0,
    /** Smoothing RBF 0..1 (0 = mengikuti sampel persis, 1 = sangat halus). */
    val bgSmoothing: Float = 0.5f,
    /** Jumlah sampel per baris grid. */
    val bgGrid: Int = 24,
    val showSamples: Boolean = false
)

/** Koordinat ternormalisasi -1..1 (sama untuk pratinjau maupun resolusi penuh). */
fun normCoord(i: Int, n: Int): Double = (i + 0.5) / n * 2.0 - 1.0

/**
 * Urutan proses per piksel:
 * background extraction → netralisasi latar → white balance → SCNR → stretch (linked) → saturasi.
 * Panggil [beginRow] di awal tiap baris, lalu [linear]/[apply] dengan koordinat u baris itu.
 */
class Pipeline(private val p: EditParams, private val bg: FloatArray, private val model: BgModel? = null) {
    private val ped = (bg[0] + bg[1] + bg[2]) / 3f
    private val inv = 1f / max(1e-6f, p.white - p.black)
    private val useBg = p.bgExtract && model != null
    private val rc = Array(3) { FloatArray(model?.gw ?: 1) }

    fun beginRow(v: Double) {
        val m = model ?: return
        if (useBg) for (c in 0 until 3) m.rowValues(c, v, rc[c])
    }

    /** Tahap linear (sebelum stretch). */
    fun linear(r0: Float, g0: Float, b0: Float, u: Double, out: FloatArray) {
        var r = r0
        var g = g0
        var b = b0
        if (useBg) {
            val m = model!!
            r = r - m.evalRow(rc[0], u) + bg[0]
            g = g - m.evalRow(rc[1], u) + bg[1]
            b = b - m.evalRow(rc[2], u) + bg[2]
        }
        var rr: Float
        var gg: Float
        var bb: Float
        if (p.neutralize) {
            rr = (r - bg[0]) * p.gainR + ped
            gg = (g - bg[1]) + ped
            bb = (b - bg[2]) * p.gainB + ped
        } else {
            rr = r * p.gainR; gg = g; bb = b * p.gainB
        }
        if (p.scnr > 0f) {
            val m = (rr + bb) * 0.5f
            if (gg > m) gg += (m - gg) * p.scnr
        }
        out[0] = rr; out[1] = gg; out[2] = bb
    }

    /** Hasil akhir 0..1. */
    fun apply(r: Float, g: Float, b: Float, u: Double, out: FloatArray) {
        linear(r, g, b, u, out)
        var rr = st(out[0])
        var gg = st(out[1])
        var bb = st(out[2])
        if (p.saturation != 1f) {
            val l = (rr + gg + bb) / 3f
            rr = l + (rr - l) * p.saturation
            gg = l + (gg - l) * p.saturation
            bb = l + (bb - l) * p.saturation
        }
        out[0] = rr.coerceIn(0f, 1f)
        out[1] = gg.coerceIn(0f, 1f)
        out[2] = bb.coerceIn(0f, 1f)
    }

    private fun st(x: Float): Float = mtf(p.mid, ((x - p.black) * inv).coerceIn(0f, 1f))

    companion object {
        fun mtf(m: Float, x: Float): Float = when {
            x <= 0f -> 0f
            x >= 1f -> 1f
            else -> ((m - 1f) * x) / ((2f * m - 1f) * x - m)
        }
    }
}

object PreviewBuilder {
    /** Baca seluruh gambar sambil diperkecil (binning) agar sisi terpanjang ≤ maxSide. */
    fun build(src: ImageSource, maxSide: Int): Rgb {
        val f = max(1, ceil(max(src.w, src.h) / maxSide.toDouble()).toInt())
        val pw = src.w / f
        val ph = src.h / f
        val r = FloatArray(pw * ph); val g = FloatArray(pw * ph); val b = FloatArray(pw * ph)
        val inv = 1f / (f * f)
        src.readRows { y, rr, gg, bb ->
            val py = y / f
            if (py < ph) {
                val o = py * pw
                for (px in 0 until pw) {
                    var sr = 0f; var sg = 0f; var sb = 0f
                    val x0 = px * f
                    for (k in 0 until f) { sr += rr[x0 + k]; sg += gg[x0 + k]; sb += bb[x0 + k] }
                    r[o + px] += sr * inv; g[o + px] += sg * inv; b[o + px] += sb * inv
                }
            }
        }
        return Rgb(pw, ph, r, g, b)
    }
}

object AutoEdit {
    /** Latar per kanal (median robust). */
    fun background(s: Rgb): FloatArray = floatArrayOf(
        StarDetector.robustStats(s.r).first,
        StarDetector.robustStats(s.g).first,
        StarDetector.robustStats(s.b).first
    )

    /**
     * Kalibrasi warna berbasis bintang: rata-rata (median) warna bintang tak-jenuh dianggap putih.
     * Mengembalikan (gainR, gainB, jumlahBintang) atau null bila bintang terlalu sedikit.
     */
    fun starWhiteBalance(s: Rgb, bg: FloatArray): Triple<Float, Float, Int>? {
        val n = s.w * s.h
        val lum = FloatArray(n) { (s.r[it] - bg[0] + s.g[it] - bg[1] + s.b[it] - bg[2]) / 3f }
        val stars = StarDetector.detect(Plane(s.w, s.h, lum), maxStars = 300, area = 0.95f)
        var peak = 0f
        for (i in 0 until n) { peak = max(peak, max(s.r[i], max(s.g[i], s.b[i]))) }
        val satLevel = 0.95f * peak
        val rg = ArrayList<Float>()
        val bgRatio = ArrayList<Float>()
        for (st in stars) {
            val cx = st.x.roundToInt()
            val cy = st.y.roundToInt()
            if (cx < 3 || cy < 3 || cx >= s.w - 3 || cy >= s.h - 3) continue
            if (cx < 6 || cy < 6 || cx >= s.w - 6 || cy >= s.h - 6) continue
            // latar lokal dari cincin radius 4–5 px (tahan terhadap gradien)
            val ringR = ArrayList<Float>(72); val ringG = ArrayList<Float>(72); val ringB = ArrayList<Float>(72)
            for (dy in -5..5) for (dx in -5..5) {
                if (maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) < 4) continue
                val i = (cy + dy) * s.w + cx + dx
                ringR.add(s.r[i]); ringG.add(s.g[i]); ringB.add(s.b[i])
            }
            val lr = median(ringR); val lg = median(ringG); val lb = median(ringB)
            var sr = 0f; var sg = 0f; var sb = 0f
            var saturated = false
            for (dy in -2..2) for (dx in -2..2) {
                val i = (cy + dy) * s.w + cx + dx
                if (s.r[i] >= satLevel || s.g[i] >= satLevel || s.b[i] >= satLevel) saturated = true
                sr += s.r[i] - lr; sg += s.g[i] - lg; sb += s.b[i] - lb
            }
            if (saturated || sr <= 0f || sg <= 0f || sb <= 0f) continue
            rg.add(sr / sg)
            bgRatio.add(sb / sg)
        }
        if (rg.size < 8) return null
        val gr = (1f / median(rg)).coerceIn(0.25f, 4f)
        val gb = (1f / median(bgRatio)).coerceIn(0.25f, 4f)
        return Triple(gr, gb, rg.size)
    }

    /** Auto-stretch linked (ala STF): latar ke ~25% kecerahan. */
    fun stretch(s: Rgb, p: EditParams, bg: FloatArray, model: BgModel? = null, targetBg: Float = 0.25f): EditParams {
        val pipe = Pipeline(p.copy(black = 0f, mid = 0.5f, white = 1f, saturation = 1f), bg, model)
        val step = max(1, kotlin.math.sqrt(s.w * s.h / 200_000.0).toInt())
        val vals = FloatArray((s.w / step + 1) * (s.h / step + 1))
        val o = FloatArray(3)
        var k = 0
        var y = 0
        while (y < s.h) {
            pipe.beginRow(normCoord(y, s.h))
            var x = 0
            while (x < s.w) {
                val i = y * s.w + x
                pipe.linear(s.r[i], s.g[i], s.b[i], normCoord(x, s.w), o)
                vals[k++] = (o[0] + o[1] + o[2]) / 3f
                x += step
            }
            y += step
        }
        val (med, sigma) = StarDetector.robustStats(vals.copyOf(k))
        val c0 = max(0f, med - 2.8f * sigma)
        val x = ((med - c0) / max(1e-6f, 1f - c0)).coerceIn(1e-6f, 1f)
        val m = Pipeline.mtf(targetBg, x).coerceIn(1e-4f, 0.5f)
        return p.copy(black = c0, mid = m, white = 1f)
    }

    private fun median(a: List<Float>): Float {
        val s = a.sorted()
        return s[s.size / 2]
    }
}


class BgSample(val u: Float, val v: Float, val kept: Boolean, val forced: Boolean = false)

/**
 * Model latar per kanal, disimpan sebagai grid halus (gw × gh) di koordinat -1..1 lalu
 * diinterpolasi bilinear. Cepat untuk resolusi penuh, baik untuk polinomial maupun RBF.
 */
class BgModel(
    val gw: Int,
    val gh: Int,
    private val grid: Array<FloatArray>,
    val samples: List<BgSample>,
    val description: String
) {
    val kept: Int get() = samples.count { it.kept }

    /** Nilai satu baris grid (interpolasi vertikal) untuk v tertentu. */
    fun rowValues(c: Int, v: Double, out: FloatArray) {
        val gy = ((v + 1.0) / 2.0 * (gh - 1)).coerceIn(0.0, (gh - 1).toDouble())
        val y0 = minOf(gy.toInt(), gh - 2)
        val fy = (gy - y0).toFloat()
        val g = grid[c]
        val o0 = y0 * gw
        val o1 = o0 + gw
        for (i in 0 until gw) out[i] = g[o0 + i] + (g[o1 + i] - g[o0 + i]) * fy
    }

    fun evalRow(row: FloatArray, u: Double): Float {
        val gx = ((u + 1.0) / 2.0 * (gw - 1)).coerceIn(0.0, (gw - 1).toDouble())
        val x0 = minOf(gx.toInt(), gw - 2)
        val fx = (gx - x0).toFloat()
        return row[x0] + (row[x0 + 1] - row[x0]) * fx
    }

    fun eval(c: Int, u: Double, v: Double): Float {
        val row = FloatArray(gw)
        rowValues(c, v, row)
        return evalRow(row, u)
    }

    companion object {
        fun fromFunction(aspect: Double, samples: List<BgSample>, desc: String, f: (Int, Double, Double) -> Double): BgModel {
            val gw = 129
            val gh = maxOf(17, (128 * aspect).toInt() + 1)
            val grid = Array(3) { c ->
                FloatArray(gw * gh) { i ->
                    val u = (i % gw) / (gw - 1.0) * 2.0 - 1.0
                    val v = (i / gw) / (gh - 1.0) * 2.0 - 1.0
                    f(c, u, v).toFloat()
                }
            }
            return BgModel(gw, gh, grid, samples, desc)
        }
    }
}

/**
 * Background extraction ala Siril: sampel median dalam grid kotak, kotak yang lebih terang dari
 * model (bintang padat, Bima Sakti, nebula) ditolak berulang kali sesuai toleransi, lalu model
 * dicocokkan per kanal: polinomial (derajat 1–4) atau RBF thin-plate spline dengan smoothing.
 */
object BackgroundExtractor {
    var RBF_FLOOR = 0.06
    /** [overrides]: indeks sampel -> dipaksa dipakai (true) / ditolak (false), dari ketukan pengguna. */
    fun fit(
        s: Rgb, p: EditParams, overrides: Map<Int, Boolean> = emptyMap(),
        /** Bila diisi: hanya kotak yang pusatnya (u, v ∈ -1..1) diizinkan yang dijadikan sampel, mis. area langit. */
        allow: ((Double, Double) -> Boolean)? = null
    ): BgModel? {
        val gx = p.bgGrid.coerceIn(8, 64)
        val gy = max(4, (gx * s.h / s.w.toFloat()).roundToInt())
        val bw = s.w / gx
        val bh = s.h / gy
        if (bw < 4 || bh < 4) return null
        val us = ArrayList<Double>(); val vs = ArrayList<Double>()
        val med = Array(3) { ArrayList<Double>() }
        val lum = ArrayList<Double>()
        val gi = ArrayList<Int>(); val gj = ArrayList<Int>()
        val step = max(1, minOf(bw, bh) / 16)
        val br = ArrayList<Float>(); val bgv = ArrayList<Float>(); val bb = ArrayList<Float>()
        for (iy in 0 until gy) for (ix in 0 until gx) {
            br.clear(); bgv.clear(); bb.clear()
            var zeros = 0
            var y = iy * bh
            while (y < (iy + 1) * bh) {
                var x = ix * bw
                while (x < (ix + 1) * bw) {
                    val i = y * s.w + x
                    if (s.r[i] <= 0f && s.g[i] <= 0f && s.b[i] <= 0f) zeros++
                    br.add(s.r[i]); bgv.add(s.g[i]); bb.add(s.b[i])
                    x += step
                }
                y += step
            }
            if (br.isEmpty() || zeros > br.size / 10) continue      // tepi tanpa data (hasil alignment)
            if (allow != null && !allow(normCoord(ix * bw + bw / 2, s.w), normCoord(iy * bh + bh / 2, s.h))) continue
            val mr = medianF(br); val mg = medianF(bgv); val mb = medianF(bb)
            us.add(normCoord(ix * bw + bw / 2, s.w)); vs.add(normCoord(iy * bh + bh / 2, s.h))
            med[0].add(mr.toDouble()); med[1].add(mg.toDouble()); med[2].add(mb.toDouble())
            lum.add((mr + mg + mb) / 3.0)
            gi.add(ix); gj.add(iy)
        }
        val n = us.size
        val rbf = p.bgMethod == 1
        val deg = if (rbf) 2 else p.bgDegree.coerceIn(1, 4)
        val nt = (deg + 1) * (deg + 2) / 2
        if (n < nt + 5) return null
        val keep = BooleanArray(n) { true }
        val tol = p.bgTolerance.coerceIn(0.3f, 5f)

        // Sebaran nilai sampel (untuk RBF): toleransi relatif terhadap variasi latar, seperti Siril
        val lumSorted = lum.sorted()
        val lumMed = lumSorted[n / 2]
        val spread = 1.4826 * lum.map { kotlin.math.abs(it - lumMed) }.sorted()[n / 2]

        fun reject(res: DoubleArray, fixedSigma: Double? = null, floor: Double = 1e-9): Boolean {
            val kr = res.filterIndexed { i, _ -> keep[i] }.sorted()
            val mres = kr[kr.size / 2]
            val sig = max(floor, fixedSigma ?: (1.4826 * kr.map { kotlin.math.abs(it - mres) }.sorted()[kr.size / 2]))
            var cnt = 0
            for (i in 0 until n) {
                val z = (res[i] - mres) / sig
                keep[i] = overrides[i] ?: (z <= tol && z >= -3.0)
                if (keep[i]) cnt++
            }
            return cnt >= nt + 5
        }

        val aspect = s.h / s.w.toDouble()
        if (rbf) {
            // Penolakan bertahap: RBF dimulai sangat halus lalu dilonggarkan; semua sampel dinilai ulang
            // tiap tahap (boleh diterima kembali), sehingga model tumbuh mengikuti gradien halus
            // (kubah cahaya kota, airglow) sementara struktur menonjol (Bima Sakti) tetap ditolak.
            val target = smoothingToLambda(p.bgSmoothing)
            val stages = doubleArrayOf(10.0, 1.0, 0.1, 0.01).filter { it > target } + target
            for (lam in stages) repeat(2) {
                val t = Tps.fit(us, vs, lum, keep, lam) ?: return null
                if (!reject(DoubleArray(n) { lum[it] - t.eval(us[it], vs[it]) }, null, RBF_FLOOR * spread)) return null
            }
        } else {
            // Penolakan global dengan polinomial (robust)
            repeat(5) {
                val c = fitPoly(us, vs, lum, keep, deg) ?: return null
                if (!reject(DoubleArray(n) { lum[it] - evalTerms(c, deg, us[it], vs[it]) })) return null
            }
        }
        if (!rbf) {
            val coef = Array(3) { c -> fitPoly(us, vs, med[c], keep, deg) ?: return null }
            val samples = List(n) { BgSample(us[it].toFloat(), vs[it].toFloat(), keep[it], overrides.containsKey(it)) }
            return BgModel.fromFunction(aspect, samples, "polinomial derajat $deg") { c, u, v -> evalTerms(coef[c], deg, u, v) }
        }

        // RBF thin-plate spline per kanal
        val lambda = smoothingToLambda(p.bgSmoothing)
        val tps = Array(3) { c -> Tps.fit(us, vs, med[c], keep, lambda) ?: return null }
        val samples = List(n) { BgSample(us[it].toFloat(), vs[it].toFloat(), keep[it], overrides.containsKey(it)) }
        return BgModel.fromFunction(aspect, samples, "RBF, smoothing %.2f".format(p.bgSmoothing)) { c, u, v -> tps[c].eval(u, v) }
    }

    /** 0 → hampir interpolasi persis, 1 → sangat halus (mendekati bidang datar). */
    fun smoothingToLambda(s: Float): Double = Math.pow(10.0, -4.0 + 5.0 * s.coerceIn(0f, 1f))

    private fun evalTerms(c: DoubleArray, deg: Int, u: Double, v: Double): Double {
        var r = 0.0
        var k = 0
        for (d in 0..deg) for (j in 0..d) {
            r += c[k++] * Math.pow(u, (d - j).toDouble()) * Math.pow(v, j.toDouble())
        }
        return r
    }

    private fun fitPoly(us: List<Double>, vs: List<Double>, vals: List<Double>, keep: BooleanArray, deg: Int): DoubleArray? {
        val nt = (deg + 1) * (deg + 2) / 2
        val ata = Array(nt) { DoubleArray(nt) }
        val atb = DoubleArray(nt)
        val t = DoubleArray(nt)
        for (i in us.indices) {
            if (!keep[i]) continue
            var k = 0
            for (d in 0..deg) for (j in 0..d) t[k++] = Math.pow(us[i], (d - j).toDouble()) * Math.pow(vs[i], j.toDouble())
            for (a in 0 until nt) {
                for (b in 0 until nt) ata[a][b] += t[a] * t[b]
                atb[a] += t[a] * vals[i]
            }
        }
        return LinAlg.solve(ata, atb)
    }

    private fun medianF(a: ArrayList<Float>): Float {
        a.sort()
        return a[a.size / 2]
    }
}

/** Thin-plate spline 2D dengan regularisasi (smoothing) + bagian linear 1, u, v. */
class Tps private constructor(
    private val cu: DoubleArray,
    private val cv: DoubleArray,
    private val w: DoubleArray,
    private val a: DoubleArray
) {
    fun eval(u: Double, v: Double): Double {
        var r = a[0] + a[1] * u + a[2] * v
        for (i in cu.indices) r += w[i] * phi(u - cu[i], v - cv[i])
        return r
    }

    companion object {
        private fun phi(du: Double, dv: Double): Double {
            val r2 = du * du + dv * dv
            return if (r2 < 1e-20) 0.0 else 0.5 * r2 * Math.log(r2)   // r² ln r
        }

        fun fit(us: List<Double>, vs: List<Double>, vals: List<Double>, keep: BooleanArray, lambda: Double): Tps? {
            val idx = us.indices.filter { keep[it] }
            val n = idx.size
            if (n < 6) return null
            val m = n + 3
            val a = Array(m) { DoubleArray(m) }
            val b = DoubleArray(m)
            for (ii in 0 until n) {
                val i = idx[ii]
                for (jj in 0 until n) {
                    val j = idx[jj]
                    a[ii][jj] = phi(us[i] - us[j], vs[i] - vs[j])
                }
                a[ii][ii] += lambda
                a[ii][n] = 1.0; a[ii][n + 1] = us[i]; a[ii][n + 2] = vs[i]
                a[n][ii] = 1.0; a[n + 1][ii] = us[i]; a[n + 2][ii] = vs[i]
                b[ii] = vals[i]
            }
            val x = LinAlg.solve(a, b) ?: return null
            return Tps(
                DoubleArray(n) { us[idx[it]] }, DoubleArray(n) { vs[idx[it]] },
                x.copyOf(n), doubleArrayOf(x[n], x[n + 1], x[n + 2])
            )
        }
    }
}

object LinAlg {
    /** Eliminasi Gauss dengan pivot parsial; null bila matriks singular. */
    fun solve(a0: Array<DoubleArray>, b0: DoubleArray): DoubleArray? {
        val n = b0.size
        val a = Array(n) { a0[it].copyOf() }
        val b = b0.copyOf()
        for (c in 0 until n) {
            var piv = c
            for (r in c + 1 until n) if (kotlin.math.abs(a[r][c]) > kotlin.math.abs(a[piv][c])) piv = r
            if (kotlin.math.abs(a[piv][c]) < 1e-14) return null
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
