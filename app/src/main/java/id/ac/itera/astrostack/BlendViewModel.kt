package id.ac.itera.astrostack

import android.app.Application
import android.graphics.Bitmap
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
    var feather by mutableIntStateOf(12)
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

    private var skySrc: TiffSource? = null
    private var fgSrc: TiffSource? = null
    private var sky: Rgb? = null
    private var fg: Rgb? = null
    private var mask: FloatArray? = null
    private var dispParams = EditParams()
    private var dispBg = FloatArray(3)
    private val undo = ArrayDeque<FloatArray>()
    private var renderJob: Job? = null

    fun open(skyFile: File, fgFile: File) {
        viewModelScope.launch {
            busy = true
            status = "Memuat stack langit & latar depan…"
            preview = null
            undo.clear(); canUndo = false
            try {
                withContext(Dispatchers.Default) {
                    val s = TiffSource(skyFile)
                    val f = TiffSource(fgFile)
                    require(s.w == f.w && s.h == f.h) { "ukuran stack langit dan latar depan berbeda" }
                    val sp = PreviewBuilder.build(s, 1600)
                    val fp = PreviewBuilder.build(f, 1600)
                    skySrc = s; fgSrc = f; sky = sp; fg = fp
                    mask = MaskTools.autoMask(sp, fp)
                    // stretch tampilan dihitung dari stack langit (hanya untuk melihat, tidak memengaruhi hasil)
                    dispBg = AutoEdit.background(sp)
                    var p = EditParams(neutralize = true, saturation = 1.2f)
                    AutoEdit.starWhiteBalance(sp, dispBg)?.let { p = p.copy(gainR = it.first, gainB = it.second) }
                    dispParams = AutoEdit.stretch(sp, p, dispBg)
                }
                pw = sky!!.w; ph = sky!!.h
                status = "Masker otomatis: ${MaskTools.skyFraction(mask!!)}% langit. Periksa tepinya, perbaiki dengan kuas bila perlu."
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

    private fun pushUndo() {
        val m = mask ?: return
        undo.addLast(m.copyOf())
        while (undo.size > 15) undo.removeFirst()
        canUndo = true
    }

    fun undoLast() {
        if (undo.isEmpty()) return
        mask = undo.removeLast()
        canUndo = undo.isNotEmpty()
        render()
    }

    fun autoMask() {
        val s = sky ?: return
        val f = fg ?: return
        pushUndo()
        viewModelScope.launch {
            mask = withContext(Dispatchers.Default) { MaskTools.autoMask(s, f) }
            status = "Masker otomatis: ${MaskTools.skyFraction(mask!!)}% langit"
            render()
        }
    }

    fun beginStroke() = pushUndo()

    /** Sapuan kuas dari (ax, ay) ke (bx, by) dalam piksel pratinjau. */
    fun strokeTo(ax: Float, ay: Float, bx: Float, by: Float) {
        val m = mask ?: return
        MaskTools.paintStroke(m, pw, ph, ax, ay, bx, by, brush, if (tool == 0) 1f else 0f)
        render()
    }

    /** Garis horizon yang digambar (piksel pratinjau): menggantikan masker. */
    fun horizon(points: List<Pair<Float, Float>>) {
        val m = MaskTools.fromHorizon(points, pw, ph) ?: return
        pushUndo()
        mask = m
        status = "Masker dari garis horizon: ${MaskTools.skyFraction(m)}% langit"
        render()
    }

    fun updateFeather(r: Int) { feather = r; render() }
    fun updateOverlay(on: Boolean) { overlay = on; render() }
    fun updateView(v: Int) { view = v; render() }

    private fun render() {
        val s = sky ?: return
        val f = fg ?: return
        val m = mask?.copyOf() ?: return
        val fr = feather; val ov = overlay; val vw = view
        val p = dispParams; val b = dispBg
        renderJob?.cancel()
        renderJob = viewModelScope.launch {
            try {
                preview = withContext(Dispatchers.Default) {
                    val mf = MaskTools.feather(m, s.w, s.h, fr)
                    val rgb = when (vw) {
                        1 -> s
                        2 -> f
                        else -> MaskTools.blendPreview(s, f, mf)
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
        val m = mask ?: return
        viewModelScope.launch {
            busy = true
            status = "Menggabungkan resolusi penuh…"
            try {
                val out = File(getApplication<Application>().cacheDir, "hasil_blend.tif")
                val mf = withContext(Dispatchers.Default) {
                    val mf = MaskTools.feather(m, pw, ph, feather)
                    MaskTools.blendToTiff(s, f, mf, pw, ph, out)
                    mf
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
