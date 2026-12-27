package id.ac.itera.astrostack.engine

import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** FULL = resolusi penuh (komet), VIDEO = cukup seukuran video, SMALL = kecil (mengukur kecerahan). */
enum class PhotoSize { FULL, VIDEO, SMALL }

/** Satu foto sumber: [time] = waktu ambil (ms), null bila tidak diketahui. */
class TimelapsePhoto(val name: String, val time: Long?)

/**
 * Menyusun frame video dari sekumpulan foto yang sudah terurut waktu. Foto dimuat satu per satu,
 * jadi memori tidak bergantung pada jumlah foto.
 */
class TimelapseMaker(
    private val photos: List<TimelapsePhoto>,
    /** Muat foto ke-i dengan ukuran yang diminta. */
    private val load: (i: Int, size: PhotoSize) -> Packed,
    private val log: (String) -> Unit,
    private val progress: (Float) -> Unit,
    private val check: () -> Unit
) {
    /**
     * @param marks komet: posisi (u, v 0..1) di foto pertama dan terakhir
     */
    fun run(p: TimelapseParams, w: Int, h: Int, marks: Pair<FloatArray, FloatArray>?, sink: FrameSink) {
        require(photos.size >= 2) { "Minimal 2 foto" }
        if (p.mode == TimelapseMode.COMET) comet(p, w, h, marks ?: error("Tandai dulu posisi komet"), sink)
        else plain(p, w, h, sink)
        progress(1f)
    }

    private inner class Emitter(val p: TimelapseParams, val sink: FrameSink, size: Int) {
        private var prev: IntArray? = null
        private val buf = IntArray(size)

        fun emit(px: IntArray) {
            val a = prev
            for (k in 1..p.framesPerPhoto) {
                check()
                if (a != null && p.crossfade && k < p.framesPerPhoto) {
                    TimelapseMath.mix(a, px, k / p.framesPerPhoto.toFloat(), buf)
                    sink.add(buf)
                } else sink.add(px)
            }
            if (a == null) prev = px.copyOf() else px.copyInto(a)
        }

        fun finish() {
            val a = prev ?: return
            repeat((p.holdSeconds * p.fps).roundToInt()) { check(); sink.add(a) }
        }
    }

    private fun solve(d: Deflicker, p: TimelapseParams): Map<Int, LevelFix> {
        val m = d.solve()
        val where = if (p.deflickerArea == null) "seluruh foto" else "kotak acuan"
        log(if (m.isEmpty()) String.format(Locale.US, "Perataan kecerahan (%s): kedipan %.2f%%, sudah rata, tidak diubah", where, d.before * 100)
        else String.format(Locale.US, "Perataan kecerahan (%s): kedipan %.2f%% → %.2f%%", where, d.before * 100, d.after * 100))
        return m
    }

    /** Timelapse biasa dan star trail. */
    private fun plain(p: TimelapseParams, w: Int, h: Int, sink: FrameSink) {
        val out = IntArray(w * h)
        val e = Emitter(p, sink, w * h)
        val trail = if (p.mode == TimelapseMode.STARTRAIL) TrailAccumulator(w * h, p.trailKeep) else null
        val shown = if (trail != null) IntArray(w * h) else out
        // tahap ukur: semua foto dibaca kecil dulu, supaya koreksi tahu kecerahan sebelum DAN sesudahnya
        var fix: Map<Int, LevelFix> = emptyMap()
        val start = if (p.deflicker) 0.35f else 0f
        if (p.deflicker) {
            log("Mengukur kecerahan semua foto…")
            val d = Deflicker(p.deflickerArea, p.deflickerSigma)
            var r0 = 0f
            for (i in photos.indices) {
                check()
                // foto yang gagal dibaca akan dilaporkan pada tahap berikutnya
                val s = try { load(i, PhotoSize.SMALL) } catch (e: Exception) {
                    if (e is kotlin.coroutines.cancellation.CancellationException) throw e
                    null
                }
                if (s != null) {
                    val r = s.w / s.h.toFloat()
                    if (r0 == 0f) r0 = r
                    if (kotlin.math.abs(r / r0 - 1f) <= 0.02f) d.measure(i, s)
                }
                progress(start * (i + 1) / photos.size)
            }
            fix = solve(d, p)
        }
        var skipped = 0
        var ratio = 0f
        for (i in photos.indices) {
            check()
            val src = tryLoad(i, PhotoSize.VIDEO)
            val r = src?.let { it.w / it.h.toFloat() } ?: 0f
            if (src != null && ratio == 0f) ratio = r
            if (src == null || kotlin.math.abs(r / ratio - 1f) > 0.02f) {
                if (src != null) log("${photos[i].name}: rasio/orientasi berbeda, dilewati")
                skipped++
                continue
            }
            val s = min(src.w / w.toDouble(), src.h / h.toDouble())
            TimelapseMath.sample(src, Similarity.IDENTITY, src.w / 2.0, src.h / 2.0, s, w, h, out)
            fix[i]?.apply(out, w)
            trail?.add(out, shown)
            e.emit(shown)
            progress(start + (1f - start) * (i + 1f) / photos.size)
        }
        if (photos.size - skipped < 2) throw IllegalStateException("Foto yang bisa dipakai kurang dari 2")
        e.finish()
        log("Foto dipakai: ${photos.size - skipped}/${photos.size}")
    }

    private fun tryLoad(i: Int, size: PhotoSize): Packed? = try {
        load(i, size)
    } catch (e: Exception) {
        if (e is kotlin.coroutines.cancellation.CancellationException) throw e
        log("${photos[i].name}: gagal dibaca (${e.message}), dilewati")
        null
    }

    /** Luminans kira-kira linear tanpa hot pixel, untuk deteksi bintang & komet. */
    private fun lum(s: Packed): Plane {
        val lut = FloatArray(256) { Math.pow(it / 255.0, 2.2).toFloat() / 3f }
        val d = FloatArray(s.w * s.h) {
            val v = s.px[it]
            lut[(v shr 16) and 255] + lut[(v shr 8) and 255] + lut[v and 255]
        }
        return Plane(s.w, s.h, StarDetector.despike(d, s.w, s.h))
    }

    private fun comet(p: TimelapseParams, w: Int, h: Int, marks: Pair<FloatArray, FloatArray>, sink: FrameSink) {
        val n = photos.size
        // ---- waktu ternormalisasi ----
        val times = photos.map { it.time }
        val t0 = times.first()
        val t1 = times.last()
        val timed = times.all { it != null } && t1 != t0
        val t = DoubleArray(n) { if (timed) (times[it]!! - t0!!).toDouble() / (t1!! - t0) else it / (n - 1.0) }
        if (!timed) log("Waktu ambil tidak lengkap; jarak antar-foto dianggap sama")

        // ---- bintang tiap foto ----
        log("Tahap 1/2: menyelaraskan bintang dan melacak komet…")
        val refI = n / 2
        var first: Plane? = lum(load(0, PhotoSize.FULL))
        val iw = first!!.w
        val ih = first.h
        val tol0 = max(2.0, iw / 800.0)
        var last: Plane? = lum(load(n - 1, PhotoSize.FULL))
        require(last!!.w == iw && last.h == ih) { "ukuran foto pertama dan terakhir berbeda" }
        val (bin, _) = DistortionRefiner.chooseDetectionBin(first, last, 1f, tol0)
        val tol = tol0 * bin
        val stars = arrayOfNulls<List<Star>>(n)
        val r = max(6, (iw * 0.01f).roundToInt())
        val guess0 = doubleArrayOf(marks.first[0] * iw - 0.5, marks.first[1] * ih - 0.5)
        val guess1 = doubleArrayOf(marks.second[0] * iw - 0.5, marks.second[1] * ih - 0.5)
        stars[0] = StarDetector.detectBinned(first, bin, 4000)
        stars[n - 1] = StarDetector.detectBinned(last, bin, 4000)
        // lepaskan agar memori tidak menahan dua foto penuh
        first = null
        last = null
        val ref = stars[refI] ?: StarDetector.detectBinned(lum(load(refI, PhotoSize.FULL)), bin, 4000)
        val refField = DistortionRefiner.spread(ref, iw, ih, 700)

        fun solve(s: List<Star>): StarTransform? {
            val a = Aligner.align(ref.take(80), s.take(80), tol) ?: return null
            return DistortionRefiner.refine(refField, DistortionRefiner.spread(s, iw, ih, 700), a.first, iw, ih, tol).transform
        }
        val tf = arrayOfNulls<StarTransform>(n)
        tf[refI] = Similarity.IDENTITY
        if (refI != 0) tf[0] = solve(stars[0]!!)
        if (refI != n - 1) tf[n - 1] = solve(stars[n - 1]!!)
        val aligned = tf[0] != null && tf[n - 1] != null
        if (!aligned) log("Bintang tidak bisa diselaraskan (terlalu sedikit atau foto tidak tumpang tindih). Video hanya mengunci pada komet.")
        val start = if (aligned) inverse(tf[0]!!, guess0) else guess0
        val end = if (aligned) inverse(tf[n - 1]!!, guess1) else guess1

        // ---- posisi komet di tiap foto ----
        val pts = arrayOfNulls<DoubleArray>(n)
        val flick = if (p.deflicker) Deflicker(p.deflickerArea, p.deflickerSigma) else null
        val usable = BooleanArray(n)
        for (i in 0 until n) {
            check()
            val l = tryLoad(i, PhotoSize.FULL)?.let {
                if (it.w == iw && it.h == ih) flick?.measure(i, it)
                lum(it)
            }
            if (l == null || l.w != iw || l.h != ih) { if (l != null) log("${photos[i].name}: ukuran berbeda, dilewati"); continue }
            if (aligned && tf[i] == null) tf[i] = solve(StarDetector.detectBinned(l, bin, 4000))
            if (aligned && tf[i] == null) { log("${photos[i].name}: gagal diselaraskan, dilewati"); continue }
            if (!aligned) tf[i] = Similarity.IDENTITY
            usable[i] = true
            val gx = start[0] + (end[0] - start[0]) * t[i]
            val gy = start[1] + (end[1] - start[1]) * t[i]
            val m = tf[i]!!
            val c = if (!p.autoTrack) null else CometTrack.centroid(l, m.mapX(gx, gy), m.mapY(gx, gy), r)
            pts[i] = c?.let { if (aligned) inverse(m, it) else it }
            progress(0.5f * (i + 1) / n)
        }
        val count = usable.count { it }
        if (count < 2) throw IllegalStateException("Foto yang bisa dipakai kurang dari 2")
        val track = CometTrack.fit(t, pts.toList(), start, end, curved = !aligned)
        val move = kotlin.math.hypot(track.x(1.0) - track.x(0.0), track.y(1.0) - track.y(0.0))
        if (!p.autoTrack) log("Pelacakan otomatis mati: garis lurus antara dua tanda Anda")
        else log(String.format(Locale.US, "Komet terlacak di %d/%d foto, bergerak %.0f px terhadap %s, galat %.1f px",
            track.used, n, move, if (aligned) "bintang" else "bingkai foto", track.rms))
        if (p.autoTrack && track.used < 3) log("Peringatan: komet terlalu redup untuk dilacak; memakai garis lurus antara dua tanda Anda.")

        if (p.autoTrack && track.used >= 3 && track.rms > max(3.0, r / 4.0))
            log("Peringatan: lintasan komet tidak konsisten. Periksa kedua tanda komet, atau matikan pelacakan otomatis.")

        // ---- susun video ----
        val fix = flick?.let { solve(it, p) } ?: emptyMap()
        log("Tahap 2/2: menyusun video…")
        val follow = p.follow || !aligned
        val scale = min(iw / w.toDouble(), ih / h.toDouble()) / p.zoom.coerceAtLeast(1f)
        val mx = (track.x(0.0) + track.x(1.0)) / 2 + 0.5
        val my = (track.y(0.0) + track.y(1.0)) / 2 + 0.5
        // bidikan diam: pusatkan pada lintasan komet, tetapi jangan keluar dari bingkai foto
        val hw = min(iw / 2.0, w * scale / 2)
        val hh = min(ih / 2.0, h * scale / 2)
        val out = IntArray(w * h)
        val e = Emitter(p, sink, w * h)
        for (i in 0 until n) {
            check()
            if (!usable[i]) continue
            val src = tryLoad(i, PhotoSize.FULL) ?: continue
            val cx = if (follow) track.x(t[i]) + 0.5 else mx.coerceIn(hw, iw - hw)
            val cy = if (follow) track.y(t[i]) + 0.5 else my.coerceIn(hh, ih - hh)
            TimelapseMath.sample(src, tf[i]!!, cx, cy, scale, w, h, out)
            fix[i]?.apply(out, w)
            e.emit(out)
            progress(0.5f + 0.5f * (i + 1) / n)
        }
        e.finish()
        log("Foto dipakai: $count/$n")
    }

    /** Balikkan transformasi referensi → foto secara numerik. */
    private fun inverse(t: StarTransform, p: DoubleArray): DoubleArray {
        var x = p[0]
        var y = p[1]
        // tebakan awal dari pendekatan afin lokal, lalu iterasi Newton
        repeat(12) {
            val fx = t.mapX(x, y) - p[0]
            val fy = t.mapY(x, y) - p[1]
            val a = t.mapX(x + 1, y) - t.mapX(x, y)
            val b = t.mapX(x, y + 1) - t.mapX(x, y)
            val c = t.mapY(x + 1, y) - t.mapY(x, y)
            val d = t.mapY(x, y + 1) - t.mapY(x, y)
            val det = a * d - b * c
            if (kotlin.math.abs(det) < 1e-9) return doubleArrayOf(x, y)
            x -= (d * fx - b * fy) / det
            y -= (a * fy - c * fx) / det
        }
        return doubleArrayOf(x, y)
    }
}
