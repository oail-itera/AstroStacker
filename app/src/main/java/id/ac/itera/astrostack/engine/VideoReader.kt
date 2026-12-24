package id.ac.itera.astrostack.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.math.roundToInt

class VideoInfo(
    val width: Int, val height: Int, val rotation: Int,
    val durationMs: Long, val fps: Float, val frameCount: Int, val mime: String
)

/**
 * Membaca video (MP4/3GP/MKV; H.264/HEVC/AV1 sesuai dekoder HP) frame demi frame memakai MediaCodec,
 * lalu mengubah YUV → RGB 0..1 (BT.601/BT.709, rentang terbatas/penuh) dan memutar sesuai metadata.
 */
class VideoReader(private val ctx: Context, private val uri: Uri) : FrameStream {
    val info: VideoInfo
    override val w: Int
    override val h: Int
    override val frameCountEstimate: Int get() = info.frameCount

    // koefisien konversi warna (diperbarui dari format keluaran dekoder)
    private var full = false
    private var kr = 1.5748f
    private var kgu = 0.1873f
    private var kgv = 0.4681f
    private var kb = 1.8556f

    init {
        val (inf, fmt) = probe()
        info = inf
        if (inf.rotation == 90 || inf.rotation == 270) { w = inf.height; h = inf.width } else { w = inf.width; h = inf.height }
        setColor(fmt, inf.height)
    }

    /** Baca metadata video: ukuran, rotasi, durasi, fps, jumlah frame. */
    private fun probe(): Pair<VideoInfo, MediaFormat> {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, uri, null)
            val fmt = ex.getTrackFormat(findTrack(ex))
            val mw = fmt.getInteger(MediaFormat.KEY_WIDTH)
            val mh = fmt.getInteger(MediaFormat.KEY_HEIGHT)
            var rot = if (fmt.containsKey(MediaFormat.KEY_ROTATION)) fmt.getInteger(MediaFormat.KEY_ROTATION) else 0
            var dur = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) / 1000 else 0L
            var fps = 0f
            if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                fps = try { fmt.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() } catch (_: Exception) {
                    try { fmt.getFloat(MediaFormat.KEY_FRAME_RATE) } catch (_: Exception) { 0f }
                }
            }
            var count = 0
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(ctx, uri)
                if (rot == 0) rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                if (dur == 0L) dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                count = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() ?: 0
            } catch (_: Exception) {
            } finally {
                mmr.release()
            }
            if (count == 0 && fps > 0f) count = (dur * fps / 1000f).roundToInt()
            if (fps == 0f && count > 0 && dur > 0) fps = count * 1000f / dur
            rot = ((rot % 360) + 360) % 360
            return VideoInfo(mw, mh, rot, dur, fps, count, fmt.getString(MediaFormat.KEY_MIME) ?: "video/?") to fmt
        } finally {
            ex.release()
        }
    }

    private fun findTrack(ex: MediaExtractor): Int {
        for (i in 0 until ex.trackCount) {
            val m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (m.startsWith("video/")) return i
        }
        throw IllegalArgumentException("file tidak berisi trek video")
    }

    private fun setColor(fmt: MediaFormat, height: Int) {
        val std = if (fmt.containsKey(MediaFormat.KEY_COLOR_STANDARD)) fmt.getInteger(MediaFormat.KEY_COLOR_STANDARD) else 0
        val range = if (fmt.containsKey(MediaFormat.KEY_COLOR_RANGE)) fmt.getInteger(MediaFormat.KEY_COLOR_RANGE) else 0
        val bt709 = when (std) {
            MediaFormat.COLOR_STANDARD_BT709 -> true
            MediaFormat.COLOR_STANDARD_BT601_PAL, MediaFormat.COLOR_STANDARD_BT601_NTSC -> false
            else -> height >= 720
        }
        if (bt709) { kr = 1.5748f; kgu = 0.1873f; kgv = 0.4681f; kb = 1.8556f }
        else { kr = 1.402f; kgu = 0.344136f; kgv = 0.714136f; kb = 1.772f }
        if (range != 0) full = range == MediaFormat.COLOR_RANGE_FULL
    }

    override fun forEach(step: Int, onFrame: (index: Int, r: FloatArray, g: FloatArray, b: FloatArray) -> Boolean) {
        val ex = MediaExtractor()
        ex.setDataSource(ctx, uri, null)
        val track = findTrack(ex)
        ex.selectTrack(track)
        val fmt = ex.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        codec.configure(fmt, null, null, 0)
        codec.start()
        val r = FloatArray(w * h); val g = FloatArray(w * h); val b = FloatArray(w * h)
        val bi = MediaCodec.BufferInfo()
        var inputDone = false
        var outIndex = 0
        var stop = false
        try {
            while (!stop) {
                if (!inputDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = codec.getInputBuffer(ii)!!
                        val sz = ex.readSampleData(buf, 0)
                        if (sz < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(ii, 0, sz, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(bi, 10_000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    setColor(codec.outputFormat, info.height)
                } else if (oi >= 0) {
                    val eos = (bi.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    if (bi.size > 0) {
                        if (outIndex % step == 0) {
                            val img = codec.getOutputImage(oi)
                            if (img != null) {
                                convertImage(img, r, g, b)
                                img.close()
                            } else {
                                convertBuffer(codec.getOutputBuffer(oi)!!, codec.outputFormat, r, g, b)
                            }
                            if (!onFrame(outIndex, r, g, b)) stop = true
                        }
                        outIndex++
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (eos) stop = true
                }
            }
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            codec.release()
            ex.release()
        }
    }

    /** Tulis piksel (x, y) dekoder ke posisi sesuai rotasi tampilan. */
    private inline fun put(x: Int, y: Int, cw: Int, ch: Int, rr: Float, gg: Float, bb: Float, r: FloatArray, g: FloatArray, b: FloatArray) {
        val i = when (info.rotation) {
            90 -> x * w + (ch - 1 - y)
            180 -> (ch - 1 - y) * w + (cw - 1 - x)
            270 -> (cw - 1 - x) * w + y
            else -> y * w + x
        }
        r[i] = rr; g[i] = gg; b[i] = bb
    }

    private fun convertImage(img: Image, r: FloatArray, g: FloatArray, b: FloatArray) {
        val crop = img.cropRect
        val cw = minOf(crop.width(), info.width)
        val ch = minOf(crop.height(), info.height)
        val py = img.planes[0]; val pu = img.planes[1]; val pv = img.planes[2]
        val yb = py.buffer; val ub = pu.buffer; val vb = pv.buffer
        val yr = py.rowStride; val yp = py.pixelStride
        val ur = pu.rowStride; val up = pu.pixelStride
        val vr = pv.rowStride; val vp = pv.pixelStride
        val ox = crop.left; val oy = crop.top
        for (y in 0 until ch) {
            val yRow = (y + oy) * yr
            val cy = (y + oy) / 2
            for (x in 0 until cw) {
                val yy = yb.get(yRow + (x + ox) * yp).toInt() and 0xFF
                val cx = (x + ox) / 2
                val u = ub.get(cy * ur + cx * up).toInt() and 0xFF
                val v = vb.get(cy * vr + cx * vp).toInt() and 0xFF
                convertPixel(x, y, cw, ch, yy, u, v, r, g, b)
            }
        }
    }

    /** Cadangan bila getOutputImage tidak tersedia: I420 (planar) atau NV12 (semi-planar). */
    private fun convertBuffer(buf: ByteBuffer, of: MediaFormat, r: FloatArray, g: FloatArray, b: FloatArray) {
        val color = of.getInteger(MediaFormat.KEY_COLOR_FORMAT)
        val stride = if (of.containsKey(MediaFormat.KEY_STRIDE)) of.getInteger(MediaFormat.KEY_STRIDE) else info.width
        val slice = if (of.containsKey(MediaFormat.KEY_SLICE_HEIGHT)) of.getInteger(MediaFormat.KEY_SLICE_HEIGHT) else info.height
        val cw = info.width; val ch = info.height
        val ySize = stride * maxOf(slice, ch)
        when (color) {
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar -> {
                val cs = stride / 2
                val uOff = ySize
                val vOff = ySize + cs * (maxOf(slice, ch) / 2)
                for (y in 0 until ch) for (x in 0 until cw) {
                    val yy = buf.get(y * stride + x).toInt() and 0xFF
                    val u = buf.get(uOff + (y / 2) * cs + x / 2).toInt() and 0xFF
                    val v = buf.get(vOff + (y / 2) * cs + x / 2).toInt() and 0xFF
                    convertPixel(x, y, cw, ch, yy, u, v, r, g, b)
                }
            }
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar -> {
                for (y in 0 until ch) for (x in 0 until cw) {
                    val yy = buf.get(y * stride + x).toInt() and 0xFF
                    val c = ySize + (y / 2) * stride + (x / 2) * 2
                    val u = buf.get(c).toInt() and 0xFF
                    val v = buf.get(c + 1).toInt() and 0xFF
                    convertPixel(x, y, cw, ch, yy, u, v, r, g, b)
                }
            }
            else -> throw IllegalStateException("format warna dekoder ($color) belum didukung di HP ini")
        }
    }

    private fun convertPixel(x: Int, y: Int, cw: Int, ch: Int, yy: Int, u: Int, v: Int, r: FloatArray, g: FloatArray, b: FloatArray) {
        val yl = if (full) yy / 255f else (yy - 16) / 219f
        val cb = if (full) (u - 128) / 255f else (u - 128) / 224f
        val cr = if (full) (v - 128) / 255f else (v - 128) / 224f
        put(
            x, y, cw, ch,
            (yl + kr * cr).coerceIn(0f, 1f),
            (yl - kgu * cb - kgv * cr).coerceIn(0f, 1f),
            (yl + kb * cb).coerceIn(0f, 1f),
            r, g, b
        )
    }

    /**
     * Timelapse: simpan setiap frame ke-[step] sebagai JPEG berkualitas tinggi di [dir]
     * (frame_00001.jpg, …) agar bisa diproses mesin stacking/star trail biasa.
     */
    fun extractJpegs(dir: File, step: Int, maxFrames: Int, progress: (Int) -> Unit, check: () -> Unit): List<File> {
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        val out = ArrayList<File>()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = IntArray(w)
        try {
            forEach(step) { _, r, g, b ->
                check()
                for (y in 0 until h) {
                    val o = y * w
                    for (x in 0 until w) {
                        val rr = (r[o + x] * 255f + 0.5f).toInt()
                        val gg = (g[o + x] * 255f + 0.5f).toInt()
                        val bb = (b[o + x] * 255f + 0.5f).toInt()
                        row[x] = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
                    }
                    bmp.setPixels(row, 0, w, 0, y, w, 1)
                }
                val f = File(dir, "frame_%05d.jpg".format(out.size + 1))
                FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 97, it) }
                out.add(f)
                progress(out.size)
                out.size < maxFrames
            }
        } finally {
            bmp.recycle()
        }
        return out
    }
}
