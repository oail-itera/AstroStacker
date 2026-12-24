package id.ac.itera.astrostack

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import id.ac.itera.astrostack.engine.AutoEdit
import id.ac.itera.astrostack.engine.BackgroundExtractor
import id.ac.itera.astrostack.engine.BgModel
import id.ac.itera.astrostack.engine.CropMath
import id.ac.itera.astrostack.engine.CropRect
import id.ac.itera.astrostack.engine.CroppedSource
import id.ac.itera.astrostack.engine.EditIO
import id.ac.itera.astrostack.engine.EditParams
import id.ac.itera.astrostack.engine.ImageSource
import id.ac.itera.astrostack.engine.PreviewBuilder
import id.ac.itera.astrostack.engine.Rgb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class EditorViewModel(app: Application) : AndroidViewModel(app) {
    var params by mutableStateOf(EditParams())
        private set
    var preview by mutableStateOf<Bitmap?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    var title by mutableStateOf("")
        private set
    var isLinear by mutableStateOf(true)
        private set

    // --- Crop ---
    /** Crop yang sedang berlaku (koordinat 0..1 terhadap gambar asli). */
    var crop by mutableStateOf(CropRect.FULL)
        private set
    /** Mode atur crop sedang terbuka. */
    var cropping by mutableStateOf(false)
        private set
    /** Kotak crop yang sedang diatur (belum diterapkan). */
    var cropDraft by mutableStateOf(CropRect.FULL)
    var cropPreview by mutableStateOf<Bitmap?>(null)
        private set
    var fullW by mutableStateOf(0)
        private set
    var fullH by mutableStateOf(0)
        private set
    var workW by mutableStateOf(0)
        private set
    var workH by mutableStateOf(0)
        private set
    private var original: ImageSource? = null
    private var fullSmall: Rgb? = null

    private var source: ImageSource? = null
    private var small: Rgb? = null
    private var bg = FloatArray(3)
    private var renderJob: Job? = null
    private var fitJob: Job? = null
    private var bgModel: BgModel? = null
    private var fittedKey: List<Any>? = null
    private val overrides = HashMap<Int, Boolean>()

    private fun bgKey(p: EditParams): List<Any> = listOf(p.bgMethod, p.bgDegree, p.bgTolerance, p.bgSmoothing, p.bgGrid)

    private val resolver get() = getApplication<Application>().contentResolver

    /** Masker langit dari foreground blending (koordinat gambar asli); null = tidak ada. */
    private var skyMask: SkyMask? = null

    /** Jalankan auto (latar netral + stretch) saat membuka data linear; false untuk hasil Bulan/planet dari video. */
    private var autoOnOpen = true

    fun openFile(file: File, name: String, mask: SkyMask? = null, auto: Boolean = true) {
        skyMask = mask
        autoOnOpen = auto
        load(name) { file }
    }

    /** Hanya area langit (menurut masker blending) yang boleh jadi sampel background extraction. */
    private fun skyAllow(): ((Double, Double) -> Boolean)? {
        val m = skyMask ?: return null
        val c = crop
        return { u, v ->
            val fu = c.l + ((u + 1.0) / 2.0).toFloat() * c.w
            val fv = c.t + ((v + 1.0) / 2.0).toFloat() * c.h
            id.ac.itera.astrostack.engine.MaskTools.sample(m.data, m.w, m.h, fu, fv) > 0.7f
        }
    }

    fun openUri(uri: Uri) {
        skyMask = null
        autoOnOpen = true
        val name = displayName(uri)
        load(name) {
            val ext = name.substringAfterLast('.', "img")
            val dst = File(getApplication<Application>().cacheDir, "edit_src.$ext")
            resolver.openInputStream(uri)?.use { i -> FileOutputStream(dst).use { i.copyTo(it) } }
                ?: error("tidak bisa membuka file")
            dst
        }
    }

    private fun load(name: String, provide: () -> File) {
        viewModelScope.launch {
            busy = true
            title = name
            status = "Membuka…"
            preview = null
            source = null
            small = null
            original = null
            fullSmall = null
            cropping = false
            bgModel = null
            fittedKey = null
            overrides.clear()
            try {
                val (src, sm) = withContext(Dispatchers.Default) {
                    val s = EditIO.open(provide())
                    s to PreviewBuilder.build(s, 1600)
                }
                source = src
                small = sm
                original = src
                fullSmall = sm
                crop = CropRect.FULL
                fullW = src.w; fullH = src.h
                workW = src.w; workH = src.h
                isLinear = src.linear
                bg = AutoEdit.background(sm)
                val doAuto = src.linear && autoOnOpen
                params = if (doAuto) withContext(Dispatchers.Default) { autoAllParams(sm, EditParams()) }
                else EditParams(neutralize = false)
                status = "${src.w}×${src.h} · " + when {
                    doAuto -> "data linear, auto diterapkan"
                    src.linear -> "hasil video (sudah dalam ruang warna tampilan), tanpa auto"
                    else -> "gambar sudah di-stretch (JPEG/8-bit)"
                }
                render()
            } catch (e: OutOfMemoryError) {
                status = "Memori tidak cukup untuk membuka gambar ini"
            } catch (e: Exception) {
                status = "Gagal membuka: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    fun update(p: EditParams) {
        params = p
        if (p.bgExtract && (bgModel == null || fittedKey != bgKey(p))) fitBackground(p) else render()
    }

    /** Ketukan pada pratinjau (u, v dalam -1..1): ubah sampel terdekat antara dipakai/ditolak. */
    fun toggleSampleAt(u: Float, v: Float) {
        val m = bgModel ?: return
        if (!params.bgExtract) return
        var best = -1
        var bd = Float.MAX_VALUE
        for ((i, smp) in m.samples.withIndex()) {
            val du = smp.u - u
            val dv = smp.v - v
            val d = du * du + dv * dv
            if (d < bd) { bd = d; best = i }
        }
        val lim = 3f / params.bgGrid
        if (best < 0 || bd > lim * lim) return
        overrides[best] = !m.samples[best].kept
        fitBackground(params)
    }

    fun resetSamples() {
        overrides.clear()
        if (params.bgExtract) fitBackground(params)
    }

    private fun fitBackground(p: EditParams) {
        val sm = small ?: return
        val key = bgKey(p)
        if (fittedKey != null && fittedKey!![4] != key[4]) overrides.clear()   // grid berubah: indeks sampel berubah
        val ov = HashMap(overrides)
        val allow = skyAllow()
        fitJob?.cancel()
        fitJob = viewModelScope.launch {
            try {
                val m = withContext(Dispatchers.Default) { BackgroundExtractor.fit(sm, p, ov, allow) }
                bgModel = m
                fittedKey = key
                status = if (m == null) "Background extraction gagal: sampel latar terlalu sedikit (naikkan toleransi)"
                else "Background extraction (${m.description}): ${m.kept}/${m.samples.size} sampel dipakai" +
                        (if (ov.isNotEmpty()) ", ${ov.size} diubah manual" else "") +
                        (if (allow != null) ", latar depan diabaikan" else "")
                render()
            } catch (_: CancellationException) {
            }
        }
    }

    private fun render() {
        val sm = small ?: return
        val p = params
        val b = bg
        renderJob?.cancel()
        renderJob = viewModelScope.launch {
            try {
                val m = bgModel
                preview = withContext(Dispatchers.Default) { EditIO.renderPreview(sm, p, b, m) }
            } catch (_: CancellationException) {
            }
        }
    }

    private fun autoAllParams(sm: Rgb, base: EditParams): EditParams {
        var p = base.copy(neutralize = true, saturation = 1.2f, scnr = 0f)
        AutoEdit.starWhiteBalance(sm, bg)?.let { p = p.copy(gainR = it.first, gainB = it.second) }
        return AutoEdit.stretch(sm, p, bg, if (p.bgExtract) bgModel else null)
    }

    fun autoAll() = runAuto { sm -> autoAllParams(sm, params) to "Auto: latar netral, warna bintang, stretch" }

    fun autoColor() = runAuto { sm ->
        val wb = AutoEdit.starWhiteBalance(sm, bg)
        if (wb == null) params.copy(neutralize = true) to "Bintang tak-jenuh terlalu sedikit; hanya latar yang dinetralkan"
        else params.copy(neutralize = true, gainR = wb.first, gainB = wb.second) to
                "Kalibrasi warna dari ${wb.third} bintang (R×%.2f, B×%.2f)".format(wb.first, wb.second)
    }

    fun autoStretch() = runAuto { sm ->
        AutoEdit.stretch(sm, params, bg, if (params.bgExtract) bgModel else null) to "Auto stretch diterapkan"
    }

    fun reset() {
        update(EditParams(neutralize = false))
        status = "Pengaturan direset"
    }

    private fun runAuto(block: (Rgb) -> Pair<EditParams, String>) {
        val sm = small ?: return
        viewModelScope.launch {
            busy = true
            val (p, msg) = withContext(Dispatchers.Default) { block(sm) }
            status = msg
            busy = false
            update(p)
        }
    }

    fun export(target: Uri, jpeg: Boolean) {
        val src = source ?: return
        val p = params
        val b = bg
        val m = bgModel
        viewModelScope.launch {
            busy = true
            status = "Menyimpan resolusi penuh…"
            try {
                withContext(Dispatchers.IO) {
                    resolver.openOutputStream(target)?.use { EditIO.export(src, p, b, m, it, jpeg) }
                        ?: error("tidak bisa menulis ke lokasi tujuan")
                }
                status = "Tersimpan sebagai ${if (jpeg) "JPEG" else "TIFF 16-bit"} (${src.w}×${src.h})"
            } catch (e: OutOfMemoryError) {
                status = "Memori tidak cukup; coba simpan sebagai TIFF"
            } catch (e: Exception) {
                status = "Gagal menyimpan: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    private fun displayName(uri: Uri): String {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { return it }
        }
        return uri.lastPathSegment ?: "gambar"
    }

    // ---------------- Crop ----------------

    fun startCrop() {
        val fs = fullSmall ?: return
        if (busy) return
        cropDraft = crop
        cropping = true
        val p = params.copy(bgExtract = false, showSamples = false)
        viewModelScope.launch {
            cropPreview = withContext(Dispatchers.Default) {
                EditIO.renderPreview(fs, p, AutoEdit.background(fs), null)
            }
        }
    }

    fun cancelCrop() {
        cropping = false
    }

    /** Pangkas otomatis tepi kosong sisa alignment stacking. */
    fun autoTrimDraft() {
        val fs = fullSmall ?: return
        viewModelScope.launch {
            val c = withContext(Dispatchers.Default) { CropMath.autoTrim(fs) }
            cropDraft = c
            status = if (c.isFull) "Tidak ada tepi kosong yang perlu dipangkas" else "Tepi kosong ditandai; tekan Terapkan"
        }
    }

    /** Terapkan crop: semua pengeditan berikutnya (auto, background extraction, ekspor) hanya memakai area ini. */
    fun applyCrop() {
        val orig = original ?: return
        val c = cropDraft
        viewModelScope.launch {
            busy = true
            status = "Menerapkan crop…"
            try {
                val (src, sm) = withContext(Dispatchers.Default) {
                    val s2 = CroppedSource.of(orig, c)
                    s2 to PreviewBuilder.build(s2, 1600)
                }
                source = src
                small = sm
                crop = c
                workW = src.w; workH = src.h
                bg = AutoEdit.background(sm)
                bgModel = null
                fittedKey = null
                overrides.clear()
                cropping = false
                if (src.linear && autoOnOpen) params = withContext(Dispatchers.Default) { autoAllParams(sm, params) }
                status = if (c.isFull) "Crop direset: ${src.w}×${src.h}"
                else "Crop diterapkan: ${src.w}×${src.h} px; auto dihitung ulang dari area crop"
                update(params)
            } catch (e: OutOfMemoryError) {
                status = "Memori tidak cukup untuk crop"
            } catch (e: Exception) {
                status = "Gagal crop: ${e.message}"
            } finally {
                busy = false
            }
        }
    }
}
