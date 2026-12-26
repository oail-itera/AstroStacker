package id.ac.itera.astrostack.engine

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class StackJob(
    val lights: List<Uri>,
    val darks: List<Uri>,
    val flats: List<Uri>,
    val biases: List<Uri>,
    val kappa: Float,
    val half: Boolean,
    /** Bagian tengah frame (0..1) yang dipakai mencari bintang untuk alignment. */
    val area: Float = 1f,
    /** Mode star trail: tanpa registrasi, digabung dengan nilai maksimum (lighten). */
    val startrail: Boolean = false,
    /** Efek komet: frame awal diredupkan sehingga ekor jejak memudar. */
    val comet: Boolean = false,
    /** Foreground blending: buat juga stack latar depan (tanpa alignment). */
    val foreground: Boolean = false,
    /** Opsional: frame latar depan terpisah (mis. blue hour); kosong = pakai light yang sama. */
    val fgFrames: List<Uri> = emptyList(),
    /** Model registrasi maksimum: 3 = otomatis hingga kubik, 2 = hingga kuadrat, 1 = geser + putar saja. */
    val regOrder: Int = 3
)

class StackOutput(
    val tiff: File,
    val jpeg: File,
    val preview: Bitmap,
    val used: Int,
    val total: Int,
    /** Stack latar depan (tanpa alignment), dinormalisasi sama dengan [tiff]; null jika tidak dibuat. */
    val fgTiff: File? = null,
    /** Masker langit otomatis resolusi penuh (1 byte per piksel, 255 = langit); null jika tidak ditemukan. */
    val maskFile: File? = null,
    /** Seperti [maskFile], tetapi celah daun terkecil pun dianggap langit (untuk latar depan dari foto lain). */
    val fineMaskFile: File? = null
)

/**
 * Alur:
 *  1. Deteksi bintang di tiap light (luminans), pilih referensi = frame dengan bintang terbanyak.
 *  2. Hitung transformasi tiap light terhadap referensi (pencocokan segitiga).
 *  3. Per kanal R, G, B: buat master bias/dark/flat, kalibrasi light, warp, sigma-clip stack.
 *  4. Tulis TIFF 16-bit linear + JPEG ter-stretch.
 * Diproses per kanal supaya memori cukup untuk resolusi penuh di ponsel.
 */
class StackEngine(
    private val ctx: Context,
    private val log: (String) -> Unit,
    private val progress: (Float) -> Unit
) {
    private var done = 0
    private var total = 1

    private fun step() {
        done++
        progress(min(1f, done.toFloat() / total))
    }

    suspend fun run(job: StackJob): StackOutput = withContext(Dispatchers.Default) {
        require(job.lights.size >= 2) { "Minimal 2 light frame" }
        val nL = job.lights.size
        val nCal = job.biases.size + job.darks.size + job.flats.size
        total = nL + 3 * 2 * (nCal + nL + job.fgFrames.size)
        val fgSame = job.foreground && !job.startrail && job.fgFrames.isEmpty()
        val ver = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (_: Exception) { "?" }
        log("AstroStacker $ver · ${if (job.startrail) "star trail" else "stacking"} · light $nL, dark ${job.darks.size}, " +
                "flat ${job.flats.size}, bias ${job.biases.size} · κ=${job.kappa} · area ${(job.area * 100).toInt()}% · " +
                "model ${when (job.regOrder) { 1 -> "geser+putar"; 2 -> "kuadrat"; else -> "otomatis" }}" +
                (if (job.half) " · setengah resolusi" else "") + (if (job.foreground) " · foreground" else ""))

        var loader = FrameLoader(ctx, job.half, log)
        var firstLum: Plane? = loader.loadLuminance(job.lights[0])
        var w = firstLum!!.w
        var h = firstLum.h
        if (!job.half) {
            // Puncak memori saat stacking light: akumulator (3 float + 1 short) + frame + buffer warp
            // + master kalibrasi yang disimpan (offset dan/atau flat). Piksel bitmap ada di memori native.
            val masters = (if (job.darks.isNotEmpty() || job.biases.isNotEmpty()) 1 else 0) +
                    (if (job.flats.isNotEmpty()) 1 else 0)
            val fgArrays = if (fgSame) 35 else 0          // akumulator kedua untuk latar depan
            val need = (w.toLong() * h * 4L * (55 + fgArrays + (if (job.foreground) 3 else 0) + masters * 10) / 10) + (48L shl 20)
            val max = Runtime.getRuntime().maxMemory()
            log("Memori aplikasi ${max shr 20} MB, kebutuhan resolusi penuh ±${need shr 20} MB")
            if (need > max * 0.9) {
                log("Memori tidak cukup untuk ${w}x$h; otomatis memakai setengah resolusi")
                loader = FrameLoader(ctx, true, log)
                firstLum = null
                w /= 2
                h /= 2
            }
        }

        if (job.startrail) return@withContext startrail(job, loader, w, h)

        // 0. Pilih skala deteksi: bintang tidak fokus/besar atau frame ber-noise lebih andal dideteksi
        //    pada gambar yang diperkecil. Diuji pada frame pertama vs terakhir (pergeseran terbesar).
        val tol0 = max(2.0, w / 800.0)
        var binF = 1
        run {
            val a = firstLum ?: loader.loadLuminance(job.lights[0])
            firstLum = a
            val b = loader.loadLuminance(job.lights[nL - 1])
            if (a.w == b.w && a.h == b.h) {
                ensureActive()
                val fw = StarDetector.estimateFwhm(a)
                val (f, m) = DistortionRefiner.chooseDetectionBin(a, b, job.area, tol0)
                binF = f
                log(String.format(Locale.US, "Ukuran bintang ±%.1f px; deteksi pada skala 1/%d (uji frame pertama–terakhir: %d bintang cocok)", fw, f, m))
                if (m < 20) log("Peringatan: sedikit bintang yang cocok. Periksa fokus; frame yang tidak tajam/berawan bisa gagal diselaraskan.")
            }
        }

        // 1. Deteksi bintang: "seed" (terang, di area acuan) + sebaran merata se-frame untuk model distorsi
        val seeds = arrayOfNulls<List<Star>>(nL)
        val field = arrayOfNulls<List<Star>>(nL)
        // luminans rata-rata tanpa alignment, bahan masker langit/latar depan
        var still: FloatArray? = if (job.foreground) FloatArray(w * h) else null
        var stillN = 0
        for (i in 0 until nL) {
            ensureActive()
            val fl = firstLum
            val lum = if (i == 0 && fl != null) fl else loader.loadLuminance(job.lights[i])
            firstLum = null
            if (i == 0) {
                w = lum.w; h = lum.h
                log("Ukuran kerja: ${w}x$h, area acuan alignment: ${(job.area * 100).toInt()}% tengah")
            }
            if (lum.w != w || lum.h != h) {
                log("Light ${i + 1}: ukuran ${lum.w}x${lum.h} berbeda, dilewati")
            } else {
                val all = StarDetector.detectBinned(lum, binF, 4000)
                val x0 = (1f - job.area) / 2f * w; val x1 = (1f + job.area) / 2f * w
                val y0 = (1f - job.area) / 2f * h; val y1 = (1f + job.area) / 2f * h
                seeds[i] = all.filter { it.x in x0..x1 && it.y in y0..y1 }.take(80)
                field[i] = DistortionRefiner.spread(all, w, h, 700)
                log("Light ${i + 1}/$nL: ${all.size} bintang")
                still?.let { acc ->
                    if (acc.size == lum.data.size) { for (k in acc.indices) acc[k] += lum.data[k]; stillN++ }
                }
            }
            step()
        }

        // 2. Alignment: similarity dari bintang terang, lalu model distorsi lensa se-frame
        val maxSeed = (0 until nL).maxOfOrNull { seeds[it]?.size ?: 0 } ?: 0
        if (maxSeed < 8) {
            throw IllegalStateException(
                "Bintang yang terdeteksi terlalu sedikit ($maxSeed). Periksa fokus, eksposur, atau perbesar area acuan."
            )
        }
        // referensi: frame dengan cukup bintang yang paling dekat ke tengah urutan (distorsi relatif terkecil)
        val ref = (0 until nL).filter { (seeds[it]?.size ?: 0) >= 0.7 * maxSeed }
            .minByOrNull { kotlin.math.abs(it - (nL - 1) / 2.0) } ?: 0
        val refSeeds = seeds[ref]!!
        val refField = field[ref]!!
        val tol = tol0 * binF
        val tf = arrayOfNulls<StarTransform>(nL)
        val sims = arrayOfNulls<Similarity>(nL)
        for (i in 0 until nL) {
            ensureActive()
            val s = seeds[i] ?: continue
            if (i == ref) { tf[i] = Similarity.IDENTITY; sims[i] = Similarity.IDENTITY; continue }
            val r = Aligner.align(refSeeds, s, tol)
            if (r == null) {
                log("Light ${i + 1}: gagal diselaraskan, dilewati")
                continue
            }
            sims[i] = r.first
            val rf = DistortionRefiner.refine(refField, field[i]!!, r.first, w, h, tol, job.regOrder)
            tf[i] = rf.transform
            log(String.format(Locale.US, "Light %d: geser %.1f, %.1f px, rotasi %.2f°, model %s, %d bintang, galat %.2f px",
                i + 1, r.first.tx, r.first.ty, r.first.rotationDeg, rf.model, rf.matched, rf.rms))
        }
        val usable = (0 until nL).filter { tf[it] != null }
        val moving = usable.filter { it != ref }
        if (moving.isNotEmpty() && moving.all { val t = sims[it]!!; kotlin.math.hypot(t.tx, t.ty) < 0.5 && kotlin.math.abs(t.rotationDeg) < 0.01 }) {
            log("Peringatan: semua frame tampak tidak bergeser. Jika kamera di tripod tanpa tracking, alignment mungkin terkunci pada objek diam (cap waktu, latar depan). Matikan watermark/cap waktu di kamera.")
        }
        log("Frame dipakai: ${usable.size}/$nL (referensi: light ${ref + 1})")
        if (usable.size < 2) throw IllegalStateException("Kurang dari 2 frame yang berhasil diselaraskan")

        // 2b. Masker otomatis langit / latar depan
        var hide: BooleanArray? = null
        var maskFile: File? = null
        var fineFile: File? = null
        val acc = still
        still = null
        if (acc != null && stillN > 0) {
            ensureActive()
            for (k in acc.indices) acc[k] /= stillN
            val verified = SkySegmenter.verifiedStars(field.toList(), tf.toList(), ref, w, h)
            val seg = SkySegmenter.segment(acc, w, h, verified)
            if (seg.found) {
                log(String.format(Locale.US, "Masker otomatis: %d%% langit (%d bintang jadi patokan, kontras %.0f)",
                    MaskTools.skyFraction(seg.alpha), verified.size, seg.contrast))
                if (seg.contrast < 4f) log("Peringatan: langit dan latar depan hampir sama terang; periksa masker di layar Blend.")
                hide = BooleanArray(w * h) { seg.alpha[it] < 0.97f }
                maskFile = File(ctx.cacheDir, "mask_sky.u8").also { MaskTools.writeMask(it, seg.alpha) }
                fineFile = File(ctx.cacheDir, "mask_fine.u8").also { MaskTools.writeMask(it, seg.fine) }
                // hitung ulang registrasi tanpa "bintang" palsu di latar depan (lampu, celah daun)
                fun skyOnly(l: List<Star>) = l.filter {
                    seg.alpha[it.y.toInt().coerceIn(0, h - 1) * w + it.x.toInt().coerceIn(0, w - 1)] > 0.5f
                }
                val refSky = skyOnly(refField)
                for (i in usable) {
                    if (i == ref) continue
                    val rf = DistortionRefiner.refine(refSky, skyOnly(field[i]!!), sims[i]!!, w, h, tol, job.regOrder)
                    tf[i] = rf.transform
                }
                log("Registrasi dihitung ulang dari bintang di area langit saja; latar depan dibekukan saat stacking langit")
            } else {
                log("Masker otomatis: tidak menemukan latar depan yang jelas. Tandai dengan kuas di layar Blend.")
            }
        }

        // 3. Per kanal
        val names = arrayOf("merah", "hijau", "biru")
        val chFiles = Array(3) { File(ctx.cacheDir, "stack_ch$it.f32") }
        val doFg = job.foreground
        val fgFiles = Array(3) { File(ctx.cacheDir, "stack_fg$it.f32") }
        if (doFg) log(if (fgSame) "Foreground blending: stack latar depan dari light yang sama (tanpa alignment)"
                      else "Foreground blending: stack latar depan dari ${job.fgFrames.size} frame terpisah")
        for (c in 0 until 3) {
            log("— Kanal ${names[c]} —")
            val (offset, flat, bias) = masters(loader, job, c, w, h)

            val stacker = SigmaClipStacker(w * h, job.kappa)
            val fgStacker = if (fgSame) SigmaClipStacker(w * h, job.kappa) else null
            val warpBuf = FloatArray(w * h)
            val passes = if (usable.size >= 3) 2 else 1
            for (pass in 1..passes) {
                if (pass == 2) { stacker.beginPass2(); fgStacker?.beginPass2() }
                for (i in usable) {
                    ensureActive()
                    val p = loader.loadChannel(job.lights[i], c)
                    calibrate(p.data, offset, flat)
                    // latar depan: frame yang sama tanpa warp (sebelum bagian daratnya disembunyikan)
                    if (fgStacker != null) { if (pass == 1) fgStacker.addPass1(p.data) else fgStacker.addPass2(p.data) }
                    // stack langit: piksel latar depan dikosongkan agar pohon/bangunan tidak ikut tersapu
                    hide?.let { hd -> for (k in hd.indices) if (hd[k]) p.data[k] = Float.NaN }
                    val t = tf[i]!!
                    val frame = if (t === Similarity.IDENTITY) p.data else {
                        Warp.apply(p.data, w, h, t, warpBuf)
                        warpBuf
                    }
                    if (pass == 1) stacker.addPass1(frame) else stacker.addPass2(frame)
                    step()
                }
            }
            val fgResult = fgStacker?.let { if (passes == 2) it.result() else it.meanResult() }
            if (hide != null) {
                // bagian yang selalu tertutup latar depan diisi dari gambar tanpa alignment
                val fill = fgResult ?: loader.loadChannel(job.lights[ref], c).data.also { calibrate(it, offset, flat) }
                stacker.fillEmpty(fill)
            }
            val result = if (passes == 2) stacker.result() else stacker.meanResult()
            FloatIO.write(chFiles[c], result)
            if (fgResult != null) {
                FloatIO.write(fgFiles[c], fgResult)
            } else if (doFg) {
                // frame latar depan terpisah (eksposur berbeda): hanya bias + flat, tanpa dark
                FloatIO.write(fgFiles[c], stackForeground(loader, job.fgFrames, c, bias, flat, w, h, job.kappa))
            }
        }

        writeOutputs(chFiles, w, h, usable.size, nL, if (doFg) fgFiles else null, maskFile, fineFile)
    }

    /** Master kalibrasi untuk kanal c: (offset = dark atau bias, flat ternormalisasi). */
    private suspend fun masters(loader: FrameLoader, job: StackJob, c: Int, w: Int, h: Int): Triple<FloatArray?, FloatArray?, FloatArray?> {
        val bias = if (job.biases.isNotEmpty()) master(loader, job.biases, c, null, w, h, job.kappa, "bias") else null
        val dark = if (job.darks.isNotEmpty()) master(loader, job.darks, c, null, w, h, job.kappa, "dark") else null
        val flat = if (job.flats.isNotEmpty()) master(loader, job.flats, c, bias, w, h, job.kappa, "flat") else null
        if (flat != null) normalizeFlat(flat)
        // Dark (eksposur sama) sudah mengandung bias; bias hanya dipakai jika tidak ada dark.
        return Triple(dark ?: bias, flat, bias)
    }

    /** Stack frame latar depan terpisah tanpa alignment (kalibrasi: bias + flat). */
    private suspend fun stackForeground(
        loader: FrameLoader, uris: List<Uri>, c: Int, bias: FloatArray?, flat: FloatArray?,
        w: Int, h: Int, kappa: Float
    ): FloatArray {
        val st = SigmaClipStacker(w * h, kappa)
        val passes = if (uris.size >= 3) 2 else 1
        for (pass in 1..passes) {
            if (pass == 2) st.beginPass2()
            for (u in uris) {
                currentCoroutineContext().ensureActive()
                val p = loader.loadChannel(u, c)
                if (p.w != w || p.h != h) {
                    throw IllegalStateException("Ukuran frame latar depan (${p.w}x${p.h}) berbeda dengan light (${w}x$h)")
                }
                calibrate(p.data, bias, flat)
                if (pass == 1) st.addPass1(p.data) else st.addPass2(p.data)
                step()
            }
        }
        if (passes == 1) repeat(uris.size) { step() }
        log("Stack latar depan dari ${uris.size} frame")
        return if (passes == 2) st.result() else st.meanResult()
    }

    /**
     * Star trail: frame tidak diselaraskan; tiap piksel mengambil nilai maksimum dari semua frame.
     * Frame diurutkan menurut nama file (umumnya = urutan waktu kamera).
     */
    private suspend fun startrail(job: StackJob, loader: FrameLoader, w: Int, h: Int): StackOutput {
        val nL = job.lights.size
        val nCal = job.biases.size + job.darks.size + job.flats.size
        done = 0
        total = 3 * (2 * nCal + nL)
        val order = job.lights.indices.sortedBy { displayName(job.lights[it]).lowercase(Locale.ROOT) }
        log("Mode star trail (tanpa registrasi), ${nL} frame diurutkan menurut nama file" +
                if (job.comet) ", efek komet aktif" else "")
        log("Frame pertama: ${displayName(job.lights[order.first()])}, terakhir: ${displayName(job.lights[order.last()])}")
        val names = arrayOf("merah", "hijau", "biru")
        val chFiles = Array(3) { File(ctx.cacheDir, "stack_ch$it.f32") }
        var used = 0
        for (c in 0 until 3) {
            log("— Kanal ${names[c]} —")
            val (offset, flat) = masters(loader, job, c, w, h)
            val acc = FloatArray(w * h) { Float.NEGATIVE_INFINITY }
            used = 0
            for ((k, i) in order.withIndex()) {
                currentCoroutineContext().ensureActive()
                val p = loader.loadChannel(job.lights[i], c)
                if (p.w != w || p.h != h) {
                    if (c == 0) log("Light ${displayName(job.lights[i])}: ukuran berbeda, dilewati")
                    step(); continue
                }
                calibrate(p.data, offset, flat)
                val d = p.data
                if (job.comet && nL > 1) {
                    // redupkan sinyal di atas latar untuk frame awal: 15% -> 100%
                    val f = 0.15f + 0.85f * k / (nL - 1)
                    val bgv = StarDetector.robustStats(d).first
                    for (j in d.indices) {
                        val v = bgv + (d[j] - bgv) * f
                        if (v > acc[j]) acc[j] = v
                    }
                } else {
                    for (j in d.indices) if (d[j] > acc[j]) acc[j] = d[j]
                }
                used++
                step()
            }
            for (j in acc.indices) if (acc[j] == Float.NEGATIVE_INFINITY) acc[j] = 0f
            FloatIO.write(chFiles[c], acc)
        }
        if (used < 2) throw IllegalStateException("Kurang dari 2 frame berukuran sama")
        return writeOutputs(chFiles, w, h, used, nL)
    }

    private fun displayName(uri: Uri): String {
        try {
            ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { return it }
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment ?: uri.toString()
    }

    private fun writeOutputs(
        chFiles: Array<File>, w: Int, h: Int, used: Int, total: Int, fgFiles: Array<File>? = null,
        maskFile: File? = null, fineFile: File? = null
    ): StackOutput {
        log("Menyusun hasil…")
        // maksimum bersama agar stack langit & latar depan punya skala kecerahan yang sama
        // (dibaca satu kanal per kali supaya memori tetap rendah)
        var hi = 0f
        for (f in chFiles + (fgFiles ?: emptyArray())) for (v in FloatIO.read(f, w * h)) if (v > hi) hi = v
        if (hi <= 0f) hi = 1f

        var fgTiff: File? = null
        if (fgFiles != null) {
            val fg = Array(3) { FloatIO.read(fgFiles[it], w * h) }
            fgFiles.forEach { it.delete() }
            fgTiff = File(ctx.cacheDir, "hasil_fg.tif")
            TiffWriter.writeRgb16(fgTiff, w, h, fg, hi)
            log("Stack latar depan siap untuk blending")
        }   // data latar depan dilepas sebelum data langit dimuat

        val ch = Array(3) { FloatIO.read(chFiles[it], w * h) }
        chFiles.forEach { it.delete() }
        val tiff = File(ctx.cacheDir, "hasil_stack.tif")
        TiffWriter.writeRgb16(tiff, w, h, ch, hi)
        for (a in ch) Stretch.autoStretch(a, hi)
        val bmp = Stretch.toBitmap(ch, w, h)
        val jpeg = File(ctx.cacheDir, "hasil_stack.jpg")
        FileOutputStream(jpeg).use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        val sc = min(1f, 1600f / w)
        val preview = if (sc < 1f) {
            Bitmap.createScaledBitmap(bmp, (w * sc).toInt(), (h * sc).toInt(), true).also { bmp.recycle() }
        } else bmp
        progress(1f)
        return StackOutput(tiff, jpeg, preview, used, total, fgTiff, maskFile, fineFile)
    }

    private suspend fun master(
        loader: FrameLoader, uris: List<Uri>, c: Int, sub: FloatArray?,
        w: Int, h: Int, kappa: Float, name: String
    ): FloatArray {
        val st = SigmaClipStacker(w * h, kappa)
        val passes = if (uris.size >= 3) 2 else 1
        for (pass in 1..passes) {
            if (pass == 2) st.beginPass2()
            for (u in uris) {
                currentCoroutineContext().ensureActive()
                val p = loader.loadChannel(u, c)
                if (p.w != w || p.h != h) {
                    throw IllegalStateException("Ukuran frame $name (${p.w}x${p.h}) berbeda dengan light (${w}x$h)")
                }
                if (sub != null) for (k in p.data.indices) p.data[k] -= sub[k]
                if (pass == 1) st.addPass1(p.data) else st.addPass2(p.data)
                step()
            }
        }
        if (passes == 1) repeat(uris.size) { step() }
        log("Master $name dari ${uris.size} frame")
        return if (passes == 2) st.result() else st.meanResult()
    }

    private fun normalizeFlat(f: FloatArray) {
        var s = 0.0
        var n = 0
        for (v in f) if (!v.isNaN()) { s += v; n++ }
        val mean = if (n > 0 && s > 0) (s / n).toFloat() else 1f
        for (i in f.indices) f[i] = max(0.05f, f[i] / mean)
    }

    private fun calibrate(d: FloatArray, offset: FloatArray?, flat: FloatArray?) {
        if (offset != null) for (i in d.indices) d[i] -= offset[i]
        if (flat != null) for (i in d.indices) d[i] /= flat[i]
    }
}
