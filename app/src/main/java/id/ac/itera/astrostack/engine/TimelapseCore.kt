package id.ac.itera.astrostack.engine

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Gambar siap tampil, 1 Int per piksel (0xAARRGGBB). */
class Packed(val w: Int, val h: Int, val px: IntArray)

/** Penerima frame video berurutan. */
fun interface FrameSink {
    fun add(frame: IntArray)
}

enum class TimelapseMode { TIMELAPSE, COMET, STARTRAIL }

class TimelapseParams(
    val mode: TimelapseMode,
    val fps: Int = 24,
    /** Sisi pendek video dalam piksel (720/1080/1440/2160). */
    val shortSide: Int = 1080,
    /** true = potong ke 16:9 (atau 9:16 bila foto tegak); false = rasio asli foto. */
    val wide: Boolean = true,
    /** Tiap foto tampil selama berapa frame video. */
    val framesPerPhoto: Int = 1,
    /** Peralihan memudar antar-foto (hanya bila framesPerPhoto > 1). */
    val crossfade: Boolean = true,
    /** Tahan gambar terakhir selama sekian detik. */
    val holdSeconds: Float = 0f,
    /** Ratakan kecerahan antar-foto. */
    val deflicker: Boolean = false,
    /** Star trail: 1 = jejak tetap (lighten); < 1 = jejak lama memudar, nilai = sisa per foto. */
    val trailKeep: Float = 1f,
    /** Komet: 0 = bintang diam & komet bergerak, 1 = kamera mengikuti komet. */
    val follow: Boolean = false,
    /** Komet: cari posisi komet di tiap foto; false = garis lurus antara dua tanda pengguna. */
    val autoTrack: Boolean = true,
    /** Komet: perbesaran potongan gambar. */
    val zoom: Float = 1f
)

object TimelapseMath {
    /** Ukuran video (genap/kelipatan [align]) dari ukuran foto. */
    fun outputSize(w: Int, h: Int, shortSide: Int, wide: Boolean, align: Int = 2): Pair<Int, Int> {
        val portrait = h > w
        val ratio = if (wide) 16.0 / 9.0 else max(w, h) / min(w, h).toDouble()
        fun a(v: Double) = max(align, (v / align).roundToInt() * align)
        val s = a(shortSide.toDouble())
        val l = a(shortSide * ratio)
        return if (portrait) s to l else l to s
    }

    /** Total frame video untuk [photos] foto. */
    fun totalFrames(photos: Int, p: TimelapseParams): Int =
        photos * p.framesPerPhoto + (p.holdSeconds * p.fps).roundToInt()

    /** Urutan alami: IMG_2 sebelum IMG_10. */
    val naturalOrder = Comparator<String> { a, b ->
        var i = 0
        var j = 0
        var r = 0
        while (r == 0 && i < a.length && j < b.length) {
            if (a[i].isDigit() && b[j].isDigit()) {
                var ie = i; while (ie < a.length && a[ie].isDigit()) ie++
                var je = j; while (je < b.length && b[je].isDigit()) je++
                val x = a.substring(i, ie).trimStart('0')
                val y = b.substring(j, je).trimStart('0')
                r = if (x.length != y.length) x.length - y.length else x.compareTo(y)
                i = ie; j = je
            } else {
                r = a[i].lowercaseChar().compareTo(b[j].lowercaseChar())
                i++; j++
            }
        }
        if (r != 0) r else (a.length - i) - (b.length - j)
    }

    /** Median kecerahan (0..255) dari sub-sampel; bagian kosong (hitam pekat) diabaikan. */
    fun medianLevel(px: IntArray): Int {
        val hist = IntArray(256)
        val step = max(1, px.size / 60_000)
        var n = 0
        var i = 0
        while (i < px.size) {
            val p = px[i]
            if (p and 0xFFFFFF != 0) {
                hist[(((p shr 16) and 255) + 2 * ((p shr 8) and 255) + (p and 255)) shr 2]++
                n++
            }
            i += step
        }
        if (n == 0) return 0
        var s = 0
        for (v in 0..255) { s += hist[v]; if (s * 2 >= n) return v }
        return 255
    }

    fun applyGain(px: IntArray, g: Float) {
        if (abs(g - 1f) < 0.004f) return
        val lut = IntArray(256) { min(255, (it * g + 0.5f).toInt()) }
        for (i in px.indices) {
            val p = px[i]
            px[i] = (0xFF shl 24) or (lut[(p shr 16) and 255] shl 16) or (lut[(p shr 8) and 255] shl 8) or lut[p and 255]
        }
    }

    fun mix(a: IntArray, b: IntArray, t: Float, out: IntArray) {
        val k = (t * 256f).roundToInt().coerceIn(0, 256)
        val q = 256 - k
        for (i in a.indices) {
            val x = a[i]
            val y = b[i]
            val rb = ((x and 0xFF00FF) * q + (y and 0xFF00FF) * k) ushr 8 and 0xFF00FF
            val g = ((x and 0x00FF00) * q + (y and 0x00FF00) * k) ushr 8 and 0x00FF00
            out[i] = (0xFF shl 24) or rb or g
        }
    }

    /**
     * Ambil potongan gambar ke ukuran video. Pusat (cx, cy) dan [scale] (piksel sumber per piksel video) berada
     * di koordinat referensi; [t] memetakan referensi → piksel gambar. Di luar gambar = hitam.
     */
    fun sample(src: Packed, t: StarTransform, cx: Double, cy: Double, scale: Double, w: Int, h: Int, out: IntArray) {
        val ss = ceil(scale - 0.25).toInt().coerceIn(1, 4)
        val inv = 1.0 / ss
        val poly = t as? PolyTransform
        val xy = DoubleArray(2)
        val maxX = src.w - 1.0
        val maxY = src.h - 1.0
        for (y in 0 until h) for (x in 0 until w) {
            var r = 0f; var g = 0f; var b = 0f
            for (j in 0 until ss) for (i in 0 until ss) {
                val rx = cx + (x + (i + 0.5) * inv - w * 0.5) * scale - 0.5
                val ry = cy + (y + (j + 0.5) * inv - h * 0.5) * scale - 0.5
                if (poly != null) poly.map(rx, ry, xy) else { xy[0] = t.mapX(rx, ry); xy[1] = t.mapY(rx, ry) }
                var sx = xy[0]
                var sy = xy[1]
                if (sx < -0.6 || sy < -0.6 || sx > maxX + 0.6 || sy > maxY + 0.6) continue
                sx = sx.coerceIn(0.0, maxX)
                sy = sy.coerceIn(0.0, maxY)
                val x0 = min(sx.toInt(), max(0, src.w - 2))
                val y0 = min(sy.toInt(), max(0, src.h - 2))
                val fx = (sx - x0).toFloat()
                val fy = (sy - y0).toFloat()
                val o = y0 * src.w + x0
                val dx = if (src.w > 1) 1 else 0
                val dy = if (src.h > 1) src.w else 0
                val p = src.px[o]; val q = src.px[o + dx]; val u = src.px[o + dy]; val v = src.px[o + dy + dx]
                val a = (1 - fx) * (1 - fy); val c = fx * (1 - fy); val d = (1 - fx) * fy; val e = fx * fy
                r += a * ((p shr 16) and 255) + c * ((q shr 16) and 255) + d * ((u shr 16) and 255) + e * ((v shr 16) and 255)
                g += a * ((p shr 8) and 255) + c * ((q shr 8) and 255) + d * ((u shr 8) and 255) + e * ((v shr 8) and 255)
                b += a * (p and 255) + c * (q and 255) + d * (u and 255) + e * (v and 255)
            }
            val k = 1f / (ss * ss)
            out[y * w + x] = (0xFF shl 24) or ((r * k + 0.5f).toInt() shl 16) or ((g * k + 0.5f).toInt() shl 8) or (b * k + 0.5f).toInt()
        }
    }
}

/** Mengumpulkan jejak bintang: tiap piksel menyimpan nilai paling terang; jejak lama bisa memudar. */
class TrailAccumulator(size: Int, private val keep: Float) {
    private val r = ByteOrFloat(size, keep < 1f)
    private val g = ByteOrFloat(size, keep < 1f)
    private val b = ByteOrFloat(size, keep < 1f)
    private var first = true

    private class ByteOrFloat(n: Int, fade: Boolean) {
        val f = if (fade) FloatArray(n) else FloatArray(0)
        val i = if (fade) ByteArray(0) else ByteArray(n)
    }

    /** Tambahkan satu foto dan tulis gambar jejak sejauh ini ke [out]. */
    fun add(px: IntArray, out: IntArray) {
        for (k in px.indices) {
            val p = px[k]
            out[k] = (0xFF shl 24) or
                    (merge(r, k, (p shr 16) and 255) shl 16) or
                    (merge(g, k, (p shr 8) and 255) shl 8) or
                    merge(b, k, p and 255)
        }
        first = false
    }

    private fun merge(c: ByteOrFloat, k: Int, v: Int): Int {
        if (keep < 1f) {
            // memudar menuju kecerahan langit foto terbaru, bukan menuju hitam
            val old = if (first) v.toFloat() else c.f[k]
            val n = if (old > v) v + (old - v) * keep else v.toFloat()
            c.f[k] = n
            return (n + 0.5f).toInt()
        }
        val n = max(v, c.i[k].toInt() and 255)
        c.i[k] = n.toByte()
        return n
    }
}

/**
 * Lintasan komet terhadap bintang. Posisi komet dicari di dekat perkiraan (garis dari tanda pengguna di foto
 * pertama ke foto terakhir), lalu dicocokkan ke gerak lurus yang tahan terhadap salah deteksi.
 */
class CometTrack private constructor(private val cx: DoubleArray, private val cy: DoubleArray, val used: Int, val rms: Double) {
    fun x(t: Double) = cx[0] + cx[1] * t + cx[2] * t * t
    fun y(t: Double) = cy[0] + cy[1] * t + cy[2] * t * t

    companion object {
        /**
         * @param t waktu ternormalisasi 0..1 tiap foto
         * @param pts posisi terukur di koordinat referensi (null = tidak terdeteksi)
         * @param curved izinkan lintasan melengkung (dipakai bila bintang tidak bisa diselaraskan)
         */
        fun fit(t: DoubleArray, pts: List<DoubleArray?>, start: DoubleArray, end: DoubleArray, curved: Boolean): CometTrack {
            val line = CometTrack(doubleArrayOf(start[0], end[0] - start[0], 0.0), doubleArrayOf(start[1], end[1] - start[1], 0.0), 0, 0.0)
            var keep = pts.indices.filter { pts[it] != null }
            var cur = line
            repeat(4) {
                val order = if (curved && keep.size >= 6) 2 else 1
                if (keep.size < 3) return line
                val a = solve(keep.map { t[it] }, keep.map { pts[it]!![0] }, order) ?: return cur
                val b = solve(keep.map { t[it] }, keep.map { pts[it]!![1] }, order) ?: return cur
                val c = CometTrack(a, b, keep.size, 0.0)
                val res = pts.indices.map { i -> pts[i]?.let { hypot(c.x(t[i]) - it[0], c.y(t[i]) - it[1]) } ?: Double.MAX_VALUE }
                val med = keep.map { res[it] }.sorted()[keep.size / 2]
                val rms = kotlin.math.sqrt(keep.sumOf { res[it] * res[it] } / keep.size)
                cur = CometTrack(a, b, keep.size, rms)
                keep = pts.indices.filter { res[it] <= max(1.0, 3.0 * med) }
            }
            return cur
        }

        private fun solve(t: List<Double>, v: List<Double>, order: Int): DoubleArray? {
            val n = order + 1
            val a = Array(n) { DoubleArray(n) }
            val b = DoubleArray(n)
            for (k in t.indices) {
                val p = DoubleArray(n)
                p[0] = 1.0
                for (i in 1 until n) p[i] = p[i - 1] * t[k]
                for (i in 0 until n) { for (j in 0 until n) a[i][j] += p[i] * p[j]; b[i] += p[i] * v[k] }
            }
            return LinAlg.solve(a, b)?.copyOf(3)
        }

        /** Pusat cahaya paling terang di sekitar (x, y) dalam radius [r]; null bila tidak ada yang menonjol. */
        fun centroid(p: Plane, x: Double, y: Double, r: Int): DoubleArray? {
            val x0 = max(1, (x - r).toInt()); val x1 = min(p.w - 2, (x + r).toInt())
            val y0 = max(1, (y - r).toInt()); val y1 = min(p.h - 2, (y + r).toInt())
            if (x1 - x0 < 4 || y1 - y0 < 4) return null
            val vals = ArrayList<Float>()
            var best = -1f
            var bx = 0
            var by = 0
            for (yy in y0..y1) for (xx in x0..x1) {
                if (hypot(xx - x, yy - y) > r) continue
                var s = 0f
                for (j in -1..1) for (i in -1..1) s += p.data[(yy + j) * p.w + xx + i]
                vals.add(s)
                if (s > best) { best = s; bx = xx; by = yy }
            }
            if (vals.size < 20) return null
            vals.sort()
            val med = vals[vals.size / 2]
            val sig = max(1e-6f, (med - vals[vals.size / 6]))
            if (best - med < 5f * sig) return null
            val cr = max(2, r / 4)
            var sx = 0.0; var sy = 0.0; var sw = 0.0
            for (yy in max(0, by - cr)..min(p.h - 1, by + cr)) for (xx in max(0, bx - cr)..min(p.w - 1, bx + cr)) {
                val w = p.data[yy * p.w + xx] - med / 9f - 0.2f * (best - med) / 9f
                if (w > 0) { sx += w * xx; sy += w * yy; sw += w }
            }
            return if (sw > 0) doubleArrayOf(sx / sw, sy / sw) else null
        }
    }
}
