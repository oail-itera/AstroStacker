package id.ac.itera.astrostack.engine

import kotlin.math.min

/** Data mentah Bayer dari DNG. cfa[p]: 0=R, 1=G, 2=B untuk posisi p = (y%2)*2 + (x%2). */
class DngRaw(
    val width: Int,
    val height: Int,
    val data: ShortArray,
    val cfa: IntArray,
    val black: FloatArray,
    val white: Float
)

/**
 * Pembaca DNG minimal untuk DNG ponsel (Camera2 / DngCreator):
 * CFA Bayer 2x2, tanpa kompresi, 8 atau 16 bit, strip atau tile.
 * DNG yang tidak didukung melempar [UnsupportedDng] dan loader memakai decoder Android.
 */
object DngReader {
    class UnsupportedDng(msg: String) : Exception(msg)

    private class Entry(val type: Int, val count: Int, val pos: Int)

    private class Buf(val b: ByteArray, val le: Boolean) {
        fun u8(p: Int): Int = b[p].toInt() and 0xFF
        fun u16(p: Int): Int =
            if (le) u8(p) or (u8(p + 1) shl 8) else (u8(p) shl 8) or u8(p + 1)
        fun u32(p: Int): Long =
            if (le) u8(p).toLong() or (u8(p + 1).toLong() shl 8) or
                    (u8(p + 2).toLong() shl 16) or (u8(p + 3).toLong() shl 24)
            else (u8(p).toLong() shl 24) or (u8(p + 1).toLong() shl 16) or
                    (u8(p + 2).toLong() shl 8) or u8(p + 3).toLong()
        fun u64(p: Int): Long =
            if (le) u32(p) or (u32(p + 4) shl 32) else (u32(p) shl 32) or u32(p + 4)
    }

    //                      0  1  2  3  4  5  6  7  8  9 10 11 12 13
    private val typeSize = intArrayOf(0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8, 4)

    fun isTiff(b: ByteArray): Boolean = b.size > 8 && (
            (b[0] == 'I'.code.toByte() && b[1] == 'I'.code.toByte() && b[2].toInt() == 42 && b[3].toInt() == 0) ||
            (b[0] == 'M'.code.toByte() && b[1] == 'M'.code.toByte() && b[2].toInt() == 0 && b[3].toInt() == 42))

    fun read(bytes: ByteArray): DngRaw {
        if (!isTiff(bytes)) throw UnsupportedDng("bukan file TIFF/DNG")
        val buf = Buf(bytes, bytes[0] == 'I'.code.toByte())

        // Kumpulkan semua IFD (rantai utama + SubIFD)
        val ifds = ArrayList<Map<Int, Entry>>()
        val pending = ArrayDeque<Long>()
        val seen = HashSet<Long>()
        pending.add(buf.u32(4))
        while (pending.isNotEmpty() && ifds.size < 64) {
            val off = pending.removeFirst()
            if (off <= 0 || off + 2 > bytes.size || !seen.add(off)) continue
            val o = off.toInt()
            val n = buf.u16(o)
            if (o + 2 + n * 12 + 4 > bytes.size) continue
            val map = HashMap<Int, Entry>()
            for (k in 0 until n) {
                val e = o + 2 + k * 12
                val tag = buf.u16(e)
                val type = buf.u16(e + 2)
                val cnt = buf.u32(e + 4)
                if (type !in 1..13 || cnt <= 0 || cnt > Int.MAX_VALUE) continue
                val size = typeSize[type].toLong() * cnt
                val pos = if (size <= 4) e + 8L else buf.u32(e + 8)
                if (pos < 0 || pos + size > bytes.size) continue
                map[tag] = Entry(type, cnt.toInt(), pos.toInt())
            }
            ifds.add(map)
            map[330]?.let { s -> for (v in values(buf, s)) pending.add(v.toLong()) }
            pending.add(buf.u32(o + 2 + n * 12))
        }

        val raw = ifds.firstOrNull { m -> m[262]?.let { values(buf, it)[0].toInt() } == 32803 }
            ?: throw UnsupportedDng("data mentah CFA tidak ditemukan")
        fun num(tag: Int): DoubleArray? = raw[tag]?.let { values(buf, it) }

        val w = num(256)?.get(0)?.toInt() ?: throw UnsupportedDng("lebar gambar tidak ada")
        val h = num(257)?.get(0)?.toInt() ?: throw UnsupportedDng("tinggi gambar tidak ada")
        val compression = num(259)?.get(0)?.toInt() ?: 1
        if (compression != 1 && compression != 7) throw UnsupportedDng("DNG terkompresi (kode $compression) belum didukung")
        val ljpeg = compression == 7
        val bps = num(258)?.get(0)?.toInt() ?: 16
        if (!ljpeg && bps != 16 && bps != 8) throw UnsupportedDng("$bps-bit belum didukung")
        val spp = num(277)?.get(0)?.toInt() ?: 1
        if (spp != 1) throw UnsupportedDng("bukan CFA satu kanal")

        val dim = num(33421)
        if (dim != null && (dim[0].toInt() != 2 || dim[1].toInt() != 2))
            throw UnsupportedDng("pola CFA bukan 2x2")
        val pat = num(33422) ?: throw UnsupportedDng("pola CFA tidak ada")
        if (pat.size < 4) throw UnsupportedDng("pola CFA tidak lengkap")
        val cfa = IntArray(4) { pat[it].toInt() }
        if (cfa.count { it == 0 } != 1 || cfa.count { it == 1 } != 2 || cfa.count { it == 2 } != 1)
            throw UnsupportedDng("pola CFA bukan Bayer RGB")

        val white = (num(50717)?.get(0) ?: ((1 shl minOf(bps, 16)) - 1).toDouble()).toFloat()
        val black = FloatArray(4)
        val bl = num(50714)
        val blDim = num(50713)
        if (bl != null) {
            if (bl.size >= 4 && blDim != null && blDim[0].toInt() == 2 && blDim[1].toInt() == 2) {
                for (i in 0 until 4) black[i] = bl[i].toFloat()
            } else {
                black.fill(bl[0].toFloat())
            }
        }

        val bytesPer = bps / 8
        val data = ShortArray(w * h)
        val strips = num(273)
        if (ljpeg) {
            // Lossless JPEG: tiap strip/tile adalah satu aliran JPEG; sampel mengisi area baris demi baris.
            val tileOff = num(324)
            val offs: DoubleArray
            val counts: DoubleArray
            val tw: Int
            val tl: Int
            if (tileOff != null) {
                offs = tileOff
                counts = num(325) ?: throw UnsupportedDng("TileByteCounts tidak ada")
                tw = num(322)?.get(0)?.toInt() ?: throw UnsupportedDng("lebar tile tidak ada")
                tl = num(323)?.get(0)?.toInt() ?: throw UnsupportedDng("tinggi tile tidak ada")
            } else {
                offs = strips ?: throw UnsupportedDng("tidak ada strip/tile")
                counts = num(279) ?: throw UnsupportedDng("StripByteCounts tidak ada")
                tw = w
                tl = num(278)?.get(0)?.toInt()?.coerceAtMost(h) ?: h
            }
            val across = (w + tw - 1) / tw
            for (t in offs.indices) {
                val jr = try {
                    LosslessJpeg.decode(bytes, offs[t].toInt(), counts[t].toInt())
                } catch (e: Exception) {
                    throw UnsupportedDng("gagal dekode lossless JPEG: ${e.message}")
                }
                val tx = (t % across) * tw
                val ty = (t / across) * tl
                val smp = jr.samples
                for (i in smp.indices) {
                    val y = ty + i / tw
                    val x = tx + i % tw
                    if (y < h && x < w && i / tw < tl) data[y * w + x] = smp[i]
                }
            }
        } else if (strips != null) {
            val rps = num(278)?.get(0)?.toInt() ?: h
            var y = 0
            for (s in strips.indices) {
                if (y >= h) break
                val rows = min(rps, h - y)
                val p = strips[s].toLong()
                if (p + rows.toLong() * w * bytesPer > bytes.size) throw UnsupportedDng("data strip terpotong")
                var pi = p.toInt()
                for (r in 0 until rows) {
                    val o = (y + r) * w
                    for (x in 0 until w) {
                        data[o + x] = (if (bytesPer == 2) buf.u16(pi) else buf.u8(pi)).toShort()
                        pi += bytesPer
                    }
                }
                y += rows
            }
        } else {
            val tiles = num(324) ?: throw UnsupportedDng("tidak ada strip/tile")
            val tw = num(322)?.get(0)?.toInt() ?: throw UnsupportedDng("lebar tile tidak ada")
            val tl = num(323)?.get(0)?.toInt() ?: throw UnsupportedDng("tinggi tile tidak ada")
            val across = (w + tw - 1) / tw
            for (t in tiles.indices) {
                val tx = (t % across) * tw
                val ty = (t / across) * tl
                val base = tiles[t].toLong()
                if (base + tw.toLong() * tl * bytesPer > bytes.size) throw UnsupportedDng("data tile terpotong")
                for (r in 0 until tl) {
                    val y = ty + r
                    if (y >= h) break
                    var pi = (base + r.toLong() * tw * bytesPer).toInt()
                    for (c in 0 until tw) {
                        val x = tx + c
                        if (x < w) data[y * w + x] = (if (bytesPer == 2) buf.u16(pi) else buf.u8(pi)).toShort()
                        pi += bytesPer
                    }
                }
            }
        }
        return DngRaw(w, h, data, cfa, black, white)
    }

    private fun values(buf: Buf, e: Entry): DoubleArray {
        val sz = typeSize[e.type]
        return DoubleArray(e.count) { i -> value(buf, e.type, e.pos + i * sz) }
    }

    private fun value(buf: Buf, type: Int, p: Int): Double = when (type) {
        1, 2, 7 -> buf.u8(p).toDouble()
        6 -> buf.b[p].toDouble()
        3 -> buf.u16(p).toDouble()
        8 -> buf.u16(p).toShort().toDouble()
        4, 13 -> buf.u32(p).toDouble()
        9 -> buf.u32(p).toInt().toDouble()
        5 -> { val d = buf.u32(p + 4); if (d == 0L) 0.0 else buf.u32(p).toDouble() / d }
        10 -> { val d = buf.u32(p + 4).toInt(); if (d == 0) 0.0 else buf.u32(p).toInt().toDouble() / d }
        11 -> Float.fromBits(buf.u32(p).toInt()).toDouble()
        12 -> Double.fromBits(buf.u64(p))
        else -> 0.0
    }
}
