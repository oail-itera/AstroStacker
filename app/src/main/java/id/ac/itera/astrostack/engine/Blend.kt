package id.ac.itera.astrostack.engine

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Foreground blending: menggabungkan stack langit (diselaraskan ke bintang) dengan stack latar depan
 * (tanpa alignment) memakai masker. Masker disimpan pada resolusi pratinjau (w × h), nilai 1 = langit,
 * 0 = latar depan, lalu diperhalus (feather) dan di-upsample saat menggabungkan resolusi penuh.
 */
object MaskTools {

    /** Simpan / baca masker 0..1 sebagai 1 byte per piksel. */
    fun writeMask(f: File, a: FloatArray) {
        f.writeBytes(ByteArray(a.size) { (a[it].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte() })
    }

    fun readMask(f: File, size: Int): ByteArray? =
        if (f.length() == size.toLong()) f.readBytes() else null

    /** Rata-rata blok f×f dari masker resolusi penuh → masker pratinjau pw×ph. */
    fun shrinkMask(m: ByteArray, w: Int, f: Int, pw: Int, ph: Int): FloatArray {
        val out = FloatArray(pw * ph)
        val inv = 1f / (255f * f * f)
        for (y in 0 until ph) for (x in 0 until pw) {
            var s = 0
            for (yy in 0 until f) {
                val o = (y * f + yy) * w + x * f
                for (xx in 0 until f) s += m[o + xx].toInt() and 0xFF
            }
            out[y * pw + x] = s * inv
        }
        return out
    }

    /** Terapkan sapuan kuas (0 = tidak diubah, 1 = langit, 2 = latar depan) di atas masker otomatis. */
    fun applyEdits(base: FloatArray, edits: ByteArray): FloatArray =
        FloatArray(base.size) { when (edits[it].toInt()) { 1 -> 1f; 2 -> 0f; else -> base[it] } }

    /** Masker akhir resolusi penuh = masker otomatis + sapuan kuas pratinjau, lalu feather. */
    fun fullMask(auto: ByteArray?, w: Int, h: Int, edits: ByteArray, pw: Int, ph: Int, feather: Int): FloatArray {
        val f = max(1, w / pw)
        val m = FloatArray(w * h)
        for (y in 0 until h) {
            val o = min(ph - 1, y / f) * pw
            for (x in 0 until w) {
                val i = y * w + x
                m[i] = when (edits[o + min(pw - 1, x / f)].toInt()) {
                    1 -> 1f
                    2 -> 0f
                    else -> if (auto == null) 1f else (auto[i].toInt() and 0xFF) / 255f
                }
            }
        }
        return feather(m, w, h, feather * f)
    }

    /** Kuas lingkaran: isi [value] (1 = langit, 2 = latar depan) di sekitar (cx, cy) radius [r] piksel pratinjau. */
    fun paint(m: ByteArray, w: Int, h: Int, cx: Float, cy: Float, r: Float, value: Byte) {
        val r2 = r * r
        val x0 = max(0, (cx - r).toInt()); val x1 = min(w - 1, (cx + r).toInt())
        val y0 = max(0, (cy - r).toInt()); val y1 = min(h - 1, (cy + r).toInt())
        for (y in y0..y1) for (x in x0..x1) {
            val dx = x - cx; val dy = y - cy
            if (dx * dx + dy * dy <= r2) m[y * w + x] = value
        }
    }

    /** Kuas sepanjang garis (agar sapuan cepat tidak putus-putus). */
    fun paintStroke(m: ByteArray, w: Int, h: Int, ax: Float, ay: Float, bx: Float, by: Float, r: Float, value: Byte) {
        val d = kotlin.math.hypot(bx - ax, by - ay)
        val n = max(1, (d / max(1f, r * 0.4f)).toInt())
        for (k in 0..n) {
            val t = k / n.toFloat()
            paint(m, w, h, ax + (bx - ax) * t, ay + (by - ay) * t, r, value)
        }
    }

    /**
     * Masker dari garis horizon yang digambar pengguna (titik-titik dalam piksel pratinjau):
     * di atas garis = langit, di bawah = latar depan. Di luar rentang garis, ujungnya diteruskan datar.
     */
    fun fromHorizon(points: List<Pair<Float, Float>>, w: Int, h: Int): ByteArray? {
        if (points.size < 2) return null
        val pts = points.sortedBy { it.first }
        val m = ByteArray(w * h)
        var j = 0
        for (x in 0 until w) {
            val fx = x.toFloat()
            val yLine = when {
                fx <= pts.first().first -> pts.first().second
                fx >= pts.last().first -> pts.last().second
                else -> {
                    while (j < pts.size - 2 && pts[j + 1].first < fx) j++
                    val (x0, y0) = pts[j]
                    val (x1, y1) = pts[j + 1]
                    if (x1 - x0 < 1e-3f) y0 else y0 + (y1 - y0) * (fx - x0) / (x1 - x0)
                }
            }
            for (y in 0 until h) m[y * w + x] = if (y < yLine) 1 else 2
        }
        return m
    }

    /** Feather: blur kotak 3× (≈ Gaussian) dengan radius [r] piksel pratinjau. */
    fun feather(m: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        if (r <= 0) return m.copyOf()
        val rr = max(1, r / 2)
        var a = m
        repeat(3) { a = boxBlur(a, w, h, rr) }
        return a
    }

    /** Blur kotak terpisah (running sum), tepi diperpanjang. */
    fun boxBlur(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val tmp = FloatArray(w * h)
        val out = FloatArray(w * h)
        val k = 1f / (2 * r + 1)
        for (y in 0 until h) {
            val o = y * w
            var s = 0f
            for (i in -r..r) s += src[o + i.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[o + x] = s * k
                s += src[o + (x + r + 1).coerceAtMost(w - 1)] - src[o + (x - r).coerceAtLeast(0)]
            }
        }
        for (x in 0 until w) {
            var s = 0f
            for (i in -r..r) s += tmp[i.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = s * k
                s += tmp[(y + r + 1).coerceAtMost(h - 1) * w + x] - tmp[(y - r).coerceAtLeast(0) * w + x]
            }
        }
        return out
    }

    /** Nilai masker (bilinear) pada koordinat ternormalisasi u, v ∈ [0, 1]. */
    fun sample(m: FloatArray, w: Int, h: Int, u: Float, v: Float): Float {
        val x = (u * w - 0.5f).coerceIn(0f, (w - 1).toFloat())
        val y = (v * h - 0.5f).coerceIn(0f, (h - 1).toFloat())
        val x0 = min(x.toInt(), w - 2).coerceAtLeast(0); val y0 = min(y.toInt(), h - 2).coerceAtLeast(0)
        val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
        val fx = x - x0; val fy = y - y0
        val a = m[y0 * w + x0] + (m[y0 * w + x1] - m[y0 * w + x0]) * fx
        val b = m[y1 * w + x0] + (m[y1 * w + x1] - m[y1 * w + x0]) * fx
        return a + (b - a) * fy
    }

    /** Gabungkan pratinjau: out = m·langit + (1−m)·latar depan × [gain]. */
    fun blendPreview(sky: Rgb, fg: Rgb, mf: FloatArray, gain: Float = 1f): Rgb {
        val n = sky.w * sky.h
        val r = FloatArray(n); val g = FloatArray(n); val b = FloatArray(n)
        for (i in 0 until n) {
            val m = mf[i]
            val gr = fg.r[i] * gain
            r[i] = gr + (sky.r[i] - gr) * m
            val gg = fg.g[i] * gain
            g[i] = gg + (sky.g[i] - gg) * m
            val gb = fg.b[i] * gain
            b[i] = gb + (sky.b[i] - gb) * m
        }
        return Rgb(sky.w, sky.h, r, g, b)
    }

    /**
     * Gabungkan resolusi penuh ke TIFF 16-bit linear. Masker (resolusi pratinjau, sudah di-feather)
     * di-upsample bilinear per baris. Kedua TIFF harus berukuran sama dan dinormalisasi bersama.
     */
    fun blendToTiff(sky: TiffSource, fg: TiffSource, mf: FloatArray, mw: Int, mh: Int, out: File, gain: Float = 1f) {
        require(sky.w == fg.w && sky.h == fg.h) { "ukuran stack langit dan latar depan berbeda" }
        val w = sky.w
        val h = sky.h
        val sr = FloatArray(w); val sg = FloatArray(w); val sb = FloatArray(w)
        val fr = FloatArray(w); val fgr = FloatArray(w); val fb = FloatArray(w)
        val mrow = FloatArray(w)
        BufferedOutputStream(FileOutputStream(out), 1 shl 20).use { os ->
            val tw = Tiff16Writer(os, w, h)
            for (y in 0 until h) {
                sky.readRowAt(y, sr, sg, sb)
                fg.readRowAt(y, fr, fgr, fb)
                val v = (y + 0.5f) / h
                for (x in 0 until w) mrow[x] = sample(mf, mw, mh, (x + 0.5f) / w, v)
                if (gain != 1f) for (x in 0 until w) { fr[x] *= gain; fgr[x] *= gain; fb[x] *= gain }
                for (x in 0 until w) {
                    val m = mrow[x]
                    sr[x] = fr[x] + (sr[x] - fr[x]) * m
                    sg[x] = fgr[x] + (sg[x] - fgr[x]) * m
                    sb[x] = fb[x] + (sb[x] - fb[x]) * m
                }
                tw.writeRow(sr, sg, sb, 65535f)
            }
        }
    }

    /** Persentase langit (untuk info). */
    fun skyFraction(m: FloatArray): Int = (m.sum() / m.size * 100).roundToInt()
}
