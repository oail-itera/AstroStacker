package id.ac.itera.astrostack.engine

import android.graphics.Bitmap
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/** Simpan/baca FloatArray ke file cache (agar hasil tiap kanal tidak menumpuk di memori). */
object FloatIO {
    fun write(f: File, a: FloatArray) {
        FileOutputStream(f).channel.use { ch ->
            val bb = ByteBuffer.allocateDirect(1 shl 20).order(ByteOrder.nativeOrder())
            var i = 0
            while (i < a.size) {
                val n = min(bb.capacity() / 4, a.size - i)
                bb.clear()
                bb.asFloatBuffer().put(a, i, n)
                bb.position(0)
                bb.limit(n * 4)
                while (bb.hasRemaining()) ch.write(bb)
                i += n
            }
        }
    }

    fun read(f: File, size: Int): FloatArray {
        val out = FloatArray(size)
        FileInputStream(f).channel.use { ch ->
            val bb = ByteBuffer.allocateDirect(1 shl 20).order(ByteOrder.nativeOrder())
            var i = 0
            while (i < size) {
                val n = min(bb.capacity() / 4, size - i)
                bb.clear()
                bb.limit(n * 4)
                while (bb.hasRemaining()) if (ch.read(bb) < 0) throw EOFException()
                bb.flip()
                bb.asFloatBuffer().get(out, i, n)
                i += n
            }
        }
        return out
    }
}

/** Tulis hasil stack (linear) sebagai TIFF RGB 16-bit. */
object TiffWriter {
    fun writeRgb16(f: File, w: Int, h: Int, ch: Array<FloatArray>, hi: Float) {
        BufferedOutputStream(FileOutputStream(f), 1 shl 20).use { out ->
            val tw = Tiff16Writer(out, w, h)
            val r = FloatArray(w); val g = FloatArray(w); val b = FloatArray(w)
            for (y in 0 until h) {
                val o = y * w
                ch[0].copyInto(r, 0, o, o + w)
                ch[1].copyInto(g, 0, o, o + w)
                ch[2].copyInto(b, 0, o, o + w)
                tw.writeRow(r, g, b, 65535f / hi)
            }
        }
    }
}

object Stretch {
    private fun mtf(m: Float, x: Float): Float = when {
        x <= 0f -> 0f
        x >= 1f -> 1f
        else -> ((m - 1f) * x) / ((2f * m - 1f) * x - m)
    }

    /** Auto-stretch ala STF Siril/PixInsight per kanal (sekaligus menetralkan warna latar). Hasil 0..1, in place. */
    fun autoStretch(ch: FloatArray, hi: Float, targetBg: Float = 0.25f) {
        val inv = 1f / hi
        for (i in ch.indices) ch[i] = if (ch[i].isNaN()) 0f else ch[i] * inv
        val (med, sigma) = StarDetector.robustStats(ch)
        val mad = sigma / 1.4826f
        val c0 = max(0f, med - 2.8f * 1.4826f * mad)
        val range = max(1e-6f, 1f - c0)
        val mb = mtf(targetBg, ((med - c0) / range).coerceIn(1e-6f, 1f))
        for (i in ch.indices) ch[i] = mtf(mb, ((ch[i] - c0) / range).coerceIn(0f, 1f))
    }

    fun toBitmap(ch: Array<FloatArray>, w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = IntArray(w)
        for (y in 0 until h) {
            val o = y * w
            for (x in 0 until w) {
                val r = (ch[0][o + x] * 255f + 0.5f).toInt().coerceIn(0, 255)
                val g = (ch[1][o + x] * 255f + 0.5f).toInt().coerceIn(0, 255)
                val b = (ch[2][o + x] * 255f + 0.5f).toInt().coerceIn(0, 255)
                row[x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            bmp.setPixels(row, 0, w, 0, y, w, 1)
        }
        return bmp
    }
}
