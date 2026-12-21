package id.ac.itera.astrostack.engine

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Area crop dalam koordinat ternormalisasi 0..1 terhadap gambar asli. */
data class CropRect(val l: Float, val t: Float, val r: Float, val b: Float) {
    val w: Float get() = r - l
    val h: Float get() = b - t
    val isFull: Boolean get() = l <= 0.0005f && t <= 0.0005f && r >= 0.9995f && b >= 0.9995f

    companion object {
        val FULL = CropRect(0f, 0f, 1f, 1f)
        const val MIN = 0.05f
    }
}

/** Sumber gambar yang hanya meneruskan area crop dari sumber aslinya (resolusi penuh). */
class CroppedSource(private val base: ImageSource, private val x0: Int, private val y0: Int, override val w: Int, override val h: Int) : ImageSource {
    override val linear: Boolean get() = base.linear

    override fun readRows(onRow: (y: Int, r: FloatArray, g: FloatArray, b: FloatArray) -> Unit) {
        val r = FloatArray(w); val g = FloatArray(w); val b = FloatArray(w)
        base.readRows { y, rr, gg, bb ->
            if (y >= y0 && y < y0 + h) {
                rr.copyInto(r, 0, x0, x0 + w)
                gg.copyInto(g, 0, x0, x0 + w)
                bb.copyInto(b, 0, x0, x0 + w)
                onRow(y - y0, r, g, b)
            }
        }
    }

    companion object {
        fun of(base: ImageSource, c: CropRect): ImageSource {
            if (c.isFull) return base
            val x0 = (c.l * base.w).roundToInt().coerceIn(0, base.w - 1)
            val y0 = (c.t * base.h).roundToInt().coerceIn(0, base.h - 1)
            val x1 = (c.r * base.w).roundToInt().coerceIn(x0 + 1, base.w)
            val y1 = (c.b * base.h).roundToInt().coerceIn(y0 + 1, base.h)
            return CroppedSource(base, x0, y0, x1 - x0, y1 - y0)
        }
    }
}

object CropMath {
    /**
     * Seret pegangan crop. mode: 0=kiri-atas, 1=kanan-atas, 2=kanan-bawah, 3=kiri-bawah, 4=geser.
     * [aspectN] = lebar/tinggi dalam satuan ternormalisasi (null = bebas).
     */
    fun drag(c: CropRect, mode: Int, dx: Float, dy: Float, aspectN: Float?): CropRect {
        if (mode == 4) {
            val nx = (c.l + dx).coerceIn(0f, 1f - c.w)
            val ny = (c.t + dy).coerceIn(0f, 1f - c.h)
            return CropRect(nx, ny, nx + c.w, ny + c.h)
        }
        // titik jangkar = sudut di seberang pegangan
        val ax = if (mode == 0 || mode == 3) c.r else c.l
        val ay = if (mode == 0 || mode == 1) c.b else c.t
        var mx = (if (mode == 0 || mode == 3) c.l else c.r) + dx
        var my = (if (mode == 0 || mode == 1) c.t else c.b) + dy
        mx = mx.coerceIn(0f, 1f)
        my = my.coerceIn(0f, 1f)
        val sx = if (mx < ax) -1f else 1f
        val sy = if (my < ay) -1f else 1f
        var w = max(CropRect.MIN, kotlin.math.abs(mx - ax))
        var h = max(CropRect.MIN, kotlin.math.abs(my - ay))
        if (aspectN != null) {
            // ikuti sumbu yang paling banyak digeser, lalu muatkan di dalam gambar
            if (kotlin.math.abs(dx) >= kotlin.math.abs(dy) * aspectN) h = w / aspectN else w = h * aspectN
            val maxW = if (sx < 0) ax else 1f - ax
            val maxH = if (sy < 0) ay else 1f - ay
            val k = min(1f, min(maxW / w, maxH / h))
            w *= k; h *= k
        } else {
            w = min(w, if (sx < 0) ax else 1f - ax)
            h = min(h, if (sy < 0) ay else 1f - ay)
        }
        val l = if (sx < 0) ax - w else ax
        val t = if (sy < 0) ay - h else ay
        return CropRect(l, t, l + w, t + h)
    }

    /** Sesuaikan crop ke rasio aspek, sebesar mungkin, berpusat di tengah crop sekarang. */
    fun fitAspect(c: CropRect, aspectN: Float): CropRect {
        var w = c.w
        var h = w / aspectN
        if (h > 1f) { h = 1f; w = h * aspectN }
        if (w > 1f) { w = 1f; h = w / aspectN }
        val cx = ((c.l + c.r) / 2f).coerceIn(w / 2f, 1f - w / 2f)
        val cy = ((c.t + c.b) / 2f).coerceIn(h / 2f, 1f - h / 2f)
        return CropRect(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
    }

    /**
     * Buang tepi kosong hasil alignment (piksel bernilai 0 di semua kanal):
     * kolom/baris dianggap terisi bila < 1% pikselnya kosong.
     */
    fun autoTrim(s: Rgb): CropRect {
        fun empty(i: Int) = s.r[i] <= 0f && s.g[i] <= 0f && s.b[i] <= 0f
        // Pangkas bertahap: tiap langkah, tepi dengan porsi piksel kosong terbesar mundur 1 piksel,
        // sampai keempat tepi bersih (≤ 1% kosong). Menangani tepi miring akibat rotasi alignment.
        var t = 0; var b = s.h - 1; var l = 0; var r = s.w - 1
        fun colFrac(x: Int): Float { var n = 0; for (y in t..b) if (empty(y * s.w + x)) n++; return n / (b - t + 1f) }
        fun rowFrac(y: Int): Float { var n = 0; for (x in l..r) if (empty(y * s.w + x)) n++; return n / (r - l + 1f) }
        while (r - l > 2 && b - t > 2) {
            val fl = colFrac(l); val fr = colFrac(r); val ft = rowFrac(t); val fb = rowFrac(b)
            val m = maxOf(maxOf(fl, fr), maxOf(ft, fb))
            if (m <= 0.01f) break
            when (m) {
                fl -> l++
                fr -> r--
                ft -> t++
                else -> b--
            }
        }
        if (r - l < s.w * CropRect.MIN || b - t < s.h * CropRect.MIN) return CropRect.FULL
        return CropRect(l / s.w.toFloat(), t / s.h.toFloat(), (r + 1) / s.w.toFloat(), (b + 1) / s.h.toFloat())
    }
}
