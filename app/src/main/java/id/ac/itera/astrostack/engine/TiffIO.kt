package id.ac.itera.astrostack.engine

import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.min

/** Sumber gambar yang dibaca baris demi baris (hemat memori untuk resolusi penuh). Nilai 0..1. */
interface ImageSource {
    val w: Int
    val h: Int
    /** true = data linear (TIFF 16/32-bit hasil stack); false = sudah di-stretch (JPEG/PNG/8-bit). */
    val linear: Boolean
    fun readRows(onRow: (y: Int, r: FloatArray, g: FloatArray, b: FloatArray) -> Unit)
}

/** Penulis TIFF RGB 16-bit tanpa kompresi, baris demi baris. */
class Tiff16Writer(private val out: OutputStream, private val w: Int, h: Int) {
    private val row = ByteBuffer.allocate(w * 6).order(ByteOrder.LITTLE_ENDIAN)

    init {
        out.write(header(w, h))
    }

    /** Nilai dikali [scale] lalu dipotong ke 0..65535. */
    fun writeRow(r: FloatArray, g: FloatArray, b: FloatArray, scale: Float) {
        row.clear()
        for (x in 0 until w) {
            row.putShort(q(r[x], scale)).putShort(q(g[x], scale)).putShort(q(b[x], scale))
        }
        out.write(row.array(), 0, w * 6)
    }

    private fun q(v: Float, scale: Float): Short =
        (if (v.isNaN()) 0 else (v * scale + 0.5f).toInt().coerceIn(0, 65535)).toShort()

    companion object {
        private const val HEADER = 192

        fun header(w: Int, h: Int): ByteArray {
            val hdr = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN)
            hdr.put('I'.code.toByte()).put('I'.code.toByte()).putShort(42).putInt(8)
            hdr.putShort(13)
            fun entry(tag: Int, type: Int, count: Int, value: Int) {
                hdr.putShort(tag.toShort()).putShort(type.toShort()).putInt(count)
                if (type == 3 && count == 1) hdr.putShort(value.toShort()).putShort(0) else hdr.putInt(value)
            }
            entry(256, 4, 1, w)                 // ImageWidth
            entry(257, 4, 1, h)                 // ImageLength
            entry(258, 3, 3, 170)               // BitsPerSample -> offset
            entry(259, 3, 1, 1)                 // Compression: none
            entry(262, 3, 1, 2)                 // Photometric: RGB
            entry(273, 4, 1, HEADER)            // StripOffsets
            entry(277, 3, 1, 3)                 // SamplesPerPixel
            entry(278, 4, 1, h)                 // RowsPerStrip
            entry(279, 4, 1, w * h * 6)         // StripByteCounts
            entry(282, 5, 1, 176)               // XResolution -> offset
            entry(283, 5, 1, 184)               // YResolution -> offset
            entry(284, 3, 1, 1)                 // PlanarConfig: chunky
            entry(296, 3, 1, 2)                 // ResolutionUnit: inch
            hdr.putInt(0)
            hdr.position(170)
            hdr.putShort(16).putShort(16).putShort(16)
            hdr.position(176)
            hdr.putInt(72).putInt(1).putInt(72).putInt(1)
            return hdr.array()
        }
    }
}

/** Pembaca TIFF tanpa kompresi: 8/16-bit integer atau 32-bit float, RGB atau mono (Siril, PixInsight, AstroStacker). */
class TiffSource(private val file: File) : ImageSource {
    override val w: Int
    override val h: Int
    override val linear: Boolean
    private val bps: Int
    private val spp: Int
    private val isFloat: Boolean
    private val offsets: LongArray
    private val rps: Int
    private val order: ByteOrder

    init {
        val buf = map()
        order = if (buf.get(0) == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        buf.order(order)
        val ifd = buf.getInt(4)
        val n = buf.getShort(ifd).toInt() and 0xFFFF
        val tags = HashMap<Int, LongArray>()
        for (k in 0 until n) {
            val e = ifd + 2 + k * 12
            val tag = buf.getShort(e).toInt() and 0xFFFF
            val type = buf.getShort(e + 2).toInt() and 0xFFFF
            val cnt = buf.getInt(e + 4)
            val size = when (type) {
                1, 2, 6, 7 -> 1
                3, 8 -> 2
                4, 9 -> 4
                else -> continue
            }
            val pos = if (size * cnt <= 4) e + 8 else buf.getInt(e + 8)
            tags[tag] = LongArray(cnt) { i ->
                when (size) {
                    1 -> buf.get(pos + i).toLong() and 0xFF
                    2 -> buf.getShort(pos + i * 2).toLong() and 0xFFFF
                    else -> buf.getInt(pos + i * 4).toLong() and 0xFFFFFFFFL
                }
            }
        }
        fun t(tag: Int, def: Long? = null): Long =
            tags[tag]?.get(0) ?: def ?: throw IllegalArgumentException("tag TIFF $tag tidak ada")

        w = t(256).toInt()
        h = t(257).toInt()
        bps = t(258, 8).toInt()
        spp = t(277, 1).toInt()
        if (t(262, 2) == 32803L) throw IllegalArgumentException("file ini data mentah CFA (DNG)")
        if (t(259, 1) != 1L) throw IllegalArgumentException("TIFF terkompresi belum didukung")
        if (t(284, 1) != 1L) throw IllegalArgumentException("TIFF planar belum didukung")
        isFloat = t(339, 1) == 3L
        if (!(bps == 8 || bps == 16 || (bps == 32 && isFloat)))
            throw IllegalArgumentException("TIFF $bps-bit belum didukung")
        offsets = tags[273] ?: throw IllegalArgumentException("TIFF tanpa strip")
        rps = min(t(278, h.toLong()), h.toLong()).toInt()
        linear = bps > 8
    }

    private fun map(): MappedByteBuffer =
        RandomAccessFile(file, "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()) }

    override fun readRows(onRow: (y: Int, r: FloatArray, g: FloatArray, b: FloatArray) -> Unit) {
        val buf = map()
        buf.order(order)
        val r = FloatArray(w); val g = FloatArray(w); val b = FloatArray(w)
        val bpp = bps / 8
        val stride = w * spp * bpp
        val color = spp >= 3
        var y = 0
        for (off in offsets) {
            var p = off.toInt()
            for (k in 0 until rps) {
                if (y >= h) break
                var q = p
                for (x in 0 until w) {
                    val v0 = sample(buf, q)
                    r[x] = v0
                    if (color) {
                        g[x] = sample(buf, q + bpp)
                        b[x] = sample(buf, q + 2 * bpp)
                    } else {
                        g[x] = v0; b[x] = v0
                    }
                    q += spp * bpp
                }
                onRow(y, r, g, b)
                y++
                p += stride
            }
            if (y >= h) break
        }
    }

    private var rowBuf: MappedByteBuffer? = null

    /** Baca satu baris secara acak (untuk menggabungkan dua sumber baris demi baris). */
    fun readRowAt(y: Int, r: FloatArray, g: FloatArray, b: FloatArray) {
        val buf = rowBuf ?: map().also { it.order(order); rowBuf = it }
        val bpp = bps / 8
        val stride = w * spp * bpp
        val strip = y / rps
        var q = offsets[strip].toInt() + (y - strip * rps) * stride
        val color = spp >= 3
        for (x in 0 until w) {
            val v0 = sample(buf, q)
            r[x] = v0
            if (color) {
                g[x] = sample(buf, q + bpp)
                b[x] = sample(buf, q + 2 * bpp)
            } else {
                g[x] = v0; b[x] = v0
            }
            q += spp * bpp
        }
    }

    private fun sample(buf: ByteBuffer, pos: Int): Float = when (bps) {
        8 -> (buf.get(pos).toInt() and 0xFF) / 255f
        16 -> (buf.getShort(pos).toInt() and 0xFFFF) / 65535f
        else -> buf.getFloat(pos)
    }
}
