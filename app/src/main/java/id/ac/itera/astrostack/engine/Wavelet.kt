package id.ac.itera.astrostack.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sign

/**
 * Penajaman wavelet ala Registax: dekomposisi "à trous" (B3-spline) pada luminans menjadi
 * lapisan detail skala 1, 2, 4, 8, 16 px. Tiap lapisan dikuatkan dengan gain sendiri; noise
 * diredam dengan soft-threshold sebelum dikuatkan. Warna dipertahankan (selisih luminans
 * ditambahkan ke R, G, B).
 */
object Wavelet {
    const val LAYERS = 5
    private val K = floatArrayOf(1f / 16f, 1f / 4f, 3f / 8f, 1f / 4f, 1f / 16f)

    /**
     * @param gains penguatan per lapisan (0 = tidak diubah; 1 = dua kali lipat detail lapisan itu)
     * @param denoise 0..1: kekuatan peredam noise (soft-threshold, kelipatan sigma lapisan)
     */
    fun sharpen(
        r: FloatArray, g: FloatArray, b: FloatArray, w: Int, h: Int,
        gains: FloatArray, denoise: Float, check: () -> Unit = {}
    ): Triple<FloatArray, FloatArray, FloatArray> {
        val n = w * h
        val l = FloatArray(n) { (r[it] + g[it] + b[it]) / 3f }
        var c = l.copyOf()
        val out = FloatArray(n)
        val tmp = FloatArray(n)
        var next = FloatArray(n)
        for (j in 0 until LAYERS) {
            check()
            smooth(c, next, tmp, w, h, 1 shl j)
            val gain = 1f + (gains.getOrNull(j) ?: 0f)
            val t = if (denoise > 0f) denoise * 3f * sigmaOfDiff(c, next) else 0f
            for (i in 0 until n) {
                var d = c[i] - next[i]
                if (t > 0f) d = sign(d) * max(0f, abs(d) - t)
                out[i] += gain * d
            }
            val sw = c; c = next; next = sw
        }
        for (i in 0 until n) out[i] += c[i]
        val ro = FloatArray(n); val go = FloatArray(n); val bo = FloatArray(n)
        for (i in 0 until n) {
            val d = out[i] - l[i]
            ro[i] = (r[i] + d).coerceIn(0f, 1f)
            go[i] = (g[i] + d).coerceIn(0f, 1f)
            bo[i] = (b[i] + d).coerceIn(0f, 1f)
        }
        return Triple(ro, go, bo)
    }

    /** Konvolusi terpisah B3-spline dengan "lubang" [hole] piksel, tepi dicerminkan. */
    private fun smooth(src: FloatArray, dst: FloatArray, tmp: FloatArray, w: Int, h: Int, hole: Int) {
        for (y in 0 until h) {
            val o = y * w
            for (x in 0 until w) {
                var s = 0f
                for (k in -2..2) s += K[k + 2] * src[o + mirror(x + k * hole, w)]
                tmp[o + x] = s
            }
        }
        for (y in 0 until h) {
            for (x in 0 until w) {
                var s = 0f
                for (k in -2..2) s += K[k + 2] * tmp[mirror(y + k * hole, h) * w + x]
                dst[y * w + x] = s
            }
        }
    }

    private fun mirror(i: Int, n: Int): Int {
        var v = i
        if (n == 1) return 0
        while (v < 0 || v >= n) v = if (v < 0) -v else 2 * (n - 1) - v
        return v
    }

    /** Sigma robust (MAD) dari selisih dua skala, dari sub-sampel. */
    private fun sigmaOfDiff(a: FloatArray, b: FloatArray): Float {
        val step = max(1, a.size / 100_000)
        val d = ArrayList<Float>(a.size / step + 1)
        var i = 0
        while (i < a.size) { d.add(abs(a[i] - b[i])); i += step }
        d.sort()
        return d[d.size / 2] / 0.6745f
    }
}
