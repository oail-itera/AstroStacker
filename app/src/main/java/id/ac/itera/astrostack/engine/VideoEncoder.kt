package id.ac.itera.astrostack.engine

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.Closeable
import java.io.File

/** Menulis MP4 (H.264) frame demi frame dengan encoder bawaan HP. */
class VideoEncoder(file: File, private val w: Int, private val h: Int, private val fps: Int, bitrate: Int) : FrameSink, Closeable {
    private val codec = MediaCodec.createEncoderByType(MIME)
    private val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var frames = 0L
    private var closed = false

    init {
        try {
            val v = codec.codecInfo.getCapabilitiesForType(MIME).videoCapabilities
            if (!v.isSizeSupported(w, h)) throw IllegalStateException("HP ini tidak mendukung video $w×$h; pilih resolusi lebih kecil")
            val f = MediaFormat.createVideoFormat(MIME, w, h)
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            f.setInteger(MediaFormat.KEY_BIT_RATE, v.bitrateRange.clamp(bitrate))
            f.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            f.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            f.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            f.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (e: Exception) {
            codec.release()
            muxer.release()
            throw e
        }
    }

    override fun add(frame: IntArray) {
        val i = nextInput()
        val size = codec.getInputBuffer(i)!!.capacity()
        val img = codec.getInputImage(i) ?: throw IllegalStateException("format warna encoder HP ini belum didukung")
        fill(img, frame)
        codec.queueInputBuffer(i, 0, size, frames * 1_000_000L / fps, 0)
        frames++
        drain(false)
    }

    private fun nextInput(): Int {
        var tries = 0
        while (true) {
            val i = codec.dequeueInputBuffer(10_000)
            if (i >= 0) return i
            drain(false)
            if (++tries > 1000) throw IllegalStateException("encoder video tidak merespons")
        }
    }

    /** RGB → YUV 4:2:0 BT.709 rentang terbatas. */
    private fun fill(img: Image, px: IntArray) {
        val (py, pu, pv) = img.planes
        val yb = py.buffer; val ub = pu.buffer; val vb = pv.buffer
        for (y in 0 until h) {
            val o = y * w
            for (x in 0 until w) {
                val p = px[o + x]
                val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
                yb.put(y * py.rowStride + x * py.pixelStride, ((47 * r + 157 * g + 16 * b + 128 shr 8) + 16).toByte())
            }
        }
        for (y in 0 until h / 2) for (x in 0 until w / 2) {
            val o = 2 * y * w + 2 * x
            var r = 0; var g = 0; var b = 0
            for (q in intArrayOf4(o, o + 1, o + w, o + w + 1)) {
                val p = px[q]
                r += (p shr 16) and 255; g += (p shr 8) and 255; b += p and 255
            }
            ub.put(y * pu.rowStride + x * pu.pixelStride, ((-26 * r - 86 * g + 112 * b + 512 shr 10) + 128).toByte())
            vb.put(y * pv.rowStride + x * pv.pixelStride, ((112 * r - 102 * g - 10 * b + 512 shr 10) + 128).toByte())
        }
    }

    private val four = IntArray(4)
    private fun intArrayOf4(a: Int, b: Int, c: Int, d: Int): IntArray {
        four[0] = a; four[1] = b; four[2] = c; four[3] = d
        return four
    }

    private fun drain(end: Boolean) {
        var idle = 0
        while (true) {
            val i = codec.dequeueOutputBuffer(info, if (end) 10_000L else 0L)
            if (i == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!end) return
                if (++idle > 500) throw IllegalStateException("encoder video tidak selesai")
            } else if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.outputFormat)
                muxer.start()
            } else if (i >= 0) {
                val buf = codec.getOutputBuffer(i)!!
                if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0 && track >= 0) {
                    buf.position(info.offset)
                    buf.limit(info.offset + info.size)
                    muxer.writeSampleData(track, buf, info)
                }
                codec.releaseOutputBuffer(i, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
            }
        }
    }

    /** Selesaikan file. Wajib dipanggil agar video bisa diputar. */
    fun finish() {
        val i = nextInput()
        codec.queueInputBuffer(i, 0, 0, frames * 1_000_000L / fps, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        drain(true)
        muxer.stop()
    }

    override fun close() {
        if (closed) return
        closed = true
        try { codec.stop() } catch (_: Exception) {}
        codec.release()
        try { muxer.release() } catch (_: Exception) {}
    }

    companion object {
        const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC

        /** Kelipatan ukuran yang diminta encoder HP ini. */
        fun alignment(): Int = try {
            val c = MediaCodec.createEncoderByType(MIME)
            try {
                val v = c.codecInfo.getCapabilitiesForType(MIME).videoCapabilities
                maxOf(2, v.widthAlignment, v.heightAlignment)
            } finally {
                c.release()
            }
        } catch (_: Exception) {
            16
        }

        /** [quality] 0 = hemat, 1 = standar, 2 = tinggi. Langit berbintang butuh bitrate lebih besar dari video biasa. */
        fun bitrate(w: Int, h: Int, fps: Int, quality: Int): Int {
            val bpp = when (quality) { 0 -> 0.10; 1 -> 0.20; else -> 0.40 }
            return (w.toDouble() * h * fps * bpp).coerceIn(2e6, 1e8).toInt()
        }
    }
}
