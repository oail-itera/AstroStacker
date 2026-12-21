package id.ac.itera.astrostack.engine

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream

/** JPEG / PNG / HEIF / DNG (lewat decoder Android) — dianggap sudah non-linear. */
class BitmapSource(file: File) : ImageSource {
    private val bmp: Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { d, _, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }.let { if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false) }

    override val w: Int = bmp.width
    override val h: Int = bmp.height
    override val linear: Boolean = false

    override fun readRows(onRow: (y: Int, r: FloatArray, g: FloatArray, b: FloatArray) -> Unit) {
        val row = IntArray(w)
        val r = FloatArray(w); val g = FloatArray(w); val b = FloatArray(w)
        for (y in 0 until h) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val p = row[x]
                r[x] = ((p shr 16) and 0xFF) / 255f
                g[x] = ((p shr 8) and 0xFF) / 255f
                b[x] = (p and 0xFF) / 255f
            }
            onRow(y, r, g, b)
        }
    }
}

object EditIO {
    fun open(file: File): ImageSource {
        val head = ByteArray(16)
        FileInputStream(file).use { it.read(head) }
        if (DngReader.isTiff(head)) {
            try {
                return TiffSource(file)
            } catch (e: Exception) {
                // mis. DNG atau TIFF terkompresi: coba decoder Android
                return try { BitmapSource(file) } catch (_: Exception) { throw e }
            }
        }
        return BitmapSource(file)
    }

    private fun argb(o: FloatArray): Int {
        val r = (o[0] * 255f + 0.5f).toInt()
        val g = (o[1] * 255f + 0.5f).toInt()
        val b = (o[2] * 255f + 0.5f).toInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    suspend fun renderPreview(s: Rgb, p: EditParams, bg: FloatArray, model: BgModel?): Bitmap {
        val pipe = Pipeline(p, bg, model)
        val bmp = Bitmap.createBitmap(s.w, s.h, Bitmap.Config.ARGB_8888)
        val row = IntArray(s.w)
        val o = FloatArray(3)
        val us = DoubleArray(s.w) { normCoord(it, s.w) }
        for (y in 0 until s.h) {
            if (y and 63 == 0) currentCoroutineContext().ensureActive()
            pipe.beginRow(normCoord(y, s.h))
            val off = y * s.w
            for (x in 0 until s.w) {
                pipe.apply(s.r[off + x], s.g[off + x], s.b[off + x], us[x], o)
                row[x] = argb(o)
            }
            bmp.setPixels(row, 0, s.w, 0, y, s.w, 1)
        }
        if (p.bgExtract && p.showSamples && model != null) {
            val half = maxOf(2, s.w / 300)
            for (smp in model.samples) {
                val cx = ((smp.u + 1f) / 2f * s.w).toInt()
                val cy = ((smp.v + 1f) / 2f * s.h).toInt()
                val col = if (smp.kept) 0xFF33DD55.toInt() else 0xFFFF4444.toInt()
                for (dy in -half..half) for (dx in -half..half) {
                    val x = cx + dx; val y = cy + dy
                    val edge = dx == -half || dx == half || dy == -half || dy == half
                    // sampel yang diubah manual digambar penuh
                    if ((edge || smp.forced) && x in 0 until s.w && y in 0 until s.h) bmp.setPixel(x, y, col)
                }
            }
        }
        return bmp
    }

    /** Ekspor resolusi penuh, diproses baris demi baris dari sumber aslinya. */
    fun export(src: ImageSource, p: EditParams, bg: FloatArray, model: BgModel?, out: OutputStream, jpeg: Boolean) {
        val pipe = Pipeline(p, bg, model)
        val o = FloatArray(3)
        val us = DoubleArray(src.w) { normCoord(it, src.w) }
        if (jpeg) {
            val bmp = Bitmap.createBitmap(src.w, src.h, Bitmap.Config.ARGB_8888)
            val row = IntArray(src.w)
            src.readRows { y, r, g, b ->
                pipe.beginRow(normCoord(y, src.h))
                for (x in 0 until src.w) {
                    pipe.apply(r[x], g[x], b[x], us[x], o)
                    row[x] = argb(o)
                }
                bmp.setPixels(row, 0, src.w, 0, y, src.w, 1)
            }
            bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
            bmp.recycle()
        } else {
            val bo = BufferedOutputStream(out, 1 shl 20)
            val tw = Tiff16Writer(bo, src.w, src.h)
            val rr = FloatArray(src.w); val gg = FloatArray(src.w); val bb = FloatArray(src.w)
            src.readRows { y, r, g, b ->
                pipe.beginRow(normCoord(y, src.h))
                for (x in 0 until src.w) {
                    pipe.apply(r[x], g[x], b[x], us[x], o)
                    rr[x] = o[0]; gg[x] = o[1]; bb[x] = o[2]
                }
                tw.writeRow(rr, gg, bb, 65535f)
            }
            bo.flush()
        }
    }
}
