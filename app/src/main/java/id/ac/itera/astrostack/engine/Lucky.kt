package id.ac.itera.astrostack.engine

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Sumber frame berurutan (video). Nilai RGB 0..1. */
interface FrameStream {
    val w: Int
    val h: Int
    /** Perkiraan jumlah frame (untuk progres); 0 bila tidak diketahui. */
    val frameCountEstimate: Int
    /**
     * Panggil [onFrame] untuk setiap frame ke-[step] (indeks = nomor frame asli).
     * Berhenti bila [onFrame] mengembalikan false. Array boleh dipakai ulang antar-frame.
     */
    fun forEach(step: Int, onFrame: (index: Int, r: FloatArray, g: FloatArray, b: FloatArray) -> Boolean)
}

class LuckyParams(
    /** Persentase frame tertajam yang di-stack. */
    val keepPercent: Float = 25f,
    /** Ukuran kotak titik alignment (piksel); 0 = alignment global saja (planet kecil). */
    val apSize: Int = 64,
    /** Samakan kecerahan antar-frame (auto-exposure kamera HP). */
    val normalize: Boolean = true,
    /** Batas frame yang dianalisis. */
    val maxFrames: Int = 3000
)

class LuckyResult(
    val w: Int, val h: Int,
    val r: FloatArray, val g: FloatArray, val b: FloatArray,
    val used: Int, val analyzed: Int, val apCount: Int
)

/**
 * Lucky imaging seperti AutoStakkert: nilai ketajaman tiap frame, pilih yang terbaik,
 * selaraskan secara global (phase correlation) lalu lokal per titik alignment
 * (pencarian blok + Lucas–Kanade), warp, dan rata-ratakan.
 * Video dibaca tiga kali (analisis, referensi, stacking) agar memori tetap kecil.
 */
class LuckyStacker(
    private val log: (String) -> Unit,
    private val progress: (Float) -> Unit,
    private val check: () -> Unit
) {
    private val thumbMax = 256

    fun run(src: FrameStream, p: LuckyParams): LuckyResult {
        val w = src.w
        val h = src.h
        val est = if (src.frameCountEstimate > 0) min(src.frameCountEstimate, p.maxFrames) else p.maxFrames

        // ---------- Tahap 1: analisis ketajaman + thumbnail ----------
        val dt = max(1, ceil(max(w, h) / thumbMax.toDouble()).toInt())
        val tw = w / dt
        val th = h / dt
        val thumbs = ArrayList<ByteArray>()
        val quality = ArrayList<Double>()
        val frameIdx = ArrayList<Int>()
        val lum = FloatArray(w * h)
        log("Tahap 1/3: menilai ketajaman frame (${w}×$h)…")
        src.forEach(1) { i, r, g, b ->
            check()
            if (frameIdx.size >= p.maxFrames) return@forEach false
            for (k in lum.indices) lum[k] = (r[k] + g[k] + b[k]) / 3f
            quality.add(sharpness(lum, w, h))
            thumbs.add(thumbnail(lum, w, h, dt, tw, th))
            frameIdx.add(i)
            progress(0.3f * min(1f, frameIdx.size / est.toFloat()))
            true
        }
        val n = frameIdx.size
        if (n < 2) throw IllegalStateException("Video terlalu pendek (frame terbaca: $n)")
        val k = (n * p.keepPercent / 100f).roundToInt().coerceIn(min(3, n), n)
        val order = (0 until n).sortedByDescending { quality[it] }
        val selected = order.take(k).toSet()
        val qBest = quality[order[0]]
        val qCut = quality[order[k - 1]]
        log("Frame dianalisis: $n; dipakai $k frame terbaik (${p.keepPercent.roundToInt()}%), " +
                "ketajaman relatif ${"%.0f".format(100 * qCut / qBest)}–100%")

        // ---------- Alignment global (thumbnail, phase correlation) ----------
        val pc = PhaseCorrelator(tw, th)
        var refThumb = toFloat(thumbs[order[0]])
        val shift = Array(n) { DoubleArray(2) }
        fun estimateShifts(ref: FloatArray) {
            pc.setReference(ref)
            for (pos in selected) {
                val s = pc.shift(toFloat(thumbs[pos]))
                shift[pos][0] = s[0]; shift[pos][1] = s[1]
            }
        }
        estimateShifts(refThumb)
        // referensi yang lebih halus: rata-rata 10 frame terbaik yang sudah diselaraskan
        val nAvg = min(10, k)
        val avg = FloatArray(tw * th)
        val cnt = FloatArray(tw * th)
        for (j in 0 until nAvg) {
            val pos = order[j]
            accumulateShifted(toFloat(thumbs[pos]), tw, th, shift[pos][0], shift[pos][1], avg, cnt)
        }
        for (i in avg.indices) avg[i] = if (cnt[i] > 0f) avg[i] / cnt[i] else refThumb[i]
        refThumb = avg
        estimateShifts(refThumb)

        // normalisasi kecerahan (auto-exposure HP)
        val gain = DoubleArray(n) { 1.0 }
        if (p.normalize) for (pos in selected) gain[pos] = gainOf(refThumb, toFloat(thumbs[pos]), tw, th, shift[pos][0], shift[pos][1])
        val maxShift = selected.maxOf { hypot(shift[it][0], shift[it][1]) } * dt
        log("Pergeseran global terbesar: ${maxShift.roundToInt()} px")
        thumbs.clear()

        // ---------- Tahap 2: referensi resolusi penuh ----------
        val nRef = (k / 10).coerceIn(min(3, k), 20)
        val refSet = order.take(nRef).toSet()
        val refLum = FloatArray(w * h)
        val refCnt = FloatArray(w * h)
        log("Tahap 2/3: membuat referensi dari $nRef frame terbaik…")
        var pos2 = 0
        var doneRef = 0
        val lastNeeded2 = refSet.max()
        src.forEach(1) { _, r, g, b ->
            check()
            val pos = pos2++
            if (pos in refSet) {
                val gn = gain[pos].toFloat()
                for (q in lum.indices) lum[q] = (r[q] + g[q] + b[q]) / 3f * gn
                accumulateShifted(lum, w, h, shift[pos][0] * dt, shift[pos][1] * dt, refLum, refCnt)
                doneRef++
                progress(0.3f + 0.1f * doneRef / nRef)
            }
            pos < lastNeeded2
        }
        for (i in refLum.indices) refLum[i] = if (refCnt[i] > 0f) refLum[i] / refCnt[i] else 0f

        // ---------- Titik alignment ----------
        val aps = if (p.apSize > 0) AlignmentPoints.create(refLum, w, h, p.apSize) else null
        log(if (aps == null) "Alignment: global saja"
            else "Alignment multi-titik: ${aps.validCount} titik (kotak ${p.apSize} px)")

        // ---------- Tahap 3: stack ----------
        log("Tahap 3/3: menyelaraskan & menumpuk $k frame…")
        val sr = FloatArray(w * h); val sg = FloatArray(w * h); val sb = FloatArray(w * h)
        val sc = ShortArray(w * h)
        var pos3 = 0
        var done = 0
        val lastNeeded3 = selected.max()
        src.forEach(1) { _, r, g, b ->
            check()
            val pos = pos3++
            if (pos in selected) {
                val gn = gain[pos].toFloat()
                val gx = shift[pos][0] * dt
                val gy = shift[pos][1] * dt
                var field: ShiftField? = null
                if (aps != null) {
                    for (q in lum.indices) lum[q] = (r[q] + g[q] + b[q]) / 3f * gn
                    field = aps.localShifts(refLum, lum, gx, gy)
                }
                warpAccumulate(r, g, b, w, h, gx, gy, field, gn, sr, sg, sb, sc)
                done++
                progress(0.4f + 0.6f * done / k)
            }
            pos < lastNeeded3
        }
        for (i in sr.indices) {
            val c = sc[i].toInt()
            if (c > 0) { sr[i] /= c; sg[i] /= c; sb[i] /= c }
        }
        progress(1f)
        return LuckyResult(w, h, sr, sg, sb, done, n, aps?.validCount ?: 0)
    }

    // ---------------- penilaian ketajaman ----------------

    /** Energi Laplacian (setelah blur ringan) dinormalisasi kecerahan; dihitung pada ±960 px. */
    private fun sharpness(lum: FloatArray, w: Int, h: Int): Double {
        val f = max(1, (max(w, h) / 960.0).roundToInt())
        val qw = w / f
        val qh = h / f
        val a = FloatArray(qw * qh)
        for (y in 0 until qh) for (x in 0 until qw) {
            var s = 0f
            for (yy in 0 until f) for (xx in 0 until f) s += lum[(y * f + yy) * w + x * f + xx]
            a[y * qw + x] = s / (f * f)
        }
        val bl = MaskTools.boxBlur(a, qw, qh, 1)
        var e = 0.0
        var m = 0.0
        for (y in 1 until qh - 1) for (x in 1 until qw - 1) {
            val i = y * qw + x
            val lap = 4 * bl[i] - bl[i - 1] - bl[i + 1] - bl[i - qw] - bl[i + qw]
            e += lap * lap
            m += bl[i]
        }
        val cnt = (qw - 2) * (qh - 2).toDouble()
        val mean = m / cnt
        return (e / cnt) / (mean * mean + 1e-6)
    }

    private fun thumbnail(lum: FloatArray, w: Int, h: Int, dt: Int, tw: Int, th: Int): ByteArray {
        val t = ByteArray(tw * th)
        val inv = 1f / (dt * dt)
        for (y in 0 until th) for (x in 0 until tw) {
            var s = 0f
            for (yy in 0 until dt) {
                val o = (y * dt + yy) * w + x * dt
                for (xx in 0 until dt) s += lum[o + xx]
            }
            t[y * tw + x] = (s * inv * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
        }
        return t
    }

    private fun toFloat(b: ByteArray) = FloatArray(b.size) { (b[it].toInt() and 0xFF) / 255f }

    /** Tambahkan gambar yang digeser: out(x) += img(x + s), hanya di dalam bidang. */
    private fun accumulateShifted(img: FloatArray, w: Int, h: Int, sx: Double, sy: Double, acc: FloatArray, cnt: FloatArray) {
        for (y in 0 until h) for (x in 0 until w) {
            val v = bilinear(img, w, h, x + sx, y + sy)
            if (!v.isNaN()) { acc[y * w + x] += v; cnt[y * w + x] += 1f }
        }
    }

    private fun gainOf(ref: FloatArray, img: FloatArray, w: Int, h: Int, sx: Double, sy: Double): Double {
        var sr = 0.0
        var si = 0.0
        for (y in 0 until h) for (x in 0 until w) {
            val v = bilinear(img, w, h, x + sx, y + sy)
            if (!v.isNaN()) { sr += ref[y * w + x]; si += v }
        }
        return if (si > 1e-6) (sr / si).coerceIn(0.5, 2.0) else 1.0
    }

    private fun warpAccumulate(
        r: FloatArray, g: FloatArray, b: FloatArray, w: Int, h: Int,
        gx: Double, gy: Double, field: ShiftField?, gain: Float,
        sr: FloatArray, sg: FloatArray, sb: FloatArray, sc: ShortArray
    ) {
        val rowDx = FloatArray(field?.nx ?: 0)
        val rowDy = FloatArray(field?.nx ?: 0)
        val maxX = (w - 1).toDouble()
        val maxY = (h - 1).toDouble()
        for (y in 0 until h) {
            field?.row(y, rowDx, rowDy)
            for (x in 0 until w) {
                var sx = x + gx
                var sy = y + gy
                if (field != null) {
                    sx += field.at(x, rowDx)
                    sy += field.at(x, rowDy)
                }
                if (sx < 0.0 || sy < 0.0 || sx > maxX || sy > maxY) continue
                val x0 = sx.toInt()
                val y0 = sy.toInt()
                val x1 = if (x0 < w - 1) x0 + 1 else x0
                val y1 = if (y0 < h - 1) y0 + 1 else y0
                val fx = (sx - x0).toFloat()
                val fy = (sy - y0).toFloat()
                val i00 = y0 * w + x0; val i01 = y0 * w + x1; val i10 = y1 * w + x0; val i11 = y1 * w + x1
                val o = y * w + x
                sr[o] += gain * lerp2(r[i00], r[i01], r[i10], r[i11], fx, fy)
                sg[o] += gain * lerp2(g[i00], g[i01], g[i10], g[i11], fx, fy)
                sb[o] += gain * lerp2(b[i00], b[i01], b[i10], b[i11], fx, fy)
                sc[o] = (sc[o] + 1).toShort()
            }
        }
    }

    private fun lerp2(a: Float, b: Float, c: Float, d: Float, fx: Float, fy: Float): Float {
        val t = a + (b - a) * fx
        val u = c + (d - c) * fx
        return t + (u - t) * fy
    }

    companion object {
        /** Bilinear; NaN di luar bidang. */
        fun bilinear(img: FloatArray, w: Int, h: Int, x: Double, y: Double): Float {
            if (x < 0.0 || y < 0.0 || x > w - 1.0 || y > h - 1.0) return Float.NaN
            val x0 = x.toInt()
            val y0 = y.toInt()
            val x1 = if (x0 < w - 1) x0 + 1 else x0
            val y1 = if (y0 < h - 1) y0 + 1 else y0
            val fx = (x - x0).toFloat()
            val fy = (y - y0).toFloat()
            val a = img[y0 * w + x0] + (img[y0 * w + x1] - img[y0 * w + x0]) * fx
            val b = img[y1 * w + x0] + (img[y1 * w + x1] - img[y1 * w + x0]) * fx
            return a + (b - a) * fy
        }
    }
}

/** Medan pergeseran lokal (sisa setelah global) pada grid titik alignment, diinterpolasi bilinear. */
class ShiftField(
    val nx: Int, val ny: Int,
    private val x0: Float, private val y0: Float, private val step: Float,
    private val dx: FloatArray, private val dy: FloatArray
) {
    /** Interpolasi vertikal untuk baris y → nilai per kolom grid. */
    fun row(y: Int, outDx: FloatArray, outDy: FloatArray) {
        val gy = ((y - y0) / step).coerceIn(0f, (ny - 1).toFloat())
        val j0 = min(gy.toInt(), max(0, ny - 2))
        val j1 = min(j0 + 1, ny - 1)
        val f = gy - j0
        for (i in 0 until nx) {
            outDx[i] = dx[j0 * nx + i] + (dx[j1 * nx + i] - dx[j0 * nx + i]) * f
            outDy[i] = dy[j0 * nx + i] + (dy[j1 * nx + i] - dy[j0 * nx + i]) * f
        }
    }

    fun at(x: Int, row: FloatArray): Float {
        val gx = ((x - x0) / step).coerceIn(0f, (nx - 1).toFloat())
        val i0 = min(gx.toInt(), max(0, nx - 2))
        val i1 = min(i0 + 1, nx - 1)
        return row[i0] + (row[i1] - row[i0]) * (gx - i0)
    }
}

/**
 * Grid titik alignment (AP) di atas referensi. AP hanya dipakai di area berstruktur
 * (permukaan Bulan, piringan planet); area langit kosong mengikuti tetangganya.
 */
class AlignmentPoints private constructor(
    private val w: Int, private val h: Int, private val size: Int,
    private val nx: Int, private val ny: Int, private val x0: Int, private val y0: Int, private val step: Int,
    private val valid: BooleanArray
) {
    val validCount: Int get() = valid.count { it }
    private val search = max(3, size / 10)

    companion object {
        fun create(ref: FloatArray, w: Int, h: Int, size: Int): AlignmentPoints? {
            val step = max(8, size / 2)
            val margin = size / 2 + max(3, size / 10) + 3
            if (w < 2 * margin + 1 || h < 2 * margin + 1) return null
            val x0 = margin
            val y0 = margin
            val nx = (w - 2 * margin) / step + 1
            val ny = (h - 2 * margin) / step + 1
            if (nx < 1 || ny < 1) return null
            // ambang terang: 15% dari persentil-99 referensi
            val sorted = ref.copyOf().also { it.sort() }
            val p99 = sorted[(sorted.size * 0.99).toInt().coerceAtMost(sorted.size - 1)]
            val bright = 0.15f * p99
            val energy = FloatArray(nx * ny)
            val bri = FloatArray(nx * ny)
            val half = size / 2
            for (j in 0 until ny) for (i in 0 until nx) {
                val cx = x0 + i * step
                val cy = y0 + j * step
                var e = 0.0
                var m = 0.0
                var c = 0
                for (y in cy - half + 1 until cy + half - 1 step 2) for (x in cx - half + 1 until cx + half - 1 step 2) {
                    val gxv = ref[y * w + x + 1] - ref[y * w + x - 1]
                    val gyv = ref[(y + 1) * w + x] - ref[(y - 1) * w + x]
                    e += gxv * gxv + gyv * gyv
                    m += ref[y * w + x]
                    c++
                }
                energy[j * nx + i] = (e / max(1, c)).toFloat()
                bri[j * nx + i] = (m / max(1, c)).toFloat()
            }
            val cand = energy.indices.filter { bri[it] > bright }
            if (cand.isEmpty()) return null
            val medE = cand.map { energy[it] }.sorted()[cand.size / 2]
            val valid = BooleanArray(nx * ny) { bri[it] > bright && energy[it] > 0.25f * medE && energy[it] > 1e-7f }
            if (valid.none { it }) return null
            return AlignmentPoints(w, h, size, nx, ny, x0, y0, step, valid)
        }
    }

    /** Pergeseran lokal (sisa setelah global gx, gy) untuk tiap AP → medan bergeser. */
    fun localShifts(ref: FloatArray, img: FloatArray, gx: Double, gy: Double): ShiftField {
        val dx = FloatArray(nx * ny)
        val dy = FloatArray(nx * ny)
        val ok = BooleanArray(nx * ny)
        val half = size / 2
        for (j in 0 until ny) for (i in 0 until nx) {
            val a = j * nx + i
            if (!valid[a]) continue
            val cx = x0 + i * step
            val cy = y0 + j * step
            val r = match(ref, img, cx, cy, half, gx, gy) ?: continue
            dx[a] = r[0]; dy[a] = r[1]; ok[a] = true
        }
        // AP tanpa hasil: isi dari tetangga (iteratif), sisanya 0
        repeat(8) {
            val ndx = dx.copyOf(); val ndy = dy.copyOf(); val nok = ok.copyOf()
            for (j in 0 until ny) for (i in 0 until nx) {
                val a = j * nx + i
                if (ok[a]) continue
                var sx = 0f; var sy = 0f; var c = 0
                for (dj in -1..1) for (di in -1..1) {
                    val ii = i + di; val jj = j + dj
                    if (ii !in 0 until nx || jj !in 0 until ny) continue
                    val b = jj * nx + ii
                    if (ok[b]) { sx += dx[b]; sy += dy[b]; c++ }
                }
                if (c > 0) { ndx[a] = sx / c; ndy[a] = sy / c; nok[a] = true }
            }
            ndx.copyInto(dx); ndy.copyInto(dy); nok.copyInto(ok)
        }
        return ShiftField(nx, ny, x0.toFloat(), y0.toFloat(), step.toFloat(), dx, dy)
    }

    /** Pencarian blok kasar (SAD, ±search) lalu Lucas–Kanade sub-piksel. */
    private fun match(ref: FloatArray, img: FloatArray, cx: Int, cy: Int, half: Int, gx: Double, gy: Double): FloatArray? {
        // Semua koordinat relatif terhadap pusat dibuat genap agar grid langkah-2 cocok persis.
        val s = (search + 1) / 2 * 2                 // jangkauan pencarian (genap)
        val hh = half / 2 * 2                         // setengah kotak (genap)
        val side = hh + s                             // jangkauan patch: -side .. side-2
        val g = side                                  // sampel per sisi (langkah 2)
        val patch = FloatArray(g * g)
        for (j in 0 until g) for (i in 0 until g) {
            val v = LuckyStacker.bilinear(img, w, h, cx - side + 2 * i + gx, cy - side + 2 * j + gy)
            if (v.isNaN()) return null
            patch[j * g + i] = v
        }
        var meanR = 0.0
        var nR = 0
        for (u in -hh until hh step 2) for (t in -hh until hh step 2) { meanR += ref[(cy + u) * w + cx + t]; nR++ }
        meanR /= nR
        var best = Double.MAX_VALUE
        var bx = 0
        var by = 0
        var oy = -s
        while (oy <= s) {
            var ox = -s
            while (ox <= s) {
                var sum = 0.0
                for (u in -hh until hh step 2) {
                    val pj = (u + oy + side) / 2
                    if (pj < 0 || pj >= g) continue
                    for (t in -hh until hh step 2) {
                        val pi = (t + ox + side) / 2
                        if (pi in 0 until g) sum += patch[pj * g + pi]
                    }
                }
                val meanI = sum / nR
                var sad = 0.0
                var valid = true
                loop@ for (u in -hh until hh step 2) {
                    val pj = (u + oy + side) / 2
                    if (pj < 0 || pj >= g) { valid = false; break@loop }
                    for (t in -hh until hh step 2) {
                        val pi = (t + ox + side) / 2
                        if (pi < 0 || pi >= g) { valid = false; break@loop }
                        sad += abs((patch[pj * g + pi] - meanI) - (ref[(cy + u) * w + cx + t] - meanR))
                    }
                }
                if (valid && sad < best) { best = sad; bx = ox; by = oy }
                ox += 2
            }
            oy += 2
        }
        if (best == Double.MAX_VALUE) return null
        // Lucas–Kanade: gradien referensi, iterasi pada frame
        var h11 = 0.0; var h12 = 0.0; var h22 = 0.0
        for (y in cy - half until cy + half) for (x in cx - half until cx + half) {
            val ix = (ref[y * w + x + 1] - ref[y * w + x - 1]) * 0.5
            val iy = (ref[(y + 1) * w + x] - ref[(y - 1) * w + x]) * 0.5
            h11 += ix * ix; h12 += ix * iy; h22 += iy * iy
        }
        val det = h11 * h22 - h12 * h12
        if (det < 1e-12) return floatArrayOf(bx.toFloat(), by.toFloat())
        var dx = bx.toDouble()
        var dy = by.toDouble()
        val count = (2 * half) * (2 * half)
        for (it in 0 until 6) {
            var meanI = 0.0
            var bad = false
            for (y in cy - half until cy + half) for (x in cx - half until cx + half) {
                val v = LuckyStacker.bilinear(img, w, h, x + gx + dx, y + gy + dy)
                if (v.isNaN()) { bad = true } else meanI += v
            }
            if (bad) break
            meanI /= count
            var meanRf = 0.0
            for (y in cy - half until cy + half) for (x in cx - half until cx + half) meanRf += ref[y * w + x]
            meanRf /= count
            var b1 = 0.0; var b2 = 0.0
            for (y in cy - half until cy + half) for (x in cx - half until cx + half) {
                val v = LuckyStacker.bilinear(img, w, h, x + gx + dx, y + gy + dy)
                val e = (v - meanI) - (ref[y * w + x] - meanRf)
                val ix = (ref[y * w + x + 1] - ref[y * w + x - 1]) * 0.5
                val iy = (ref[(y + 1) * w + x] - ref[(y - 1) * w + x]) * 0.5
                b1 += ix * e; b2 += iy * e
            }
            val ddx = -(h22 * b1 - h12 * b2) / det
            val ddy = -(-h12 * b1 + h11 * b2) / det
            dx += ddx.coerceIn(-1.0, 1.0)
            dy += ddy.coerceIn(-1.0, 1.0)
            if (abs(ddx) < 0.01 && abs(ddy) < 0.01) break
        }
        if (abs(dx) > search + 2 || abs(dy) > search + 2) return null
        return floatArrayOf(dx.toFloat(), dy.toFloat())
    }
}

/** Phase correlation 2D (FFT) untuk pergeseran global thumbnail. Pergeseran s: frame(x + s) ≈ referensi(x). */
class PhaseCorrelator(private val w: Int, private val h: Int) {
    private val n: Int = run { var m = 1; while (m < max(w, h)) m = m shl 1; m }
    private val refRe = DoubleArray(n * n)
    private val refIm = DoubleArray(n * n)
    private val win = DoubleArray(w * h) { i ->
        val x = i % w; val y = i / w
        (0.5 - 0.5 * cos(2 * Math.PI * x / (w - 1))) * (0.5 - 0.5 * cos(2 * Math.PI * y / (h - 1)))
    }
    private val fft = Fft(n)

    fun setReference(ref: FloatArray) {
        load(ref, refRe, refIm)
        fft.fft2(refRe, refIm, false)
    }

    fun shift(img: FloatArray): DoubleArray {
        val re = DoubleArray(n * n)
        val im = DoubleArray(n * n)
        load(img, re, im)
        fft.fft2(re, im, false)
        // R = F_img · conj(F_ref) / |…|  → puncak di pergeseran isi frame terhadap referensi
        for (i in re.indices) {
            val a = re[i]; val b = im[i]; val c = refRe[i]; val d = -refIm[i]
            val pr = a * c - b * d
            val pi = a * d + b * c
            val m = sqrt(pr * pr + pi * pi) + 1e-12
            re[i] = pr / m; im[i] = pi / m
        }
        fft.fft2(re, im, true)
        var bi = 0
        for (i in re.indices) if (re[i] > re[bi]) bi = i
        val px = bi % n
        val py = bi / n
        fun at(x: Int, y: Int) = re[((y + n) % n) * n + (x + n) % n]
        val c0 = at(px, py)
        val sx = parabola(at(px - 1, py), c0, at(px + 1, py))
        val sy = parabola(at(px, py - 1), c0, at(px, py + 1))
        var dx = px + sx
        var dy = py + sy
        if (dx > n / 2) dx -= n
        if (dy > n / 2) dy -= n
        return doubleArrayOf(dx, dy)
    }

    private fun parabola(a: Double, b: Double, c: Double): Double {
        val d = a - 2 * b + c
        return if (abs(d) < 1e-12) 0.0 else (0.5 * (a - c) / d).coerceIn(-0.5, 0.5)
    }

    private fun load(img: FloatArray, re: DoubleArray, im: DoubleArray) {
        java.util.Arrays.fill(re, 0.0)
        java.util.Arrays.fill(im, 0.0)
        var mean = 0.0
        for (v in img) mean += v
        mean /= img.size
        for (y in 0 until h) for (x in 0 until w) re[y * n + x] = (img[y * w + x] - mean) * win[y * w + x]
    }
}

/** FFT radix-2 kompleks, ukuran n×n. */
class Fft(private val n: Int) {
    private val levels = Integer.numberOfTrailingZeros(n)
    private val cosT = DoubleArray(n / 2) { cos(2 * Math.PI * it / n) }
    private val sinT = DoubleArray(n / 2) { sin(2 * Math.PI * it / n) }
    private val rev = IntArray(n) { Integer.reverse(it) ushr (32 - levels) }

    fun fft1(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var size = 2
        while (size <= n) {
            val halfs = size / 2
            val step = n / size
            var i = 0
            while (i < n) {
                var k = 0
                for (j in i until i + halfs) {
                    val c = cosT[k]
                    val s = if (inverse) sinT[k] else -sinT[k]
                    val l = j + halfs
                    val tr = re[l] * c - im[l] * s
                    val ti = re[l] * s + im[l] * c
                    re[l] = re[j] - tr; im[l] = im[j] - ti
                    re[j] += tr; im[j] += ti
                    k += step
                }
                i += size
            }
            size *= 2
        }
        if (inverse) for (i in 0 until n) { re[i] /= n; im[i] /= n }
    }

    fun fft2(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val tr = DoubleArray(n)
        val ti = DoubleArray(n)
        for (y in 0 until n) {
            System.arraycopy(re, y * n, tr, 0, n); System.arraycopy(im, y * n, ti, 0, n)
            fft1(tr, ti, inverse)
            System.arraycopy(tr, 0, re, y * n, n); System.arraycopy(ti, 0, im, y * n, n)
        }
        for (x in 0 until n) {
            for (y in 0 until n) { tr[y] = re[y * n + x]; ti[y] = im[y * n + x] }
            fft1(tr, ti, inverse)
            for (y in 0 until n) { re[y * n + x] = tr[y]; im[y * n + x] = ti[y] }
        }
    }
}
