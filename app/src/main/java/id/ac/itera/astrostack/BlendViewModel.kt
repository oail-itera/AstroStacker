package id.ac.itera.astrostack

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import id.ac.itera.astrostack.engine.AutoEdit
import id.ac.itera.astrostack.engine.EditIO
import id.ac.itera.astrostack.engine.EditParams
import id.ac.itera.astrostack.engine.ForegroundPhoto
import id.ac.itera.astrostack.engine.FrameLoader
import id.ac.itera.astrostack.engine.MaskTools
import id.ac.itera.astrostack.engine.PreviewBuilder
import id.ac.itera.astrostack.engine.Rgb
import id.ac.itera.astrostack.engine.TiffSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/** Masker langit untuk diteruskan ke editor (sudah di-feather), resolusi pratinjau. */
class SkyMask(val data: FloatArray, val w: Int, val h: Int)

class BlendViewModel(app: Application) : AndroidViewModel(app) {
    var preview by mutableStateOf<Bitmap?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    /** 0 = kuas langit, 1 = kuas latar depan, 2 = garis horizon. */
    var tool by mutableIntStateOf(0)
    /** Radius kuas dalam piksel pratinjau. */
    var brush by mutableFloatStateOf(40f)
    var feather by mutableIntStateOf(1)
        private set
    var overlay by mutableStateOf(true)
        private set
    /** 0 = gabungan, 1 = stack langit saja, 2 = stack latar depan saja. */
    var view by mutableIntStateOf(0)
        private set
    var pw by mutableIntStateOf(0)
        private set
    var ph by mutableIntStateOf(0)
        private set
    var canUndo by mutableStateOf(false)
        private set

    /** Latar depan sedang memakai foto lain. */
    var photoUsed by mutableStateOf(false)
        private set
    /** Kecerahan latar depan dalam stop (EV). */
    var ev by mutableFloatStateOf(0f)
        private set

    private var skySrc: TiffSource? = null
    private var fgSrc: TiffSource? = null
    private var fgStack: TiffSource? = null      // latar depan bawaan (dari stacking)
    private var sky: Rgb? = null
    private var fg: Rgb? = null
    private var autoNormal: ByteArray? = null    // masker otomatis resolusi penuh
    private var autoFine: ByteArray? = null
    private var base: FloatArray? = null         // masker otomatis pada resolusi pratinjau
    private var edits = ByteArray(0)             // sapuan kuas: 0 = otomatis, 1 = langit, 2 = latar depan
    private var baseGain = 1f
    private var dispParams = EditParams()
    private var dispBg = FloatArray(3)
    private val undo = ArrayDeque<ByteArray>()
    private var renderJob: Job? = null

    private val autoMask: ByteArray? get() = if (photoUsed) autoFine else autoNormal
    private val gain: Float get() = baseGain * 2f.pow(ev)

    fun open(skyFile: File, fgFile: File, maskFile: File?, fineFile: File?) {
        viewModelScope.launch {
            busy = true
            status = "Memuat stack langit & latar depan…"
            preview = null
            undo.clear(); canUndo = false
            photoUsed = false
            ev = 0f
            baseGain = 1f
            try {
                withContext(Dispatchers.Default) {
                    val s = TiffSource(skyFile)
                    val f = TiffSource(fgFile)
                    require(s.w == f.w && s.h == f.h) { "ukuran stack langit dan latar depan berbeda" }
                    val sp = PreviewBuilder.build(s, 1600)
                    val fp = PreviewBuilder.build(f, 1600)
                    skySrc = s; fgSrc = f; fgStack = f; sky = sp; fg = fp
                    autoNormal = maskFile?.let { MaskTools.readMask(it, s.w * s.h) }
                    autoFine = fineFile?.let { MaskTools.readMask(it, s.w * s.h) }
                    // stretch tampilan dihitung dari stack langit (hanya untuk melihat, tidak memengaruhi hasil)
                    dispBg = AutoEdit.background(sp)
                    var p = EditParams(neutralize = true, saturation = 1.2f)
                    AutoEdit.starWhiteBalance(sp, dispBg)?.let { p = p.copy(gainR = it.first, gainB = it.second) }
                    dispParams = AutoEdit.stretch(sp, p, dispBg)
                }
                pw = sky!!.w; ph = sky!!.h
                edits = ByteArray(pw * ph)
                refreshBase()
                status = if (autoNormal != null)
                    "Masker otomatis: ${MaskTools.skyFraction(base!!)}% langit. Zoom untuk memeriksa tepi, perbaiki dengan kuas bila perlu."
                else "Latar depan tidak dikenali otomatis. Tandai dengan garis horizon atau kuas latar depan."
                render()
            } catch (e: OutOfMemoryError) {
                status = "Memori tidak cukup"
            } catch (e: Exception) {
                status = "Gagal memuat: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    private fun refreshBase() {
        val s = skySrc ?: return
        val m = autoMask
        base = if (m == null) FloatArray(pw * ph) { 1f }
        else MaskTools.shrinkMask(m, s.w, max(1, s.w / pw), pw, ph)
    }

    private fun currentMask(): FloatArray? = base?.let { MaskTools.applyEdits(it, edits) }

    /** Ganti latar depan dengan foto lain (senja/siang/eksposur panjang) dari posisi tripod yang sama. */
    fun usePhoto(uri: Uri) {
        val s = skySrc ?: return
        val sp = sky ?: return
        val mask = currentMask() ?: return
        viewModelScope.launch {
            busy = true
            status = "Memuat & menyelaraskan foto latar depan…"
            try {
                val app = getApplication<Application>()
                val out = File(app.cacheDir, "hasil_fg_foto.tif")
                val (info, fp) = withContext(Dispatchers.Default) {
                    var loader = FrameLoader(app, false) {}
                    var lum = loader.loadLuminance(uri)
                    if (lum.w.toLong() * lum.h > 14_000_000L) {
                        loader = FrameLoader(app, true) {}
                        lum = loader.loadLuminance(uri)
                    }
                    require(ForegroundPhoto.rotations(lum.w, lum.h, s.w, s.h).isNotEmpty()) {
                        "rasio foto (${lum.w}×${lum.h}) berbeda dengan stack (${s.w}×${s.h}); pakai foto dari kamera & rasio yang sama"
                    }
                    val fit = ForegroundPhoto.align(lum, mask, pw, ph)
                    // foto JPEG/HEIF sudah seimbang warnanya; imbangi white balance yang nanti diterapkan editor
                    val raw = app.contentResolver.openInputStream(uri)?.use { i ->
                        val b = ByteArray(2); i.read(b); (b[0].toInt() == 0x49 && b[1].toInt() == 0x49) || (b[0].toInt() == 0x4D && b[1].toInt() == 0x4D)
                    } ?: false
                    val g = if (raw) floatArrayOf(1f, 1f, 1f)
                            else floatArrayOf(1f / dispParams.gainR, 1f, 1f / dispParams.gainB)
                    val top = max(g[0], max(g[1], g[2]))
                    for (c in 0 until 3) g[c] /= top
                    val ch = Array(3) { loader.loadChannel(uri, it) }
                    ForegroundPhoto.write(ch, fit, s.w, s.h, g, out)
                    fit to PreviewBuilder.build(TiffSource(out), 1600)
                }
                fgSrc = TiffSource(out)
                fg = fp
                photoUsed = true
                refreshBase()
                baseGain = ForegroundPhoto.autoGain(sp, fp, mask)
                ev = 0f
                val px = (info.dx * s.w).roundToInt()
                val py = (info.dy * s.h).roundToInt()
                status = when {
                    info.score < 0.12f -> "Foto dipasang, tetapi tepinya kurang cocok dengan stack. Pastikan posisi tripod dan zoom sama."
                    info.shifted -> "Foto dipasang dan digeser otomatis ($px, $py px)."
                    else -> "Foto dipasang; posisinya sudah pas."
                }
                render()
            } catch (e: OutOfMemoryError) {
                status = "Memori tidak cukup untuk foto ini"
            } catch (e: Exception) {
                status = "Gagal memakai foto: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    /** Kembali ke latar depan dari stacking. */
    fun useStackForeground() {
        val f = fgStack ?: return
        viewModelScope.launch {
            busy = true
            try {
                fg = withContext(Dispatchers.Default) { PreviewBuilder.build(f, 1600) }
                fgSrc = f
                photoUsed = false
                baseGain = 1f
                ev = 0f
                refreshBase()
                status = "Memakai latar depan dari stacking"
                render()
            } catch (e: Exception) {
                status = "Gagal: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    fun updateEv(v: Float) { ev = v; render() }

    private fun pushUndo() {
        undo.addLast(edits.copyOf())
        while (undo.size > 15) undo.removeFirst()
        canUndo = true
    }

    fun undoLast() {
        if (undo.isEmpty()) return
        edits = undo.removeLast()
        canUndo = undo.isNotEmpty()
        render()
    }

    /** Hapus semua sapuan kuas, kembali ke masker otomatis. */
    fun resetMask() {
        pushUndo()
        edits = ByteArray(pw * ph)
        status = if (autoMask != null) "Kembali ke masker otomatis" else "Sapuan dihapus"
        render()
    }

    fun beginStroke() = pushUndo()

    /** Sapuan kuas dari (ax, ay) ke (bx, by) dalam piksel pratinjau; [r] = radius piksel pratinjau. */
    fun strokeTo(ax: Float, ay: Float, bx: Float, by: Float, r: Float) {
        if (edits.isEmpty()) return
        MaskTools.paintStroke(edits, pw, ph, ax, ay, bx, by, r, if (tool == 0) 1 else 2)
        render()
    }

    /** Garis horizon yang digambar (piksel pratinjau): menggantikan masker. */
    fun horizon(points: List<Pair<Float, Float>>) {
        val m = MaskTools.fromHorizon(points, pw, ph) ?: return
        pushUndo()
        edits = m
        status = "Masker dari garis horizon"
        render()
    }

    fun updateFeather(r: Int) { feather = r; render() }
    fun updateOverlay(on: Boolean) { overlay = on; render() }
    fun updateView(v: Int) { view = v; render() }

    private fun render() {
        val s = sky ?: return
        val f = fg ?: return
        val m = currentMask() ?: return
        val gn = gain
        val fr = feather; val ov = overlay; val vw = view
        val p = dispParams; val b = dispBg
        renderJob?.cancel()
        renderJob = viewModelScope.launch {
            try {
                preview = withContext(Dispatchers.Default) {
                    val mf = MaskTools.feather(m, s.w, s.h, fr)
                    val rgb = when (vw) {
                        1 -> s
                        2 -> MaskTools.blendPreview(s, f, FloatArray(mf.size), gn)
                        else -> MaskTools.blendPreview(s, f, mf, gn)
                    }
                    val bmp = EditIO.renderPreview(rgb, p, b, null)
                    if (ov) tintForeground(bmp, mf)
                    bmp
                }
            } catch (_: CancellationException) {
            }
        }
    }

    /** Arsir merah tipis di area latar depan supaya batas masker terlihat. */
    private fun tintForeground(bmp: Bitmap, mf: FloatArray) {
        val w = bmp.width
        val row = IntArray(w)
        for (y in 0 until bmp.height) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val a = (1f - mf[y * w + x]) * 0.45f
                if (a <= 0.01f) continue
                val p = row[x]
                val r = ((p shr 16) and 0xFF); val g = ((p shr 8) and 0xFF); val bl = p and 0xFF
                val nr = (r + (255 - r) * a).toInt()
                val ng = (g * (1f - a)).toInt()
                val nb = (bl * (1f - a)).toInt()
                row[x] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
            bmp.setPixels(row, 0, w, 0, y, w, 1)
        }
    }

    /** Gabungkan resolusi penuh lalu teruskan hasil + masker ke editor. */
    fun finish(onDone: (File, SkyMask) -> Unit) {
        val s = skySrc ?: return
        val f = fgSrc ?: return
        val auto = autoMask
        val ed = edits.copyOf()
        val gn = gain
        val small = currentMask() ?: return
        viewModelScope.launch {
            busy = true
            status = "Menggabungkan resolusi penuh…"
            try {
                val out = File(getApplication<Application>().cacheDir, "hasil_blend.tif")
                val mf = withContext(Dispatchers.Default) {
                    val full = MaskTools.fullMask(auto, s.w, s.h, ed, pw, ph, feather)
                    MaskTools.blendToTiff(s, f, full, s.w, s.h, out, gn)
                    MaskTools.feather(small, pw, ph, feather)
                }
                status = "Blend selesai (${s.w}×${s.h})"
                onDone(out, SkyMask(mf, pw, ph))
            } catch (e: OutOfMemoryError) {
                status = "Memori tidak cukup untuk blend"
            } catch (e: Exception) {
                status = "Gagal blend: ${e.message}"
            } finally {
                busy = false
            }
        }
    }
}
