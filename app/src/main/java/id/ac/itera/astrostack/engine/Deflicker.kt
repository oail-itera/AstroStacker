package id.ac.itera.astrostack.engine

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Koreksi kecerahan satu foto: keluaran = gain · nilai + offset, per kanal (skala 0..255). */
class LevelFix(val gain: FloatArray, val offset: FloatArray) {
    /**
     * Terapkan pada gambar. Pembulatan memakai pola dither yang tetap di tempat, supaya koreksi yang lebih
     * kecil dari 1/255 tidak hilang atau melompat-lompat di langit gelap.
     */
    fun apply(px: IntArray, w: Int) {
        val lut = Array(3) { c -> IntArray(256) { ((it * gain[c] + offset[c]).coerceIn(0f, 255f) * 256f).toInt() } }
        for (i in px.indices) {
            val p = px[i]
            if (p and 0xFFFFFF == 0) continue           // tepi kosong tetap hitam
            val x = i % w
            val y = i / w
            // interleaved gradient noise: hampir acak antar-tetangga, sama di setiap frame
            val n = 0.06711056 * x + 0.00583715 * y
            val m = 52.9829189 * (n - n.toInt())
            val d = ((m - m.toInt()) * 256).toInt()
            val r = min(255, (lut[0][(p shr 16) and 255] + d) shr 8)
            val g = min(255, (lut[1][(p shr 8) and 255] + d) shr 8)
            val b = min(255, (lut[2][p and 255] + d) shr 8)
            px[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}

/**
 * Perata kecerahan dua tahap. Semua foto diukur lebih dulu dalam petak-petak kecil; tiap petak dihaluskan
 * terhadap waktu (maju dan mundur), lalu tiap foto dicocokkan ke versi halusnya. Petak yang berubah sendiri
 * (lampu mobil, awan, pesawat) dikenali dari perubahannya yang tidak seragam dan diabaikan, walaupun jumlahnya
 * lebih dari separuh foto, sehingga tidak ikut menggelapkan seluruh gambar.
 */
class Deflicker(
    /** Area acuan (kiri, atas, kanan, bawah; 0..1), null = seluruh foto. */
    private val area: FloatArray?,
    /** Lebar penghalusan dalam jumlah foto. */
    private val sigma: Float
) {
    private val data = HashMap<Int, FloatArray>()

    /** Kedipan rata-rata antar-foto (0.01 = 1%) sebelum & sesudah koreksi. */
    var before = 0f
        private set
    var after = 0f
        private set

    /** Ukur foto ke-[i]. */
    fun measure(i: Int, s: Packed) {
        val a = area ?: floatArrayOf(0f, 0f, 1f, 1f)
        val x0 = (a[0] * s.w).toInt().coerceIn(0, s.w - 1)
        val y0 = (a[1] * s.h).toInt().coerceIn(0, s.h - 1)
        val x1 = (a[2] * s.w).roundToInt().coerceIn(x0 + 1, s.w)
        val y1 = (a[3] * s.h).roundToInt().coerceIn(y0 + 1, s.h)
        val out = FloatArray(GX * GY * 3)
        val n = IntArray(GX * GY)
        val step = max(1, Math.sqrt((x1 - x0).toDouble() * (y1 - y0) / 600_000).toInt())
        for (y in y0 until y1 step step) {
            val by = (y - y0) * GY / (y1 - y0)
            for (x in x0 until x1 step step) {
                val k = by * GX + (x - x0) * GX / (x1 - x0)
                val p = s.px[y * s.w + x]
                out[3 * k] += ((p shr 16) and 255).toFloat()
                out[3 * k + 1] += ((p shr 8) and 255).toFloat()
                out[3 * k + 2] += (p and 255).toFloat()
                n[k]++
            }
        }
        for (k in n.indices) for (c in 0..2) out[3 * k + c] = if (n[k] > 0) out[3 * k + c] / n[k] else -1f
        data[i] = out
    }

    /** Hitung koreksi semua foto. Kosong bila koreksi tidak mengurangi kedipan. */
    fun solve(): Map<Int, LevelFix> {
        val idx = data.keys.sorted()
        val nT = idx.size
        if (nT < 3) return emptyMap()
        val raw = idx.map { data[it]!! }
        val gain = Array(nT) { floatArrayOf(1f, 1f, 1f) }
        val off = Array(nT) { FloatArray(3) }
        before = flicker(raw, gain, off)
        val nB = GX * GY
        val rad = (3 * sigma).roundToInt().coerceIn(2, 100)
        val kern = DoubleArray(rad + 1) { exp(-0.5 * it * it / (sigma * sigma).toDouble()) }
        val smooth = Array(nT) { FloatArray(nB) }
        for (c in 0..2) {
        val trust = DoubleArray(nB) { 1.0 }
        repeat(5) {
            // ---- haluskan tiap petak terhadap waktu (regresi linear lokal: tidak bias di awal/akhir & saat senja) ----
            for (b in 0 until nB) for (t in 0 until nT) {
                var s0 = 0.0; var s1 = 0.0; var s2 = 0.0; var v0 = 0.0; var v1 = 0.0
                for (u in max(0, t - rad)..min(nT - 1, t + rad)) {
                    val d = (u - t).toDouble()
                    val w = kern[abs(u - t)]
                    val v = raw[u][3 * b + c] * gain[u][c] + off[u][c]
                    s0 += w; s1 += w * d; s2 += w * d * d; v0 += w * v; v1 += w * d * v
                }
                val det = s0 * s2 - s1 * s1
                smooth[t][b] = (if (det > 1e-9) (s2 * v0 - s1 * v1) / det else v0 / s0).toFloat()
            }
            for (t in 0 until nT) fit(raw[t], smooth[t], c, trust)?.let { gain[t][c] = it.first; off[t][c] = it.second }
            // petak yang masih naik-turun setelah dikoreksi berarti berubah sendiri: kurangi kepercayaannya
            val dev = DoubleArray(nB) { b ->
                var d = 0.0
                for (t in 0 until nT) d += abs(raw[t][3 * b + c] * gain[t][c] + off[t][c] - smooth[t][b]) / (smooth[t][b] + 4.0)
                d / nT
            }
            val quiet = max(1e-4, dev.sorted()[nB / 5])
            for (b in 0 until nB) { val q = dev[b] / (2.0 * quiet); trust[b] = 1.0 / (1.0 + q * q * q * q) }
        }
        }
        after = flicker(raw, gain, off)
        if (after >= before * 0.95f) { after = before; return emptyMap() }
        return idx.indices.associate { idx[it] to LevelFix(gain[it], off[it]) }
    }

    /**
     * Cocokkan s ≈ g·y + o. Titik awal = rasio yang paling banyak disepakati petak (modus), bukan median:
     * petak yang hanya terkena kedipan punya rasio sama, petak yang kena lampu menyebar.
     */
    private fun fit(y: FloatArray, s: FloatArray, c: Int, trust: DoubleArray): Pair<Float, Float>? {
        val ok = (0 until s.size).filter { y[3 * it + c] in 1f..248f && s[it] > 0.5f }
        if (ok.size < 8) return null
        fun v(b: Int) = y[3 * b + c].toDouble()
        val w = DoubleArray(s.size)
        for (b in ok) w[b] = trust[b] / ((s[b] + 4.0) * (s[b] + 4.0))
        // jendela tersempit yang memuat seperempat bobot kepercayaan
        val r = ok.map { Math.log(s[it] / v(it)) to trust[it] }.sortedBy { it.first }
        val need = 0.25 * r.sumOf { it.second }
        var g = 1.0
        var width = Double.MAX_VALUE
        var j = 0
        var acc = 0.0
        for (i in r.indices) {
            while (j < r.size && acc < need) acc += r[j++].second
            if (acc < need) break
            val d = r[j - 1].first - r[i].first
            if (d < width) { width = d; g = exp((r[j - 1].first + r[i].first) / 2) }
            acc -= r[i].second
        }
        var o = 0.0
        var inside = 0.0
        val total = ok.sumOf { trust[it] }
        val lim = (2.5 * width).coerceIn(0.01, 0.12)
        val rob = DoubleArray(s.size)
        repeat(8) {
            var a = 0.0; var bb = 0.0; var d = 0.0; var p = 0.0; var q = 0.0
            inside = 0.0
            for (b in ok) {
                val e = (g * v(b) + o - s[b]) / (s[b] + 4.0) / lim
                rob[b] = if (abs(e) < 1) (1 - e * e) * (1 - e * e) else 0.0
                if (rob[b] == 0.0) continue
                inside += trust[b]
                val k = w[b] * rob[b]
                val x = v(b)
                a += k * x * x; bb += k * x; d += k; p += k * x * s[b]; q += k * s[b]
            }
            if (a <= 0) return@repeat
            // offset hanya dipakai bila sebagian besar petak sepakat; selain itu gain saja
            val det = a * d * 1.05 - bb * bb
            if (inside > 0.6 * total && det > 0) {
                g = (p * d * 1.05 - bb * q) / det
                o = ((a * q - bb * p) / det).coerceIn(-3.0, 3.0)
            } else o = 0.0
            g = (p - o * bb) / a
        }
        if (g.isNaN() || o.isNaN()) return null
        return g.coerceIn(0.4, 2.5).toFloat() to o.toFloat()
    }

    /** Rata-rata |beda kedua| relatif pada petak-petak yang tenang — peka terhadap kedipan, tidak terhadap senja. */
    private fun flicker(raw: List<FloatArray>, g: Array<FloatArray>, o: Array<FloatArray>): Float {
        val v = ArrayList<Float>()
        for (b in 0 until GX * GY) {
            fun at(t: Int): Float { var s = 0f; for (c in 0..2) s += raw[t][3 * b + c] * g[t][c] + o[t][c]; return s / 3 }
            var d = 0f
            var m = 0f
            for (t in 1 until raw.size - 1) { d += abs(at(t) - 0.5f * (at(t - 1) + at(t + 1))); m += at(t) }
            if (m > (raw.size - 2)) v.add(d / m)
        }
        if (v.isEmpty()) return 0f
        v.sort()
        return v[v.size / 4]
    }

    private companion object {
        const val GX = 24
        const val GY = 16
    }
}
