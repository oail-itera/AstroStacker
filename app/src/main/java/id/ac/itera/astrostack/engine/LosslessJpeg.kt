package id.ac.itera.astrostack.engine

/**
 * Decoder Lossless JPEG (ITU T.81 proses 14, SOF3) seperti yang dipakai DNG terkompresi
 * (compression = 7), misalnya DNG dari GCam, Lightroom mobile, dan banyak aplikasi kamera.
 * Mendukung prediktor 1–7, beberapa komponen (interleaved), point transform, dan restart marker.
 * Hasil: sampel berurutan baris demi baris, panjang = Y * X * Nc.
 */
object LosslessJpeg {
    class Result(val width: Int, val height: Int, val comps: Int, val samples: ShortArray) {
        /** Jumlah sampel per baris "datar" = X * Nc (biasanya sama dengan lebar tile DNG). */
        val rowLength: Int get() = width * comps
    }

    private class Huff(counts: IntArray, values: IntArray) {
        /** Tabel cari 16-bit: (panjang kode shl 8) or nilai; 0 = kode tidak valid. */
        val lut = IntArray(1 shl 16)

        init {
            var code = 0
            var k = 0
            for (len in 1..16) {
                for (i in 0 until counts[len - 1]) {
                    val v = values[k++]
                    val shift = 16 - len
                    val start = code shl shift
                    val end = start + (1 shl shift)
                    for (j in start until end) lut[j] = (len shl 8) or v
                    code++
                }
                code = code shl 1
            }
        }
    }

    private class Bits(private val b: ByteArray, var pos: Int, private val end: Int) {
        private var acc = 0L
        private var n = 0
        private var hitMarker = false

        private fun fill() {
            while (n <= 56) {
                var byte = 0
                if (!hitMarker && pos < end) {
                    byte = b[pos].toInt() and 0xFF
                    if (byte == 0xFF) {
                        val next = if (pos + 1 < end) b[pos + 1].toInt() and 0xFF else 0
                        if (next == 0x00) {
                            pos += 2
                        } else {
                            hitMarker = true   // marker (mis. RST/EOI): isi nol
                            byte = 0
                        }
                    } else {
                        pos++
                    }
                }
                acc = acc or (byte.toLong() shl (56 - n))
                n += 8
            }
        }

        fun peek16(): Int {
            if (n < 16) fill()
            return ((acc ushr 48) and 0xFFFF).toInt()
        }

        fun skip(k: Int) {
            acc = acc shl k
            n -= k
        }

        fun get(k: Int): Int {
            if (k == 0) return 0
            if (n < k) fill()
            val v = ((acc ushr (64 - k)) and ((1L shl k) - 1)).toInt()
            skip(k)
            return v
        }

        /** Untuk restart marker: buang sisa bit, lewati RSTn. */
        fun restart() {
            acc = 0; n = 0
            hitMarker = false
            while (pos + 1 < end) {
                if ((b[pos].toInt() and 0xFF) == 0xFF) {
                    val m = b[pos + 1].toInt() and 0xFF
                    if (m in 0xD0..0xD7) { pos += 2; return }
                }
                pos++
            }
        }
    }

    fun decode(b: ByteArray, start: Int, length: Int): Result {
        val end = minOf(b.size, start + length)
        fun u16(p: Int) = ((b[p].toInt() and 0xFF) shl 8) or (b[p + 1].toInt() and 0xFF)
        var p = start
        if (u16(p) != 0xFFD8) throw IllegalArgumentException("bukan JPEG (SOI tidak ada)")
        p += 2
        val tables = arrayOfNulls<Huff>(4)
        var precision = 0; var height = 0; var width = 0; var nc = 0
        val compTable = IntArray(4)
        var predictor = 1; var pt = 0; var restartInterval = 0
        var scanStart = -1
        while (p + 4 <= end) {
            if ((b[p].toInt() and 0xFF) != 0xFF) { p++; continue }
            val m = b[p + 1].toInt() and 0xFF
            if (m == 0xFF) { p++; continue }
            val len = u16(p + 2)
            val seg = p + 4
            when (m) {
                0xC3 -> {
                    precision = b[seg].toInt() and 0xFF
                    height = u16(seg + 1)
                    width = u16(seg + 3)
                    nc = b[seg + 5].toInt() and 0xFF
                    if (nc !in 1..4) throw IllegalArgumentException("jumlah komponen $nc tidak didukung")
                }
                0xC0, 0xC1, 0xC2 -> throw IllegalArgumentException("bukan lossless JPEG")
                0xC4 -> {
                    var q = seg
                    while (q < p + 2 + len) {
                        val id = b[q].toInt() and 0x0F
                        val counts = IntArray(16) { b[q + 1 + it].toInt() and 0xFF }
                        val total = counts.sum()
                        val values = IntArray(total) { b[q + 17 + it].toInt() and 0xFF }
                        tables[id and 3] = Huff(counts, values)
                        q += 17 + total
                    }
                }
                0xDD -> restartInterval = u16(seg)
                0xDA -> {
                    val ns = b[seg].toInt() and 0xFF
                    for (i in 0 until ns) {
                        val sel = b[seg + 2 + i * 2].toInt() and 0xFF
                        compTable[i] = (sel shr 4) and 3
                    }
                    val q = seg + 1 + ns * 2
                    predictor = b[q].toInt() and 0xFF
                    pt = b[q + 2].toInt() and 0x0F
                    scanStart = p + 2 + len
                }
            }
            if (scanStart >= 0) break
            p += 2 + len
        }
        if (scanStart < 0 || width == 0 || height == 0) throw IllegalArgumentException("header lossless JPEG tidak lengkap")

        val huffs = Array(nc) { tables[compTable[it]] ?: throw IllegalArgumentException("tabel Huffman tidak ada") }
        val rowLen = width * nc
        val out = ShortArray(rowLen * height)
        val bits = Bits(b, scanStart, end)
        val initPred = 1 shl (precision - pt - 1)
        var mcuCount = 0
        var resetRow = true   // baris pertama / setelah restart: prediksi khusus

        for (y in 0 until height) {
            val row = y * rowLen
            for (x in 0 until width) {
                if (restartInterval > 0 && mcuCount == restartInterval) {
                    bits.restart()
                    mcuCount = 0
                    resetRow = true
                }
                for (c in 0 until nc) {
                    // dekode selisih
                    val h = huffs[c]
                    val e = h.lut[bits.peek16()]
                    if (e == 0) throw IllegalArgumentException("kode Huffman tidak valid")
                    bits.skip(e shr 8)
                    val s = e and 0xFF
                    val diff = when (s) {
                        0 -> 0
                        16 -> 32768
                        else -> {
                            val v = bits.get(s)
                            if (v < (1 shl (s - 1))) v - (1 shl s) + 1 else v
                        }
                    }
                    val i = row + x * nc + c
                    val pred: Int = when {
                        resetRow && x == 0 -> initPred
                        resetRow -> out[i - nc].toInt() and 0xFFFF
                        x == 0 -> out[i - rowLen].toInt() and 0xFFFF
                        else -> {
                            val ra = out[i - nc].toInt() and 0xFFFF
                            val rb = out[i - rowLen].toInt() and 0xFFFF
                            val rc = out[i - rowLen - nc].toInt() and 0xFFFF
                            when (predictor) {
                                1 -> ra
                                2 -> rb
                                3 -> rc
                                4 -> ra + rb - rc
                                5 -> ra + ((rb - rc) shr 1)
                                6 -> rb + ((ra - rc) shr 1)
                                7 -> (ra + rb) shr 1
                                else -> ra
                            }
                        }
                    }
                    out[i] = ((pred + diff) and 0xFFFF).toShort()
                }
                mcuCount++
            }
            resetRow = false
        }
        if (pt > 0) for (i in out.indices) out[i] = ((out[i].toInt() and 0xFFFF) shl pt).toShort()
        return Result(width, height, nc, out)
    }
}
