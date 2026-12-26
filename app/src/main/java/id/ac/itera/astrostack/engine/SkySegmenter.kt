package id.ac.itera.astrostack.engine

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Pemisah langit / latar depan otomatis untuk foto malam.
 *
 *  1. Patokan langit = sekitar bintang yang terbukti bergerak mengikuti langit (hasil registrasi).
 *     Patokan latar depan = sisi gambar yang paling jauh dari bintang mana pun. Karena memakai bintang,
 *     arah foto (tegak/mendatar) tidak berpengaruh.
 *  2. Kecerahan rata-rata langit dan latar depan dihitung LOKAL, lalu tiap piksel masuk ke kelas yang
 *     lebih dekat; diulang dengan jendela makin kecil. Gradien polusi cahaya jadi tidak mengganggu,
 *     dan siluet hitam maupun latar depan yang diterangi sama-sama tertangani.
 *  3. Tepi dihaluskan di resolusi penuh dari proporsi campuran langit/latar depan tiap piksel,
 *     sehingga daun dan ranting ikut terpotong rapi.
 */
object SkySegmenter {
    /** [alpha]: 1 = langit, 0 = latar depan. [fine]: sama, tetapi celah daun sekecil apa pun ikut dianggap langit
     *  (dipakai bila latar depan diganti foto lain, supaya langit foto itu tidak mengintip dari celah).
     *  [contrast] = beda kecerahan dua kelas dalam satuan sigma noise. */
    class Result(val alpha: FloatArray, val fine: FloatArray, val w: Int, val h: Int, val found: Boolean, val contrast: Float)

    /**
     * @param lum luminans rata-rata TANPA alignment (latar depan tajam, noise rendah)
     * @param stars bintang yang sudah terverifikasi, koordinat piksel [lum]
     */
    fun segment(lum: FloatArray, w: Int, h: Int, stars: List<Star>): Result {
        val allSky = { val one = FloatArray(w * h) { 1f }; Result(one, one, w, h, false, 0f) }
        if (stars.size < 5) return allSky()
        val f = max(1, ceil(max(w, h) / 1100.0).toInt())
        val c = StarDetector.bin(Plane(w, h, StarDetector.despike(lum, w, h)), f)
        val cw = c.w
        val ch = c.h
        val n = cw * ch
        val dist = distance(stars, f, cw, ch)

        val side = groundSide(dist, cw, ch) ?: return allSky()
        val v = MaskTools.boxBlur(c.data, cw, ch, 1)
        val sigma = noise(c.data, v)

        val near = 0.025f * cw
        val sky = FloatArray(n) { if (dist[it] < near) 1f else 0f }
        val gnd = FloatArray(n) { if (side(it % cw, it / cw) && dist[it] > near) 1f else 0f }
        // Sekitar bintang selalu ikut menentukan kecerahan langit setempat, supaya langit yang gelap
        // (jauh dari polusi cahaya) tidak tertukar dengan darat yang sama-sama gelap.
        val seed = sky.copyOf()
        var ms = localMean(v, seed, cw, ch, cw / 14)
        var mf = localMean(v, gnd, cw, ch, cw / 5)
        val ms0 = ms                 // langit menurut sekitar bintang saja
        val mf0 = mf                 // latar depan menurut sisi darat saja
        val label = BooleanArray(n)
        for (r in intArrayOf(cw / 14, cw / 14, cw / 14, cw / 18, cw / 18, cw / 18)) {
            for (i in 0 until n) label[i] = abs(v[i] - ms[i]) < abs(v[i] - mf[i])
            for (i in 0 until n) {
                sky[i] = if (label[i]) 1f else 0.3f * seed[i]
                gnd[i] = if (label[i] || dist[i] < near) 0f else 1f
            }
            ms = localMean(v, sky, cw, ch, max(4, r))
            mf = localMean(v, gnd, cw, ch, max(4, 2 * r))
        }
        var sep = 0.0
        for (i in 0 until n) sep += abs(ms[i] - mf[i])
        val contrast = (sep / n / sigma).toFloat()
        cleanup(label, v, ms, dist, cw, ch)
        dropDarkSky(label, v, ms, ms0, mf0, side, cw, ch)
        cleanup(label, v, ms, dist, cw, ch)
        if (label.count { !it } < n / 200) return allSky()

        // ---- tepi resolusi penuh ----
        val lf = MaskTools.boxBlur(lum, w, h, 1)
        val hard = FloatArray(n) { if (label[it]) 1f else 0f }
        val soft = MaskTools.boxBlur(hard, cw, ch, 2)
        val out = FloatArray(w * h)
        val fine = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val u = (x + 0.5f) / (cw * f)
            val t = (y + 0.5f) / (ch * f)
            val s = MaskTools.sample(soft, cw, ch, u, t)
            if (s > 0.98f) { out[i] = 1f; fine[i] = 1f; continue }
            val b = MaskTools.sample(mf, cw, ch, u, t)
            val d = MaskTools.sample(ms, cw, ch, u, t) - b
            val a = smooth(0.3f, 0.7f, if (abs(d) < 1e-7f) s else (lf[i] - b) / d)
            out[i] = if (s < 0.02f) 0f else a
            fine[i] = if (d > 0f) a else out[i]      // hanya untuk siluet (darat lebih gelap dari langit)
        }
        return Result(out, fine, w, h, true, contrast)
    }

    /**
     * Bintang di frame referensi yang juga ditemukan di posisi semestinya pada sebagian besar frame lain.
     * Lampu, celah daun, dan benda darat tidak ikut bergerak bersama langit sehingga tersaring.
     */
    fun verifiedStars(stars: List<List<Star>?>, tf: List<StarTransform?>, ref: Int, w: Int, h: Int): List<Star> {
        val base = stars[ref] ?: return emptyList()
        val tol = max(2.0, w / 800.0)
        // cukup beberapa frame dengan pergeseran terbesar: di sana benda diam paling jelas berbeda
        val cx = w / 2.0
        val cy = h / 2.0
        val others = tf.indices.filter { it != ref && tf[it] != null && stars[it] != null }
            .sortedByDescending { kotlin.math.hypot(tf[it]!!.mapX(cx, cy) - cx, tf[it]!!.mapY(cx, cy) - cy) }.take(8)
        if (others.isEmpty()) return emptyList()
        val moved = match(base, stars, tf, others, w, h, tol, needMotion = true)
        // sesi sangat pendek: bintang belum cukup bergeser, cukup pastikan muncul lagi di frame lain
        return if (moved.size >= 8) moved else match(base, stars, tf, others, w, h, tol, needMotion = false)
    }

    private fun match(
        base: List<Star>, stars: List<List<Star>?>, tf: List<StarTransform?>, others: List<Int>,
        w: Int, h: Int, tol: Double, needMotion: Boolean
    ): List<Star> =
        base.filter { s ->
            var hit = 0
            var seen = 0
            for (k in others) {
                val x = tf[k]!!.mapX(s.x.toDouble(), s.y.toDouble())
                val y = tf[k]!!.mapY(s.x.toDouble(), s.y.toDouble())
                if (x < 0 || y < 0 || x >= w || y >= h) continue
                if (needMotion && kotlin.math.hypot(x - s.x, y - s.y) < 2.5 * tol) continue     // belum cukup bergeser untuk dinilai
                seen++
                if (stars[k]!!.any { abs(it.x - x) < tol && abs(it.y - y) < tol }) hit++
            }
            seen >= 1 && hit * 2 >= seen
        }

    /** Pilih sisi (kiri/kanan/atas/bawah) yang rata-rata paling jauh dari bintang; null = bintang di semua sisi. */
    private fun groundSide(dist: FloatArray, w: Int, h: Int): ((Int, Int) -> Boolean)? {
        val bw = max(2, w / 14)
        val bh = max(2, h / 14)
        val sides = listOf<(Int, Int) -> Boolean>(
            { _, y -> y >= h - bh }, { _, y -> y < bh }, { x, _ -> x < bw }, { x, _ -> x >= w - bw }
        )
        val score = sides.map { s ->
            var a = 0.0
            var k = 0
            for (y in 0 until h) for (x in 0 until w) if (s(x, y)) { a += dist[y * w + x]; k++ }
            a / k
        }
        val best = score.indices.maxByOrNull { score[it] } ?: return null
        return if (score[best] < 0.07 * max(w, h)) null else sides[best]
    }

    /** Jarak (perkiraan chamfer) ke bintang terdekat, dalam piksel grid kasar. */
    private fun distance(stars: List<Star>, f: Int, w: Int, h: Int): FloatArray {
        val d = FloatArray(w * h) { 1e6f }
        for (s in stars) {
            val x = (s.x / f).toInt().coerceIn(0, w - 1)
            val y = (s.y / f).toInt().coerceIn(0, h - 1)
            d[y * w + x] = 0f
        }
        val g = 1.4142f
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            var m = d[i]
            if (x > 0) m = min(m, d[i - 1] + 1f)
            if (y > 0) {
                m = min(m, d[i - w] + 1f)
                if (x > 0) m = min(m, d[i - w - 1] + g)
                if (x < w - 1) m = min(m, d[i - w + 1] + g)
            }
            d[i] = m
        }
        for (y in h - 1 downTo 0) for (x in w - 1 downTo 0) {
            val i = y * w + x
            var m = d[i]
            if (x < w - 1) m = min(m, d[i + 1] + 1f)
            if (y < h - 1) {
                m = min(m, d[i + w] + 1f)
                if (x > 0) m = min(m, d[i + w - 1] + g)
                if (x < w - 1) m = min(m, d[i + w + 1] + g)
            }
            d[i] = m
        }
        return d
    }

    /** Rata-rata lokal nilai di dalam [mask]; bila lokal kosong, memakai jendela lebih besar lalu rata-rata global. */
    private fun localMean(v: FloatArray, mask: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        // batasi nilai ekstrem (lampu, bintang terang) agar tidak menarik rata-rata
        var s = 0.0
        var k = 0.0
        for (i in v.indices) { s += v[i] * mask[i]; k += mask[i] }
        val global = if (k > 0) (s / k).toFloat() else 0f
        val num = FloatArray(v.size) { min(v[it], 4f * max(global, 1e-6f)) * mask[it] }
        val a1 = blur2(num, w, h, r); val b1 = blur2(mask, w, h, r)
        val r2 = min(3 * r, min(w, h) / 3)
        val a2 = blur2(num, w, h, r2); val b2 = blur2(mask, w, h, r2)
        return FloatArray(v.size) {
            (a1[it] + 0.02f * a2[it] + 1e-5f * global) / (b1[it] + 0.02f * b2[it] + 1e-5f)
        }
    }

    private fun blur2(a: FloatArray, w: Int, h: Int, r: Int) = MaskTools.boxBlur(MaskTools.boxBlur(a, w, h, r), w, h, r)

    private fun noise(raw: FloatArray, sm: FloatArray): Float =
        max(1e-7f, StarDetector.robustStats(FloatArray(raw.size) { raw[it] - sm[it] }).second / 2f)

    /**
     * Rapikan: bercak latar depan kecil yang melayang di langit → langit; celah "langit" yang terpisah
     * dari langit utama hanya dipertahankan bila cukup luas atau berisi bintang, dan bukan lampu. Celah kecil
     * tanpa bintang lebih aman dibekukan: isinya tetap cahaya langit yang sama, tetapi tidak bisa tersapu.
     */
    private fun cleanup(label: BooleanArray, v: FloatArray, ms: FloatArray, dist: FloatArray, w: Int, h: Int) {
        val n = w * h
        val id = IntArray(n)
        val stack = IntArray(n)
        var next = 0
        val minGap = max(20, n / 2500)
        val minFg = max(12, n / 12000)      // bercak lebih kecil dari ini diperiksa: noise atau daun sungguhan?
        for (st in 0 until n) {
            if (id[st] != 0) continue
            next++
            val lab = label[st]
            var sp = 0
            var head = 0
            stack[sp++] = st
            id[st] = next
            var bright = 0.0
            var border = false
            var star = false
            while (head < sp) {
                val i = stack[head++]
                val x = i % w
                val y = i / w
                if (dist[i] == 0f) star = true
                bright += v[i] / max(1e-7f, ms[i])
                if (x == 0 || y == 0 || x == w - 1 || y == h - 1) border = true
                if (x > 0 && id[i - 1] == 0 && label[i - 1] == lab) { id[i - 1] = next; stack[sp++] = i - 1 }
                if (x < w - 1 && id[i + 1] == 0 && label[i + 1] == lab) { id[i + 1] = next; stack[sp++] = i + 1 }
                if (y > 0 && id[i - w] == 0 && label[i - w] == lab) { id[i - w] = next; stack[sp++] = i - w }
                if (y < h - 1 && id[i + w] == 0 && label[i + w] == lab) { id[i + w] = next; stack[sp++] = i + w }
            }
            val flip = if (lab) (sp < minGap && !star) || (sp < n / 200 && bright / sp > 1.8)
                       else !border && (sp < 5 || (sp < minFg && bright / sp > 0.75))
            if (flip) for (q in 0 until sp) label[stack[q]] = !lab
        }
    }

    /**
     * Pojok langit yang gelap karena vignetting bisa segelap darat. Area "latar depan" yang tidak tersambung
     * ke sisi darat dan kecerahannya lebih mirip langit di sekitar bintang terdekat dikembalikan ke langit.
     */
    private fun dropDarkSky(
        label: BooleanArray, v: FloatArray, ms: FloatArray, ms0: FloatArray, mf0: FloatArray,
        side: (Int, Int) -> Boolean, w: Int, h: Int
    ) {
        val n = w * h
        val seen = BooleanArray(n)
        val q = IntArray(n)
        for (st in 0 until n) {
            if (seen[st] || label[st]) continue
            var sp = 0
            var head = 0
            q[sp++] = st
            seen[st] = true
            var grounded = false
            var edge = false
            var t = 0.0
            var rel = 0.0
            while (head < sp) {
                val i = q[head++]
                val x = i % w
                val y = i / w
                if (side(x, y)) grounded = true
                if (x == 0 || y == 0 || x == w - 1 || y == h - 1) edge = true
                rel += v[i] / max(1e-7f, ms[i])
                val d = ms0[i] - mf0[i]
                t += if (abs(d) < 1e-7f) 1.0 else ((v[i] - mf0[i]) / d).toDouble().coerceIn(-1.0, 2.0)
                if (x > 0 && !seen[i - 1] && !label[i - 1]) { seen[i - 1] = true; q[sp++] = i - 1 }
                if (x < w - 1 && !seen[i + 1] && !label[i + 1]) { seen[i + 1] = true; q[sp++] = i + 1 }
                if (y > 0 && !seen[i - w] && !label[i - w]) { seen[i - w] = true; q[sp++] = i - w }
                if (y < h - 1 && !seen[i + w] && !label[i + w]) { seen[i + w] = true; q[sp++] = i + w }
            }
            // di tengah gambar hanya bercak noise tipis yang dibuang; siluet yang nyata dipertahankan
            if (!grounded && t / sp > 0.35 && (edge || rel / sp > 0.75)) for (k in 0 until sp) label[q[k]] = true
        }
    }

    private fun smooth(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
