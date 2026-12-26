package id.ac.itera.astrostack.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

class Plane(val w: Int, val h: Int, val data: FloatArray)

data class Star(val x: Float, val y: Float, val flux: Float)

object StarDetector {

    /**
     * Deteksi bintang: blur 3x3 (meredam hot pixel), ambang 5 sigma, maksimum lokal 5x5, centroid 7x7.
     * [area] = bagian tengah frame (0..1, per sisi) tempat bintang dicari; 1 = seluruh frame.
     */
    fun detect(p: Plane, maxStars: Int = 80, kSigma: Float = 5f, area: Float = 1f): List<Star> {
        val w = p.w
        val h = p.h
        val b = boxBlur3(p.data, w, h)
        val (med, sigma) = robustStats(b)
        val thr = med + kSigma * sigma
        val border = 8
        val a = area.coerceIn(0.1f, 1f)
        val xStart = max(border, ((1f - a) / 2f * w).toInt())
        val xEnd = minOf(w - border, ((1f + a) / 2f * w).toInt())
        val yStart = max(border, ((1f - a) / 2f * h).toInt())
        val yEnd = minOf(h - border, ((1f + a) / 2f * h).toInt())
        val stars = ArrayList<Star>()
        for (y in yStart until yEnd) {
            val row = y * w
            for (x in xStart until xEnd) {
                val i = row + x
                val v = b[i]
                if (v <= thr) continue
                var isMax = true
                loop@ for (dy in -2..2) for (dx in -2..2) {
                    if (dx == 0 && dy == 0) continue
                    val j = i + dy * w + dx
                    val u = b[j]
                    if (u > v || (u == v && j < i)) { isMax = false; break@loop }
                }
                if (!isMax) continue
                val amp = v - med

                // Tolak objek yang bukan titik terisolasi (huruf cap waktu, batang, pohon, tepi awan):
                // cincin pada jarak 5–6 px harus kembali mendekati latar.
                var ringMax = -Float.MAX_VALUE
                for (dy in -6..6) for (dx in -6..6) {
                    val r = max(abs(dx), abs(dy))
                    if (r < 5) continue
                    val u = b[i + dy * w + dx]
                    if (u > ringMax) ringMax = u
                }
                if (ringMax - med > 0.35f * amp) continue

                var sx = 0.0; var sy = 0.0; var sf = 0.0
                for (dy in -3..3) for (dx in -3..3) {
                    val wv = b[i + dy * w + dx] - med
                    if (wv > 0f) { sx += wv * (x + dx); sy += wv * (y + dy); sf += wv }
                }
                if (sf <= 0) continue
                val cx = sx / sf
                val cy = sy / sf

                // Bentuk harus bulat: momen kedua, tolak yang lonjong atau terlalu lebar.
                var ixx = 0.0; var iyy = 0.0; var ixy = 0.0; var s2 = 0.0
                for (dy in -3..3) for (dx in -3..3) {
                    val wv = b[i + dy * w + dx] - med - 0.2f * amp   // abaikan sayap redup
                    if (wv > 0f) {
                        val ddx = x + dx - cx; val ddy = y + dy - cy
                        ixx += wv * ddx * ddx; iyy += wv * ddy * ddy; ixy += wv * ddx * ddy; s2 += wv
                    }
                }
                if (s2 <= 0) continue
                ixx /= s2; iyy /= s2; ixy /= s2
                val tr = ixx + iyy
                if (tr > 1e-6 && sqrt((ixx - iyy) * (ixx - iyy) + 4 * ixy * ixy) / tr > 0.5) continue // lonjong

                stars.add(Star(cx.toFloat(), cy.toFloat(), sf.toFloat()))
            }
        }
        stars.sortByDescending { it.flux }
        return if (stars.size > maxStars) stars.subList(0, maxStars).toList() else stars
    }

    /**
     * Perkiraan FWHM bintang terang (piksel), dari luas area di atas setengah puncak.
     * Tetap akurat untuk bintang tidak fokus yang berbentuk piringan. Mengembalikan 0 bila tidak ada bintang.
     */
    fun estimateFwhm(p: Plane): Double {
        val w = p.w
        val h = p.h
        val b = boxBlur3(p.data, w, h)
        val (med, sigma) = robustStats(b)
        val thr = med + 10f * sigma
        val r = 12
        val peaks = ArrayList<Pair<Int, Float>>()
        for (y in r until h - r step 2) for (x in r until w - r step 2) {
            val i = y * w + x
            val v = b[i]
            if (v <= thr) continue
            var isMax = true
            loop@ for (dy in -3..3) for (dx in -3..3) {
                if (dx == 0 && dy == 0) continue
                if (b[i + dy * w + dx] > v) { isMax = false; break@loop }
            }
            if (isMax) peaks.add(i to v)
        }
        if (peaks.isEmpty()) return 0.0
        peaks.sortByDescending { it.second }
        val f = ArrayList<Double>()
        for ((i, v) in peaks.take(40)) {
            val half = med + 0.5f * (v - med)
            var area = 0
            val cx = i % w
            val cy = i / w
            for (dy in -r..r) for (dx in -r..r) if (b[(cy + dy) * w + cx + dx] > half) area++
            f.add(2.0 * sqrt(area / Math.PI))
        }
        f.sort()
        return f[f.size / 2]
    }

    /** Faktor binning untuk deteksi: bintang besar/tidak fokus dideteksi pada gambar yang diperkecil. */
    fun binForFwhm(fwhm: Double): Int = when {
        fwhm <= 5.5 -> 1
        fwhm <= 10.0 -> 2
        fwhm <= 15.0 -> 3
        else -> 4
    }

    /** Perkecil gambar f×f (rata-rata). */
    fun bin(p: Plane, f: Int): Plane {
        if (f <= 1) return p
        val w = p.w / f
        val h = p.h / f
        val o = FloatArray(w * h)
        val inv = 1f / (f * f)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f
            for (yy in 0 until f) {
                val row = (y * f + yy) * p.w + x * f
                for (xx in 0 until f) s += p.data[row + xx]
            }
            o[y * w + x] = s * inv
        }
        return Plane(w, h, o)
    }

    /** Deteksi dengan binning [f]; koordinat dikembalikan ke skala aslinya. */
    fun detectBinned(p: Plane, f: Int, maxStars: Int = 80): List<Star> {
        if (f <= 1) return detect(p, maxStars)
        val half = (f - 1) / 2f
        return detect(bin(p, f), maxStars).map { Star(it.x * f + half, it.y * f + half, it.flux) }
    }

    /** Median dan sigma (dari MAD) pada sub-sampel nilai berhingga. */
    fun robustStats(a: FloatArray, maxSamples: Int = 200_000): Pair<Float, Float> {
        val step = max(1, a.size / maxSamples)
        val s = ArrayList<Float>(a.size / step + 1)
        var i = 0
        while (i < a.size) { val v = a[i]; if (!v.isNaN()) s.add(v); i += step }
        if (s.isEmpty()) return 0f to 1e-6f
        val arr = s.toFloatArray()
        arr.sort()
        val med = arr[arr.size / 2]
        for (k in arr.indices) arr[k] = abs(arr[k] - med)
        arr.sort()
        val mad = arr[arr.size / 2]
        return med to max(mad * 1.4826f, 1e-6f)
    }

    private fun boxBlur3(src: FloatArray, w: Int, h: Int): FloatArray {
        val tmp = FloatArray(w * h)
        for (y in 0 until h) {
            val o = y * w
            for (x in 0 until w) {
                val l = if (x > 0) src[o + x - 1] else src[o + x]
                val r = if (x < w - 1) src[o + x + 1] else src[o + x]
                tmp[o + x] = l + src[o + x] + r
            }
        }
        val out = FloatArray(w * h)
        val k = 1f / 9f
        for (y in 0 until h) {
            val o = y * w
            val up = if (y > 0) o - w else o
            val dn = if (y < h - 1) o + w else o
            for (x in 0 until w) out[o + x] = (tmp[up + x] + tmp[o + x] + tmp[dn + x]) * k
        }
        return out
    }
}
