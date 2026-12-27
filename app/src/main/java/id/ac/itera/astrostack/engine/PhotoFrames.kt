package id.ac.itera.astrostack.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.max

/** Foto terpilih beserta nama dan waktu ambilnya. */
class PhotoItem(val uri: Uri, val name: String, val time: Long?)

/**
 * Memuat foto untuk timelapse sebagai gambar siap tampil. JPEG/HEIF dipakai apa adanya; DNG di-stretch dengan
 * pengaturan yang dihitung sekali dari foto acuan, sehingga kecerahan dan warna tidak berkedip antar-frame.
 */
class PhotoFrames(private val ctx: Context) {
    /** Putaran tambahan dari pengguna (0/90/180/270), bila tanda orientasi foto salah. */
    @Volatile var turn = 0
    private var params: EditParams? = null
    private var bg = FloatArray(3)

    /** Baca nama + waktu ambil (EXIF). */
    fun describe(uri: Uri): PhotoItem {
        var name = uri.lastPathSegment ?: "foto"
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { name = it }
            }
        } catch (_: Exception) {
        }
        val time = try {
            ctx.contentResolver.openInputStream(uri)?.use { exifTime(ExifInterface(it)) }
        } catch (_: Exception) {
            null
        }
        return PhotoItem(uri, name, time)
    }

    private fun exifTime(e: ExifInterface): Long? {
        val s = e.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: e.getAttribute(ExifInterface.TAG_DATETIME) ?: return null
        val base = try {
            SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(s.trim())?.time
        } catch (_: Exception) {
            null
        } ?: return null
        val sub = e.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL)?.trim()?.take(3)?.padEnd(3, '0')?.toLongOrNull() ?: 0L
        return if (base > 0) base + sub else null
    }

    /** Urutkan menurut waktu ambil bila semua foto punya; jika tidak, menurut nama file. */
    fun sort(items: List<PhotoItem>): Pair<List<PhotoItem>, Boolean> {
        val byName = Comparator<PhotoItem> { a, b -> TimelapseMath.naturalOrder.compare(a.name, b.name) }
        val timed = items.isNotEmpty() && items.all { it.time != null }
        return if (timed) items.sortedWith(compareBy<PhotoItem> { it.time!! }.then(byName)) to true
        else items.sortedWith(byName) to false
    }

    /** Hitung stretch DNG dari foto acuan (tidak berpengaruh pada JPEG/HEIF). */
    fun calibrate(uri: Uri) {
        params = null
        val b = read(uri)
        if (!DngReader.isTiff(b)) return
        val s = try { linear(DngReader.read(b)) } catch (_: DngReader.UnsupportedDng) { return }
        bg = AutoEdit.background(s)
        var p = EditParams(neutralize = true, saturation = 1.2f)
        AutoEdit.starWhiteBalance(s, bg)?.let { p = p.copy(gainR = it.first, gainB = it.second) }
        params = AutoEdit.stretch(s, p, bg)
    }

    /** @param minShort sisi pendek minimum yang dibutuhkan; 0 = resolusi penuh (dibatasi ±12 MP). */
    fun load(uri: Uri, minShort: Int): Packed = rotate(decode(uri, minShort), turn)

    private fun decode(uri: Uri, minShort: Int): Packed {
        val b = read(uri)
        if (DngReader.isTiff(b)) {
            try {
                return rotate(develop(linear(DngReader.read(b))), orientation(b))
            } catch (_: DngReader.UnsupportedDng) {
                // coba decoder Android di bawah
            }
        }
        val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(b))) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            val h = info.size.height
            val n = if (minShort > 0) minOf(w, h) / minShort else (max(w, h) + 4199) / 4200
            if (n > 1) d.setTargetSampleSize(n)
        }
        val c = if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, false).also { bmp.recycle() }
        val px = IntArray(c.width * c.height)
        c.getPixels(px, 0, c.width, 0, 0, c.width, c.height)
        return Packed(c.width, c.height, px).also { c.recycle() }
    }

    /** Sudut putar (0/90/180/270) dari EXIF; JPEG/HEIF sudah diputar oleh ImageDecoder, DNG belum. */
    private fun orientation(b: ByteArray): Int = try {
        when (ExifInterface(ByteArrayInputStream(b)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    } catch (_: Exception) {
        0
    }

    private fun rotate(s: Packed, deg: Int): Packed {
        if (deg == 0) return s
        val w = if (deg == 180) s.w else s.h
        val h = if (deg == 180) s.h else s.w
        val o = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) o[y * w + x] = when (deg) {
            90 -> s.px[(s.h - 1 - x) * s.w + y]
            180 -> s.px[(s.h - 1 - y) * s.w + s.w - 1 - x]
            else -> s.px[x * s.w + s.w - 1 - y]
        }
        return Packed(w, h, o)
    }

    private fun read(uri: Uri): ByteArray =
        ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IllegalStateException("tidak bisa membuka file")

    /** Debayer superpixel 2×2 → RGB linear 0..1. */
    private fun linear(raw: DngRaw): Rgb {
        val w = raw.width / 2
        val h = raw.height / 2
        val r = FloatArray(w * h); val g = FloatArray(w * h); val b = FloatArray(w * h)
        val k = FloatArray(4) { 1f / max(1f, raw.white - raw.black[it]) }
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            for (p in 0 until 4) {
                val v = ((raw.data[(2 * y + (p shr 1)) * raw.width + 2 * x + (p and 1)].toInt() and 0xFFFF) - raw.black[p]) * k[p]
                when (raw.cfa[p]) { 0 -> r[i] += v; 1 -> g[i] += 0.5f * v; else -> b[i] += v }
            }
        }
        return Rgb(w, h, r, g, b)
    }

    private fun develop(s: Rgb): Packed {
        val p = params ?: run {
            bg = AutoEdit.background(s)
            AutoEdit.stretch(s, EditParams(neutralize = true), bg).also { params = it }
        }
        val pipe = Pipeline(p, bg)
        val o = FloatArray(3)
        return Packed(s.w, s.h, IntArray(s.w * s.h) {
            pipe.apply(s.r[it], s.g[it], s.b[it], 0.0, o)
            (0xFF shl 24) or ((o[0] * 255f + 0.5f).toInt() shl 16) or ((o[1] * 255f + 0.5f).toInt() shl 8) or (o[2] * 255f + 0.5f).toInt()
        })
    }
}
