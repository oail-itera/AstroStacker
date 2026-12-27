package id.ac.itera.astrostack

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import id.ac.itera.astrostack.engine.Packed
import id.ac.itera.astrostack.engine.PhotoFrames
import id.ac.itera.astrostack.engine.PhotoItem
import id.ac.itera.astrostack.engine.PhotoSize
import id.ac.itera.astrostack.engine.Similarity
import id.ac.itera.astrostack.engine.TimelapseMaker
import id.ac.itera.astrostack.engine.TimelapseMath
import id.ac.itera.astrostack.engine.TimelapseMode
import id.ac.itera.astrostack.engine.TimelapseParams
import id.ac.itera.astrostack.engine.TimelapsePhoto
import id.ac.itera.astrostack.engine.VideoEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class TimelapseViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()
    private val frames = PhotoFrames(app)
    private val main = Handler(Looper.getMainLooper())
    private var job: Job? = null

    // --- foto (sudah terurut) ---
    var photos by mutableStateOf<List<PhotoItem>>(emptyList())
        private set
    var byTime by mutableStateOf(false)
        private set
    var reading by mutableStateOf(false)
        private set

    // --- pengaturan ---
    var mode by mutableStateOf(TimelapseMode.TIMELAPSE)
    var fps by mutableIntStateOf(24)
    var shortSide by mutableIntStateOf(1080)
    var wide by mutableStateOf(true)
    /** 0 = hemat, 1 = standar, 2 = tinggi. */
    var quality by mutableIntStateOf(1)
    var framesPerPhoto by mutableIntStateOf(1)
    var crossfade by mutableStateOf(true)
    var deflicker by mutableStateOf(false)
    /** Perataan kuat: juga meredam perubahan kecerahan yang lebih lambat. */
    var deflickerStrong by mutableStateOf(false)
    /** Pakai kotak acuan; [flickerBox] = kiri, atas, kanan, bawah (0..1). */
    var useBox by mutableStateOf(false)
    var flickerBox by mutableStateOf<FloatArray?>(null)
    var hold by mutableFloatStateOf(1f)
    /** 0 = jejak tetap; > 0 = panjang ekor dalam jumlah foto. */
    var tail by mutableIntStateOf(0)
    var follow by mutableStateOf(false)
    var autoTrack by mutableStateOf(true)
    var zoom by mutableFloatStateOf(1f)

    // --- tanda komet (u, v 0..1) di foto pertama dan terakhir ---
    var markFirst by mutableStateOf<FloatArray?>(null)
    var markLast by mutableStateOf<FloatArray?>(null)
    var firstBmp by mutableStateOf<Bitmap?>(null)
        private set
    var lastBmp by mutableStateOf<Bitmap?>(null)
        private set
    var loadingMarks by mutableStateOf(false)
        private set
    private var calibratedFor: Uri? = null

    // --- status & hasil ---
    var running by mutableStateOf(false)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    val log = mutableStateListOf<String>()
    var result by mutableStateOf<File?>(null)
        private set
    var resultW by mutableIntStateOf(16)
        private set
    var resultH by mutableIntStateOf(9)
        private set

    fun params() = TimelapseParams(
        mode = mode, fps = fps, shortSide = shortSide, wide = wide,
        framesPerPhoto = framesPerPhoto, crossfade = crossfade,
        holdSeconds = hold, deflicker = deflicker,
        deflickerSigma = if (deflickerStrong) 20f else 6f,
        deflickerArea = if (useBox) flickerBox else null,
        trailKeep = if (tail <= 0) 1f else Math.pow(0.05, 1.0 / tail).toFloat(),
        follow = follow, autoTrack = autoTrack, zoom = zoom
    )

    fun estimatedSeconds(): Float = TimelapseMath.totalFrames(photos.size, params()) / fps.toFloat()

    val ready: Boolean
        get() = photos.size >= 2 && !reading && !loadingMarks &&
                (mode != TimelapseMode.COMET || (markFirst != null && markLast != null))

    fun pick(uris: List<Uri>) {
        if (uris.isEmpty() || running) return
        reading = true
        log.clear()
        viewModelScope.launch {
            try {
                val (sorted, timed) = withContext(Dispatchers.IO) { frames.sort(uris.distinct().map { frames.describe(it) }) }
                photos = sorted
                byTime = timed
                resetMarks()
                frames.turn = 0
                loadMarks()
            } catch (e: Exception) {
                log.add("Gagal membaca foto: ${e.message}")
            } finally {
                reading = false
            }
        }
    }

    fun clear() {
        photos = emptyList()
        resetMarks()
    }

    fun reverse() {
        photos = photos.asReversed().toList()
        val b = firstBmp; firstBmp = lastBmp; lastBmp = b
        val m = markFirst; markFirst = markLast; markLast = m
    }

    private fun resetMarks() {
        markFirst = null
        markLast = null
        firstBmp = null
        lastBmp = null
        calibratedFor = null
        flickerBox = null
    }

    /** Putar semua foto 90° searah jarum jam. */
    fun rotate() {
        if (running || loadingMarks) return
        frames.turn = (frames.turn + 90) % 360
        flickerBox = null
        markFirst = null
        markLast = null
        firstBmp = null
        lastBmp = null
        loadMarks()
    }

    /** Muat foto pertama & terakhir untuk pratinjau dan penandaan komet. */
    private fun loadMarks() {
        if (photos.size < 2 || loadingMarks || (firstBmp != null && lastBmp != null)) return
        loadingMarks = true
        val list = photos
        viewModelScope.launch {
            try {
                val (a, b) = withContext(Dispatchers.Default) {
                    calibrate(list)
                    thumb(list.first().uri) to thumb(list.last().uri)
                }
                if (photos === list) { firstBmp = a; lastBmp = b }
            } catch (e: OutOfMemoryError) {
                log.add("Memori habis saat membuka foto.")
            } catch (e: Exception) {
                log.add("Foto tidak bisa dibuka: ${e.message}")
            } finally {
                loadingMarks = false
            }
            if (photos !== list) loadMarks()
        }
    }

    private fun calibrate(list: List<PhotoItem>) {
        val ref = list[list.size / 2].uri
        if (calibratedFor == ref) return
        frames.calibrate(ref)
        calibratedFor = ref
    }

    private fun thumb(uri: Uri): Bitmap {
        val s = frames.load(uri, 1200)
        val k = max(1.0, max(s.w, s.h) / 2400.0)
        val w = (s.w / k).roundToInt()
        val h = (s.h / k).roundToInt()
        val o = if (k == 1.0) s.px else IntArray(w * h).also {
            TimelapseMath.sample(s, Similarity.IDENTITY, s.w / 2.0, s.h / 2.0, k, w, h, it)
        }
        return Bitmap.createBitmap(o, w, h, Bitmap.Config.ARGB_8888)
    }

    fun start() {
        if (running || !ready) return
        log.clear()
        result = null
        progress = 0f
        running = true
        val p = params()
        val list = photos
        val q = quality
        val a = markFirst
        val b = markLast
        val t0 = SystemClock.elapsedRealtime()
        job = viewModelScope.launch {
            val file = File(ctx.cacheDir, "timelapse_${System.currentTimeMillis()}.mp4")
            try {
                val size = withContext(Dispatchers.Default) {
                    val j = coroutineContext.job
                    val check = { if (!j.isActive) throw CancellationException() }
                    ctx.cacheDir.listFiles()?.filter { it.name.startsWith("timelapse_") }?.forEach { it.delete() }
                    calibrate(list)
                    post("${list.size} foto, urut menurut ${if (byTime) "waktu ambil" else "nama file"}")
                    val first = frames.load(list.first().uri, p.shortSide)
                    val (w, h) = TimelapseMath.outputSize(first.w, first.h, p.shortSide, p.wide, VideoEncoder.alignment())
                    if (min(first.w, first.h) < min(w, h)) post("Catatan: foto lebih kecil dari video, gambar akan diperbesar")
                    val rate = VideoEncoder.bitrate(w, h, p.fps, q)
                    post("Video $w×$h, ${p.fps} fps, ±${rate / 1_000_000} Mbps")
                    val need = min(w, h)
                    VideoEncoder(file, w, h, p.fps, rate).use { enc ->
                        TimelapseMaker(
                            list.map { TimelapsePhoto(it.name, it.time) },
                            { i, size ->
                                frames.load(list[i].uri, when (size) { PhotoSize.FULL -> 0; PhotoSize.VIDEO -> need; PhotoSize.SMALL -> 360 })
                            },
                            ::post, ::postProgress, check
                        ).run(p, w, h, if (a != null && b != null) a to b else null, enc)
                        enc.finish()
                    }
                    w to h
                }
                resultW = size.first
                resultH = size.second
                result = file
                log.add("Selesai dalam ${(SystemClock.elapsedRealtime() - t0) / 1000} detik, ${"%.1f".format(file.length() / 1e6)} MB")
            } catch (e: CancellationException) {
                file.delete()
                log.add("Dibatalkan.")
            } catch (e: OutOfMemoryError) {
                file.delete()
                log.add("Memori habis. Coba resolusi video lebih kecil.")
            } catch (e: Exception) {
                file.delete()
                log.add("Gagal: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                running = false
            }
        }
    }

    fun cancel() { job?.cancel() }

    fun save(target: Uri) {
        val f = result ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    ctx.contentResolver.openOutputStream(target)?.use { os -> f.inputStream().use { it.copyTo(os) } }
                        ?: error("tidak bisa menulis ke lokasi tujuan")
                }
                log.add("Video tersimpan")
            } catch (e: Exception) {
                log.add("Gagal menyimpan: ${e.message}")
            }
        }
    }

    private fun post(msg: String) { main.post { log.add(msg) } }
    private fun postProgress(p: Float) { main.post { progress = p.coerceIn(0f, 1f) } }
}
