package id.ac.itera.astrostack

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import id.ac.itera.astrostack.engine.LuckyParams
import id.ac.itera.astrostack.engine.LuckyResult
import id.ac.itera.astrostack.engine.LuckyStacker
import id.ac.itera.astrostack.engine.StackEngine
import id.ac.itera.astrostack.engine.StackJob
import id.ac.itera.astrostack.engine.StackOutput
import id.ac.itera.astrostack.engine.Tiff16Writer
import id.ac.itera.astrostack.engine.VideoInfo
import id.ac.itera.astrostack.engine.VideoReader
import id.ac.itera.astrostack.engine.Wavelet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import kotlin.math.max

class VideoViewModel(app: Application) : AndroidViewModel(app) {
    // --- video terpilih ---
    var videoUri by mutableStateOf<Uri?>(null)
        private set
    var videoName by mutableStateOf("")
        private set
    var info by mutableStateOf<VideoInfo?>(null)
        private set

    /** 0 = Bulan/Matahari/planet (lucky imaging), 1 = timelapse → stacking, 2 = timelapse → star trail. */
    var mode by mutableIntStateOf(0)

    // lucky imaging
    var keepPercent by mutableFloatStateOf(25f)
    /** Ukuran titik alignment; 0 = global saja. */
    var apSize by mutableIntStateOf(64)
    var normalize by mutableStateOf(true)

    // timelapse
    var step by mutableIntStateOf(1)
    var maxFrames by mutableIntStateOf(300)
    var comet by mutableStateOf(false)
    var area by mutableFloatStateOf(0.8f)

    // status
    var running by mutableStateOf(false)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    val log = mutableStateListOf<String>()
    var preview by mutableStateOf<Bitmap?>(null)
        private set
    /** Mode hasil yang sedang ditampilkan (0 = lucky, 1/2 = timelapse); -1 = belum ada. */
    var resultMode by mutableIntStateOf(-1)
        private set

    // penajaman wavelet (lucky)
    val gains = mutableStateListOf(0f, 0f, 0f, 0f, 0f)
    var denoise by mutableFloatStateOf(0.3f)
        private set
    var sharpening by mutableStateOf(false)
        private set

    private var lucky: LuckyResult? = null
    private var stackOut: StackOutput? = null
    private var job: Job? = null
    private var sharpenJob: Job? = null
    private val main = Handler(Looper.getMainLooper())
    private val ctx get() = getApplication<Application>()

    val resultTiff: File? get() = stackOut?.tiff

    fun pickVideo(uri: Uri) {
        viewModelScope.launch {
            try {
                val (inf, name) = withContext(Dispatchers.IO) {
                    VideoReader(ctx, uri).info to displayName(uri)
                }
                videoUri = uri
                videoName = name
                info = inf
                // saran awal: video pendek & resolusi tinggi → kemungkinan Bulan; timelapse biasanya panjang
                log.clear()
            } catch (e: Exception) {
                log.clear()
                log.add("Video tidak bisa dibuka: ${e.message}")
            }
        }
    }

    fun estimatedTimelapseFrames(): Int {
        val n = info?.frameCount ?: 0
        return if (n <= 0) maxFrames else minOf(maxFrames, (n + step - 1) / step)
    }

    fun start() {
        val uri = videoUri ?: return
        if (running) return
        log.clear()
        preview = null
        lucky = null
        stackOut = null
        resultMode = -1
        progress = 0f
        running = true
        val m = mode
        val t0 = SystemClock.elapsedRealtime()
        job = viewModelScope.launch {
            try {
                if (m == 0) runLucky(uri) else runTimelapse(uri, startrail = m == 2)
                val sec = (SystemClock.elapsedRealtime() - t0) / 1000
                log.add("Selesai dalam $sec detik")
            } catch (e: CancellationException) {
                log.add("Dibatalkan.")
            } catch (e: OutOfMemoryError) {
                log.add("Memori habis. Coba video beresolusi lebih kecil (mis. 1080p) atau kurangi jumlah frame.")
            } catch (e: Exception) {
                log.add("Gagal: ${e.message}")
            } finally {
                running = false
            }
        }
    }

    fun cancel() { job?.cancel() }

    private fun post(msg: String) {
        main.post { log.add(msg) }
    }

    private fun postProgress(p: Float) {
        main.post { progress = p.coerceIn(0f, 1f) }
    }

    private suspend fun runLucky(uri: Uri) {
        val p = LuckyParams(keepPercent, apSize, normalize)
        val res = withContext(Dispatchers.Default) {
            val ctxJob = coroutineContext.job
            val reader = VideoReader(ctx, uri)
            LuckyStacker(::post, ::postProgress) { if (!ctxJob.isActive) throw CancellationException() }.run(reader, p)
        }
        lucky = res
        log.add("Stack: ${res.used} dari ${res.analyzed} frame" +
                if (res.apCount > 0) ", ${res.apCount} titik alignment" else "")
        resultMode = 0
        renderSharpened(immediate = true)
    }

    private suspend fun runTimelapse(uri: Uri, startrail: Boolean) {
        val dir = File(ctx.cacheDir, "video_frames")
        val files = withContext(Dispatchers.Default) {
            val ctxJob = coroutineContext.job
            val reader = VideoReader(ctx, uri)
            val est = estimatedTimelapseFrames().coerceAtLeast(1)
            post("Mengambil frame (setiap frame ke-$step, maks $maxFrames)…")
            reader.extractJpegs(dir, step, maxFrames,
                progress = { n -> postProgress(0.3f * n / est) },
                check = { if (!ctxJob.isActive) throw CancellationException() })
        }
        if (files.size < 2) throw IllegalStateException("Frame yang terambil kurang dari 2")
        log.add("${files.size} frame diambil dari video")
        val jobSpec = StackJob(
            lights = files.map { Uri.fromFile(it) },
            darks = emptyList(), flats = emptyList(), biases = emptyList(),
            kappa = 2.5f, half = false, area = area,
            startrail = startrail, comet = comet
        )
        val engine = StackEngine(ctx, log = { post(it) }, progress = { postProgress(0.3f + 0.7f * it) })
        val out = engine.run(jobSpec)
        stackOut = out
        preview = out.preview
        resultMode = if (startrail) 2 else 1
    }

    // ---------------- penajaman wavelet ----------------

    fun setGain(i: Int, v: Float) {
        gains[i] = v
        renderSharpened()
    }

    fun updateDenoise(v: Float) {
        denoise = v
        renderSharpened()
    }

    /** Preset ringan untuk Bulan dari kamera HP. */
    fun presetMoon() {
        val pr = floatArrayOf(0.3f, 1.2f, 0.8f, 0.3f, 0f)
        for (i in pr.indices) gains[i] = pr[i]
        denoise = 0.4f
        renderSharpened()
    }

    fun resetSharpen() {
        for (i in gains.indices) gains[i] = 0f
        denoise = 0.3f
        renderSharpened()
    }

    private fun renderSharpened(immediate: Boolean = false) {
        val res = lucky ?: return
        val g = gains.toFloatArray()
        val dn = denoise
        sharpenJob?.cancel()
        sharpenJob = viewModelScope.launch {
            if (!immediate) delay(250)     // tunggu slider berhenti
            sharpening = true
            try {
                preview = withContext(Dispatchers.Default) {
                    val ctxJob = coroutineContext.job
                    val (r, gg, b) = sharpened(res, g, dn) { if (!ctxJob.isActive) throw CancellationException() }
                    toBitmap(r, gg, b, res.w, res.h, 2048)
                }
            } catch (_: CancellationException) {
            } finally {
                sharpening = false
            }
        }
    }

    private fun sharpened(res: LuckyResult, g: FloatArray, dn: Float, check: () -> Unit): Triple<FloatArray, FloatArray, FloatArray> =
        if (g.all { it == 0f }) Triple(res.r, res.g, res.b)
        else Wavelet.sharpen(res.r, res.g, res.b, res.w, res.h, g, dn, check)

    private fun toBitmap(r: FloatArray, g: FloatArray, b: FloatArray, w: Int, h: Int, maxSide: Int): Bitmap {
        val f = max(1, (max(w, h) + maxSide - 1) / maxSide)
        val bw = w / f
        val bh = h / f
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val row = IntArray(bw)
        for (y in 0 until bh) {
            for (x in 0 until bw) {
                val i = (y * f) * w + x * f
                val rr = (r[i].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                val gg = (g[i].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                val bb = (b[i].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                row[x] = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
            }
            bmp.setPixels(row, 0, bw, 0, y, bw, 1)
        }
        return bmp
    }

    // ---------------- simpan & editor ----------------

    /** Simpan hasil (lucky: setelah penajaman). */
    fun save(target: Uri, tiff: Boolean) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    ctx.contentResolver.openOutputStream(target)?.use { os -> writeResult(os, tiff) }
                        ?: error("tidak bisa menulis ke lokasi tujuan")
                }
                log.add("Tersimpan sebagai ${if (tiff) "TIFF 16-bit" else "JPEG"}")
            } catch (e: Exception) {
                log.add("Gagal menyimpan: ${e.message}")
            }
        }
    }

    private fun writeResult(os: OutputStream, tiff: Boolean) {
        val res = lucky
        if (res == null) {
            val out = stackOut ?: error("belum ada hasil")
            (if (tiff) out.tiff else out.jpeg).inputStream().use { it.copyTo(os) }
            return
        }
        val (r, g, b) = sharpened(res, gains.toFloatArray(), denoise) {}
        if (tiff) {
            val bo = BufferedOutputStream(os, 1 shl 20)
            val tw = Tiff16Writer(bo, res.w, res.h)
            val rr = FloatArray(res.w); val gg = FloatArray(res.w); val bb = FloatArray(res.w)
            for (y in 0 until res.h) {
                val o = y * res.w
                r.copyInto(rr, 0, o, o + res.w); g.copyInto(gg, 0, o, o + res.w); b.copyInto(bb, 0, o, o + res.w)
                tw.writeRow(rr, gg, bb, 65535f)
            }
            bo.flush()
        } else {
            val bmp = toBitmap(r, g, b, res.w, res.h, Int.MAX_VALUE)
            bmp.compress(Bitmap.CompressFormat.JPEG, 95, os)
            bmp.recycle()
        }
    }

    /** Tulis hasil (setelah penajaman) ke TIFF cache lalu buka di editor. */
    fun toEditor(onReady: (File, Boolean) -> Unit) {
        if (lucky == null) {
            stackOut?.tiff?.let { onReady(it, true) }
            return
        }
        viewModelScope.launch {
            try {
                val f = File(ctx.cacheDir, "hasil_video.tif")
                withContext(Dispatchers.Default) { FileOutputStream(f).use { writeResult(it, tiff = true) } }
                onReady(f, false)
            } catch (e: Exception) {
                log.add("Gagal menyiapkan editor: ${e.message}")
            }
        }
    }

    private fun displayName(uri: Uri): String {
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { return it }
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment ?: "video"
    }
}
