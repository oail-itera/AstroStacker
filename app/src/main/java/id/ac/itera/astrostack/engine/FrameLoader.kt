package id.ac.itera.astrostack.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.pow

/**
 * Memuat satu kanal (0=R, 1=G, 2=B, -1=luminans) sebagai float linear 0..1.
 *  - JPEG/HEIF: didekode Android, lalu sRGB -> linear.
 *  - DNG: data Bayer mentah 16-bit, debayer "superpixel" 2x2 (resolusi jadi setengah).
 */
class FrameLoader(
    private val ctx: Context,
    val half: Boolean,
    private val log: (String) -> Unit
) {
    private val srgbToLinear = FloatArray(256) { i ->
        val c = i / 255f
        if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }
    private val fallbackWarned = HashSet<Uri>()

    fun loadChannel(uri: Uri, c: Int): Plane = load(uri, c)
    fun loadLuminance(uri: Uri): Plane = load(uri, -1)

    private fun load(uri: Uri, c: Int): Plane {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Tidak bisa membuka file: $uri")
        val plane = if (DngReader.isTiff(bytes)) {
            try {
                fromDng(DngReader.read(bytes), c)
            } catch (e: DngReader.UnsupportedDng) {
                if (fallbackWarned.add(uri)) log("DNG: ${e.message}; memakai decoder Android (8-bit)")
                fromBitmap(decodeBitmap(bytes), c)
            }
        } else {
            fromBitmap(decodeBitmap(bytes), c)
        }
        return if (half) bin2(plane) else plane
    }

    private fun decodeBitmap(bytes: ByteArray): Bitmap {
        val src = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        val bmp = ImageDecoder.decodeBitmap(src) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        if (bmp.config == Bitmap.Config.ARGB_8888) return bmp
        val copy = bmp.copy(Bitmap.Config.ARGB_8888, false)
        bmp.recycle()
        return copy
    }

    private fun fromBitmap(bmp: Bitmap, c: Int): Plane {
        val w = bmp.width
        val h = bmp.height
        val out = FloatArray(w * h)
        val row = IntArray(w)
        val lut = srgbToLinear
        for (y in 0 until h) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            val o = y * w
            when (c) {
                0 -> for (x in 0 until w) out[o + x] = lut[(row[x] shr 16) and 0xFF]
                1 -> for (x in 0 until w) out[o + x] = lut[(row[x] shr 8) and 0xFF]
                2 -> for (x in 0 until w) out[o + x] = lut[row[x] and 0xFF]
                else -> for (x in 0 until w) {
                    val p = row[x]
                    out[o + x] = (lut[(p shr 16) and 0xFF] + lut[(p shr 8) and 0xFF] + lut[p and 0xFF]) / 3f
                }
            }
        }
        bmp.recycle()
        return Plane(w, h, out)
    }

    private fun fromDng(raw: DngRaw, c: Int): Plane {
        val w2 = raw.width / 2
        val h2 = raw.height / 2
        val out = FloatArray(w2 * h2)
        val scale = FloatArray(4) { 1f / max(1f, raw.white - raw.black[it]) }
        val d = raw.data
        val ww = raw.width
        for (by in 0 until h2) {
            for (bx in 0 until w2) {
                var r = 0f; var g = 0f; var b = 0f
                for (p in 0 until 4) {
                    val x = bx * 2 + (p and 1)
                    val y = by * 2 + (p shr 1)
                    val v = ((d[y * ww + x].toInt() and 0xFFFF) - raw.black[p]) * scale[p]
                    when (raw.cfa[p]) {
                        0 -> r += v
                        1 -> g += v
                        else -> b += v
                    }
                }
                g *= 0.5f
                out[by * w2 + bx] = when (c) {
                    0 -> r
                    1 -> g
                    2 -> b
                    else -> (r + g + b) / 3f
                }
            }
        }
        return Plane(w2, h2, out)
    }

    private fun bin2(p: Plane): Plane {
        val w2 = p.w / 2
        val h2 = p.h / 2
        val out = FloatArray(w2 * h2)
        val s = p.data
        for (y in 0 until h2) {
            val r0 = (y * 2) * p.w
            val r1 = r0 + p.w
            for (x in 0 until w2) {
                val x0 = x * 2
                out[y * w2 + x] = (s[r0 + x0] + s[r0 + x0 + 1] + s[r1 + x0] + s[r1 + x0 + 1]) * 0.25f
            }
        }
        return Plane(w2, h2, out)
    }
}
