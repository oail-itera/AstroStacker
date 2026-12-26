package id.ac.itera.astrostack.engine

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Kappa-sigma clipping dua tahap tanpa menyimpan semua frame di memori:
 *  tahap 1 menghitung rata-rata dan simpangan baku tiap piksel (Welford),
 *  tahap 2 merata-ratakan ulang hanya nilai dalam ±kappa·sigma.
 * NaN = piksel kosong (di luar bidang setelah alignment), dilewati.
 */
class SigmaClipStacker(private val size: Int, private val kappa: Float) {
    private val mean = FloatArray(size)
    private val m2 = FloatArray(size)      // tahap 2: berisi sigma
    private val n = ShortArray(size)       // jumlah frame; tahap 2: jumlah piksel diterima
    private var sum: FloatArray? = null

    fun addPass1(f: FloatArray) {
        for (i in 0 until size) {
            val v = f[i]
            if (v.isNaN()) continue
            val c = n[i] + 1
            n[i] = c.toShort()
            val d = v - mean[i]
            mean[i] += d / c
            m2[i] += d * (v - mean[i])
        }
    }

    fun beginPass2() {
        for (i in 0 until size) {
            m2[i] = if (n[i] > 1) sqrt(m2[i] / n[i]) else 0f
            n[i] = 0
        }
        sum = FloatArray(size)
    }

    fun addPass2(f: FloatArray) {
        val s = sum ?: error("beginPass2 belum dipanggil")
        for (i in 0 until size) {
            val v = f[i]
            if (v.isNaN()) continue
            val sg = m2[i]
            if (sg == 0f || abs(v - mean[i]) <= kappa * sg) {
                s[i] += v
                n[i] = (n[i] + 1).toShort()
            }
        }
    }

    /** Hasil sigma-clipped mean; piksel yang semua nilainya ditolak memakai rata-rata biasa. */
    fun result(): FloatArray {
        val s = sum ?: return mean
        for (i in 0 until size) s[i] = if (n[i] > 0) s[i] / n[i] else mean[i]
        return s
    }

    /** Isi piksel yang tidak pernah mendapat data (selalu tertutup masker) dari [fill]. Panggil sebelum [result]/[meanResult]. */
    fun fillEmpty(fill: FloatArray) {
        for (i in 0 until size) if (n[i].toInt() == 0 && mean[i] == 0f && m2[i] == 0f) mean[i] = fill[i]
    }

    /** Untuk kurang dari 3 frame: rata-rata biasa. */
    fun meanResult(): FloatArray = mean
}
