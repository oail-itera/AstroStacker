package id.ac.itera.astrostack

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import id.ac.itera.astrostack.engine.StackEngine
import id.ac.itera.astrostack.engine.StackJob
import id.ac.itera.astrostack.engine.StackOutput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class StackViewModel(app: Application) : AndroidViewModel(app) {
    val lights = mutableStateListOf<Uri>()
    val darks = mutableStateListOf<Uri>()
    val flats = mutableStateListOf<Uri>()
    val biases = mutableStateListOf<Uri>()

    var kappa by mutableFloatStateOf(2.5f)
    var halfRes by mutableStateOf(false)
    var area by mutableFloatStateOf(0.8f)
    var startrail by mutableStateOf(false)
    var comet by mutableStateOf(false)
    var foreground by mutableStateOf(false)
    /** 3 = otomatis (hingga kubik), 2 = kuadrat, 1 = geser + putar. */
    var regOrder by mutableStateOf(3)
    val fgFrames = mutableStateListOf<Uri>()

    var running by mutableStateOf(false)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var preview by mutableStateOf<Bitmap?>(null)
        private set
    val log = mutableStateListOf<String>()

    private var output: StackOutput? = null
    val resultTiff: java.io.File? get() = output?.tiff
    val resultFg: java.io.File? get() = output?.fgTiff
    val resultMask: java.io.File? get() = output?.maskFile
    val resultFineMask: java.io.File? get() = output?.fineMaskFile
    private var job: Job? = null
    private val main = Handler(Looper.getMainLooper())

    fun start() {
        if (running || lights.size < 2) return
        log.clear()
        preview = null
        output = null
        progress = 0f
        running = true
        val stackJob = StackJob(lights.toList(), darks.toList(), flats.toList(), biases.toList(), kappa, halfRes, area, startrail, comet,
            foreground && !startrail, if (foreground && !startrail) fgFrames.toList() else emptyList(), regOrder)
        val engine = StackEngine(
            getApplication(),
            log = { m -> main.post { log.add(m) } },
            progress = { p -> main.post { progress = p } }
        )
        val t0 = SystemClock.elapsedRealtime()
        job = viewModelScope.launch {
            try {
                val out = engine.run(stackJob)
                output = out
                preview = out.preview
                val sec = (SystemClock.elapsedRealtime() - t0) / 1000
                log.add("Selesai: ${out.used}/${out.total} frame di-stack dalam $sec detik")
            } catch (e: CancellationException) {
                log.add("Dibatalkan.")
            } catch (e: OutOfMemoryError) {
                log.add("Memori habis. Aktifkan 'Setengah resolusi' lalu coba lagi.")
            } catch (e: Exception) {
                log.add("Gagal: ${e.message}")
            } finally {
                running = false
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    fun save(target: Uri, tiff: Boolean) {
        val f = (if (tiff) output?.tiff else output?.jpeg) ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    resolver.openOutputStream(target)?.use { o -> f.inputStream().use { it.copyTo(o) } }
                        ?: error("tidak bisa menulis ke lokasi tujuan")
                }
                log.add("Tersimpan sebagai ${if (tiff) "TIFF 16-bit" else "JPEG"}")
            } catch (e: Exception) {
                log.add("Gagal menyimpan: ${e.message}")
            }
        }
    }
}
