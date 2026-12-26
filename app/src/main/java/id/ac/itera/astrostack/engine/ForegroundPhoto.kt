package id.ac.itera.astrostack.engine

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Mengganti latar depan dengan foto lain dari posisi tripod yang sama (senja, siang, atau eksposur panjang).
 * Foto disamakan orientasi dan ukurannya dengan stack langit, lalu digeser otomatis dengan mencocokkan
 * tepi foto terhadap tepi masker langit malam.
 */
object ForegroundPhoto {
    class Fit(val rotation: Int, val dx: Float, val dy: Float, val score: Float, val shifted: Boolean)

    /** Putar searah jarum jam 0/90/180/270 derajat. */
    fun rotate(p: Plane, deg: Int): Plane {
        if (deg == 0) return p
        val w = if (deg == 180) p.w else p.h
        val h = if (deg == 180) p.h else p.w
        val o = FloatArray(w * h)
        for (y in 0 until p.h) for (x in 0 until p.w) {
            val i = when (deg) {
                90 -> x * w + (p.h - 1 - y)
                180 -> (p.h - 1 - y) * w + (p.w - 1 - x)
                else -> (p.w - 1 - x) * w + y
            }
            o[i] = p.data[y * p.w + x]
        }
        return Plane(w, h, o)
    }

    /** Orientasi yang mungkin: rasio sisi foto harus sama dengan stack (toleransi 3%). */
    fun rotations(pw: Int, ph: Int, w: Int, h: Int): List<Int> {
        val a = w / h.toFloat()
        fun same(b: Float) = abs(b / a - 1f) < 0.03f
        return buildList {
            if (same(pw / ph.toFloat())) add(0)
            if (same(ph / pw.toFloat())) { add(90); add(270) }
        }
    }

    /**
     * Cari pergeseran foto terhadap stack. [mask] = masker langit (1 = langit) ukuran w×h.
     * Pergeseran dinyatakan sebagai pecahan lebar/tinggi gambar: posisi di foto = posisi di stack + (dx, dy).
     */
    fun align(photo: Plane, mask: FloatArray, w: Int, h: Int): Fit {
        val f = max(1, (max(w, h) + 511) / 512)
        val tw = w / f
        val th = h / f
        val ref = edges(resample(Plane(w, h, mask), tw, th), log = false)
        var best = Fit(0, 0f, 0f, -1f, false)
        val pc = PhaseCorrelator(tw, th)
        pc.setReference(ref)
        for (rot in rotations(photo.w, photo.h, w, h)) {
            val e = edges(resample(rotate(photo, rot), tw, th), log = true)
            val s = pc.shift(e)
            val zero = correlation(ref, e, tw, th, 0.0, 0.0)
            val okShift = hypot(s[0], s[1]) < 0.12 * tw
            val moved = if (okShift) correlation(ref, e, tw, th, s[0], s[1]) else -1f
            val fit = if (moved > zero * 1.1f + 0.01f) Fit(rot, (s[0] / tw).toFloat(), (s[1] / th).toFloat(), moved, true)
                      else Fit(rot, 0f, 0f, zero, false)
            if (fit.score > best.score) best = fit
        }
        return best
    }

    /** Tulis foto yang sudah diputar, digeser, dan disamakan ukurannya sebagai TIFF 16-bit linear. */
    fun write(ch: Array<Plane>, fit: Fit, w: Int, h: Int, gains: FloatArray, out: File) {
        val p = Array(3) { rotate(ch[it], fit.rotation) }
        val pw = p[0].w
        val ph = p[0].h
        val row = Array(3) { FloatArray(w) }
        // foto yang lebih besar diperkecil dengan rata-rata agar noise turun dan tidak bergerigi
        val ss = max(1, pw / w)
        BufferedOutputStream(FileOutputStream(out), 1 shl 20).use { os ->
            val tw = Tiff16Writer(os, w, h)
            for (y in 0 until h) {
                for (x in 0 until w) for (c in 0 until 3) {
                    var s = 0f
                    for (j in 0 until ss) for (i in 0 until ss) {
                        val u = (x + (i + 0.5f) / ss) / w + fit.dx
                        val v = (y + (j + 0.5f) / ss) / h + fit.dy
                        s += MaskTools.sample(p[c].data, pw, ph, u, v)
                    }
                    row[c][x] = s / (ss * ss) * gains[c]
                }
                tw.writeRow(row[0], row[1], row[2], 65535f)
            }
        }
    }

    /** Pengali awal agar latar depan foto terlihat wajar: median daratnya ± [target] × median langit. */
    fun autoGain(sky: Rgb, fg: Rgb, mask: FloatArray, target: Float = 0.6f): Float {
        val a = ArrayList<Float>()
        val b = ArrayList<Float>()
        for (i in mask.indices step 7) {
            if (mask[i] > 0.95f) a.add((sky.r[i] + sky.g[i] + sky.b[i]) / 3f)
            else if (mask[i] < 0.05f) b.add((fg.r[i] + fg.g[i] + fg.b[i]) / 3f)
        }
        if (a.size < 20 || b.size < 20) return 1f
        a.sort(); b.sort()
        return (target * a[a.size / 2] / max(1e-6f, b[b.size / 2])).coerceIn(1f / 256f, 16f)
    }

    private fun resample(p: Plane, w: Int, h: Int): Plane {
        val f = max(1, min(p.w / w, p.h / h))
        val s = StarDetector.bin(p, f)
        return Plane(w, h, FloatArray(w * h) {
            MaskTools.sample(s.data, s.w, s.h, (it % w + 0.5f) / w, (it / w + 0.5f) / h)
        })
    }

    /** Kuat tepi; [log] = pakai skala logaritmik supaya tepi di area gelap ikut terlihat. Nilai dibatasi agar merata. */
    private fun edges(p: Plane, log: Boolean): FloatArray {
        val v = MaskTools.boxBlur(p.data, p.w, p.h, 1)
        if (log) {
            val eps = 0.05f * max(1e-6f, StarDetector.robustStats(v).first) + 1e-6f
            for (i in v.indices) v[i] = kotlin.math.ln(max(0f, v[i]) + eps)
        }
        val e = FloatArray(v.size)
        for (y in 1 until p.h - 1) for (x in 1 until p.w - 1) {
            val i = y * p.w + x
            val gx = v[i + 1] - v[i - 1]
            val gy = v[i + p.w] - v[i - p.w]
            e[i] = sqrt(gx * gx + gy * gy)
        }
        val sorted = e.copyOf().also { it.sort() }
        val cap = max(1e-6f, sorted[(sorted.size * 0.97f).toInt()])
        for (i in e.indices) e[i] = min(1f, e[i] / cap)
        return e
    }

    /** Korelasi ternormalisasi ref(x) dengan e(x + s). */
    private fun correlation(ref: FloatArray, e: FloatArray, w: Int, h: Int, sx: Double, sy: Double): Float {
        var n = 0
        var ma = 0.0; var mb = 0.0; var aa = 0.0; var bb = 0.0; var ab = 0.0
        for (y in 0 until h) for (x in 0 until w) {
            val b = LuckyStacker.bilinear(e, w, h, x + sx, y + sy)
            if (b.isNaN()) continue
            val a = ref[y * w + x]
            n++; ma += a; mb += b; aa += a * a; bb += b * b; ab += a * b
        }
        if (n < 100) return -1f
        val va = aa / n - (ma / n) * (ma / n)
        val vb = bb / n - (mb / n) * (mb / n)
        return ((ab / n - ma / n * mb / n) / sqrt(max(1e-12, va * vb))).toFloat()
    }
}
