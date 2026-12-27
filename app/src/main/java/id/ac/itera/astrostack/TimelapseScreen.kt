package id.ac.itera.astrostack

import android.graphics.Bitmap
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import id.ac.itera.astrostack.engine.TimelapseMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimelapseScreen(vm: TimelapseViewModel) {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.pick(it) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { u -> u?.let { vm.save(it) } }
    val view = LocalView.current
    DisposableEffect(vm.running) {
        view.keepScreenOn = vm.running
        onDispose { view.keepScreenOn = false }
    }
    val idle = !vm.running && !vm.reading

    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Timelapse dari foto", style = MaterialTheme.typography.headlineSmall)
        Text("Ubah kumpulan foto menjadi video MP4.", style = MaterialTheme.typography.bodySmall)

        // ---- Foto ----
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            when {
                                vm.reading -> "Membaca waktu ambil…"
                                vm.photos.isEmpty() -> "Belum ada foto"
                                else -> "${vm.photos.size} foto"
                            },
                            style = MaterialTheme.typography.titleMedium
                        )
                        if (vm.photos.isNotEmpty()) Text(
                            if (vm.byTime) "Urut menurut waktu ambil" else "Urut menurut nama file (waktu ambil tidak lengkap)",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Button(onClick = { pick.launch(arrayOf("image/*")) }, enabled = idle) { Text("Pilih foto") }
                }
                if (vm.photos.isNotEmpty()) {
                    Text(
                        "${vm.photos.first().name}  →  ${vm.photos.last().name}",
                        style = MaterialTheme.typography.bodySmall, color = Color.Gray, maxLines = 2
                    )
                    if (vm.mode != TimelapseMode.COMET) vm.firstBmp?.let {
                        Image(it.asImageBitmap(), "Foto pertama", Modifier.fillMaxWidth().height(180.dp), contentScale = ContentScale.Fit)
                    }
                    if (vm.loadingMarks) Hint("Membuka pratinjau…")
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton(onClick = { vm.rotate() }, enabled = idle && !vm.loadingMarks) { Text("Putar 90°") }
                        TextButton(onClick = { vm.reverse() }, enabled = idle && !vm.loadingMarks) { Text("Balik urutan") }
                        TextButton(onClick = { vm.clear() }, enabled = idle) { Text("Hapus") }
                    }
                }
            }
        }

        // ---- Mode ----
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Mode", style = MaterialTheme.typography.titleSmall)
                Chips(
                    listOf("Timelapse" to TimelapseMode.TIMELAPSE, "Komet" to TimelapseMode.COMET, "Star trail" to TimelapseMode.STARTRAIL),
                    vm.mode, idle
                ) { vm.mode = it }
                when (vm.mode) {
                    TimelapseMode.TIMELAPSE -> Hint("Foto ditampilkan berurutan apa adanya, tanpa alignment.")
                    TimelapseMode.STARTRAIL -> TrailSettings(vm, idle)
                    TimelapseMode.COMET -> CometSettings(vm, idle)
                }
            }
        }

        // ---- Video ----
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Video", style = MaterialTheme.typography.titleSmall)
                Text("FPS")
                Chips(listOf("12" to 12, "24" to 24, "30" to 30, "60" to 60), vm.fps, idle) { vm.fps = it }
                Text("Resolusi")
                Chips(listOf("720p" to 720, "1080p" to 1080, "4K" to 2160), vm.shortSide, idle) { vm.shortSide = it }
                Text("Bingkai")
                Chips(listOf("16:9" to true, "Rasio asli foto" to false), vm.wide, idle) { vm.wide = it }
                Text("Kualitas")
                Chips(listOf("Hemat" to 0, "Standar" to 1, "Tinggi" to 2), vm.quality, idle) { vm.quality = it }
                Text("Durasi tiap foto: ${vm.framesPerPhoto} frame (${"%.2f".format(vm.framesPerPhoto / vm.fps.toFloat())} dtk)")
                Slider(
                    value = vm.framesPerPhoto.toFloat(), onValueChange = { vm.framesPerPhoto = it.roundToInt().coerceIn(1, 60) },
                    valueRange = 1f..60f, enabled = idle
                )
                if (vm.framesPerPhoto > 1) Toggle("Transisi halus antar-foto", vm.crossfade, idle) { vm.crossfade = it }
                Toggle("Ratakan kecerahan (kurangi kedipan)", vm.deflicker, idle) { vm.deflicker = it }
                if (vm.deflicker) FlickerSettings(vm, idle)
                Text("Tahan gambar terakhir: ${"%.1f".format(vm.hold)} dtk")
                Slider(
                    value = vm.hold, onValueChange = { vm.hold = (it * 2f).roundToInt() / 2f },
                    valueRange = 0f..5f, enabled = idle
                )
                if (vm.photos.size >= 2) Text(
                    "Perkiraan panjang video: ${"%.1f".format(vm.estimatedSeconds())} detik",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary
                )
            }
        }

        if (vm.running) {
            LinearProgressIndicator(progress = { vm.progress }, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { vm.cancel() }, modifier = Modifier.fillMaxWidth()) { Text("Batalkan") }
        } else {
            Button(onClick = { vm.start() }, enabled = vm.ready, modifier = Modifier.fillMaxWidth()) { Text("Buat video") }
            if (vm.mode == TimelapseMode.COMET && vm.photos.size >= 2 && !vm.ready) Hint("Tandai komet di foto pertama dan terakhir dulu.")
        }

        // ---- Hasil ----
        vm.result?.let { f ->
            key(f.path) {
                AndroidView(
                    factory = { c ->
                        VideoView(c).apply {
                            setOnPreparedListener { it.isLooping = true }
                            setOnErrorListener { _, _, _ -> true }
                            setVideoPath(f.path)
                            start()
                        }
                    },
                    onRelease = { it.stopPlayback() },
                    modifier = Modifier.fillMaxWidth().aspectRatio(vm.resultW / vm.resultH.toFloat())
                )
            }
            val stamp = remember(f.path) { SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) }
            Button(onClick = { save.launch("timelapse_$stamp.mp4") }, enabled = idle, modifier = Modifier.fillMaxWidth()) {
                Text("Simpan video MP4")
            }
        }

        if (vm.log.isNotEmpty()) {
            val clip = LocalClipboardManager.current
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Log (${vm.log.size} baris)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { clip.setText(AnnotatedString(vm.log.joinToString("\n"))) }) { Text("Salin log") }
            }
            Card(Modifier.fillMaxWidth()) {
                Text(
                    vm.log.takeLast(40).joinToString("\n"),
                    modifier = Modifier.padding(12.dp),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = Color.Gray)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Chips(items: List<Pair<String, T>>, selected: T, enabled: Boolean, onPick: (T) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEach { (label, v) ->
            FilterChip(selected = selected == v, onClick = { onPick(v) }, label = { Text(label) }, enabled = enabled)
        }
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}

@Composable
private fun TrailSettings(vm: TimelapseViewModel, idle: Boolean) {
    Hint("Jejak bintang terbentuk sedikit demi sedikit. Kamera harus diam di tripod.")
    Text("Blending jejak")
    Chips(listOf("Tetap (lighten)" to false, "Memudar" to true), vm.tail > 0, idle) { vm.tail = if (it) 30 else 0 }
    if (vm.tail > 0) {
        Text("Panjang ekor: ±${vm.tail} foto")
        Slider(
            value = vm.tail.toFloat(), onValueChange = { vm.tail = it.roundToInt().coerceIn(5, 150) },
            valueRange = 5f..150f, enabled = idle
        )
    }
}

@Composable
private fun CometSettings(vm: TimelapseViewModel, idle: Boolean) {
    Hint("Bintang diselaraskan, lalu komet dilacak di setiap foto. Cubit untuk zoom, ketuk inti komet di kedua foto.")
    if (vm.photos.size < 2) Hint("Pilih minimal 2 foto dulu.")
    vm.firstBmp?.let { MarkBox("Foto pertama", it, vm.markFirst, idle) { m -> vm.markFirst = m } }
    vm.lastBmp?.let { MarkBox("Foto terakhir", it, vm.markLast, idle) { m -> vm.markLast = m } }
    Text("Kamera")
    Chips(listOf("Bintang diam" to false, "Ikuti komet" to true), vm.follow, idle) { vm.follow = it }
    Hint(if (vm.follow) "Komet tetap di tengah, bintang bergeser di belakangnya." else "Bintang tetap, komet bergerak melintasinya.")
    Text("Perbesaran: ${"%.1f".format(vm.zoom)}×")
    Slider(
        value = vm.zoom, onValueChange = { vm.zoom = (it * 2f).roundToInt() / 2f },
        valueRange = 1f..8f, enabled = idle
    )
    Toggle("Lacak komet otomatis", vm.autoTrack, idle) { vm.autoTrack = it }
    Hint("Matikan bila pelacakan tertarik ke bintang terang; video memakai garis lurus antara kedua tanda.")
}

@Composable
private fun FlickerSettings(vm: TimelapseViewModel, idle: Boolean) {
    Text("Kekuatan")
    Chips(listOf("Normal" to false, "Kuat" to true), vm.deflickerStrong, idle) { vm.deflickerStrong = it }
    Text("Area acuan")
    Chips(listOf("Otomatis (seluruh foto)" to false, "Kotak pilihan" to true), vm.useBox, idle) { vm.useBox = it }
    if (!vm.useBox) {
        Hint("Lampu mobil, awan, atau pesawat yang lewat diabaikan otomatis. Pakai kotak bila hasilnya masih berkedip.")
        return
    }
    val bmp = vm.firstBmp
    if (bmp == null) {
        Hint("Pilih foto dulu.")
        return
    }
    Hint(
        if (vm.flickerBox == null) "Geser jari di foto untuk membuat kotak. Sebelum ada kotak, seluruh foto yang dipakai."
        else "Pilih langit yang kosong, jauh dari lampu dan awan. Geser lagi untuk mengganti kotak."
    )
    BoxPicker(bmp, vm.flickerBox, idle) { vm.flickerBox = it }
}

/** Foto pertama dengan kotak acuan yang digambar dengan satu jari. */
@Composable
private fun BoxPicker(bmp: Bitmap, rect: FloatArray?, enabled: Boolean, onChange: (FloatArray) -> Unit) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(bmp.width / bmp.height.toFloat())
            .onSizeChanged { size = it }
            .pointerInput(bmp, enabled) {
                if (!enabled) return@pointerInput
                var u0 = 0f
                var v0 = 0f
                detectDragGestures(
                    onDragStart = { p ->
                        u0 = (p.x / size.width).coerceIn(0f, 1f)
                        v0 = (p.y / size.height).coerceIn(0f, 1f)
                    }
                ) { change, _ ->
                    change.consume()
                    val u = (change.position.x / size.width).coerceIn(0f, 1f)
                    val v = (change.position.y / size.height).coerceIn(0f, 1f)
                    // kotak terlalu kecil tidak cukup untuk mengukur
                    if (abs(u - u0) > 0.04f && abs(v - v0) > 0.04f) onChange(floatArrayOf(minOf(u, u0), minOf(v, v0), maxOf(u, u0), maxOf(v, v0)))
                }
            }
    ) {
        Image(bmp.asImageBitmap(), "Area acuan", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        if (rect != null) Canvas(Modifier.fillMaxSize()) {
            drawRect(
                Color(0xFF4DD0E1),
                topLeft = Offset(rect[0] * this.size.width, rect[1] * this.size.height),
                size = Size((rect[2] - rect[0]) * this.size.width, (rect[3] - rect[1]) * this.size.height),
                style = Stroke(2.dp.toPx())
            )
        }
    }
}

/** Pratinjau foto dengan zoom; ketuk untuk menandai komet. */
@Composable
private fun MarkBox(title: String, bmp: Bitmap, mark: FloatArray?, enabled: Boolean, onMark: (FloatArray) -> Unit) {
    var scale by remember(bmp) { mutableFloatStateOf(1f) }
    var offset by remember(bmp) { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    Text(if (mark == null) "$title: ketuk komet" else "$title: komet ditandai ✓", style = MaterialTheme.typography.bodyMedium)
    Box(
        Modifier
            .fillMaxWidth()
            .height(260.dp)
            .background(Color.Black)
            .clipToBounds()
            .onSizeChanged { box = it }
            .pointerInput(bmp, enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { pos ->
                    // batalkan zoom/geser (graphicsLayer berporos di tengah), lalu ContentScale.Fit
                    val px = box.width / 2f + (pos.x - box.width / 2f - offset.x) / scale
                    val py = box.height / 2f + (pos.y - box.height / 2f - offset.y) / scale
                    val fit = minOf(box.width / bmp.width.toFloat(), box.height / bmp.height.toFloat())
                    val u = (px - (box.width - bmp.width * fit) / 2f) / (bmp.width * fit)
                    val v = (py - (box.height - bmp.height * fit) / 2f) / (bmp.height * fit)
                    if (u in 0f..1f && v in 0f..1f) onMark(floatArrayOf(u, v))
                }
            }
            .pointerInput(bmp) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val s = (scale * zoom).coerceIn(1f, 12f)
                    val k = s / scale
                    // perbesar di sekitar jari, bukan di tengah kotak
                    val c = Offset(centroid.x - box.width / 2f, centroid.y - box.height / 2f)
                    offset = if (s == 1f) Offset.Zero else (offset - c) * k + c + pan
                    scale = s
                }
            }
    ) {
        Image(
            bmp.asImageBitmap(), title,
            Modifier.fillMaxSize().graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
            contentScale = ContentScale.Fit
        )
        if (mark != null) Canvas(Modifier.fillMaxSize()) {
            val fit = minOf(size.width / bmp.width, size.height / bmp.height)
            val px = (size.width - bmp.width * fit) / 2f + mark[0] * bmp.width * fit
            val py = (size.height - bmp.height * fit) / 2f + mark[1] * bmp.height * fit
            val c = Offset(
                size.width / 2f + (px - size.width / 2f) * scale + offset.x,
                size.height / 2f + (py - size.height / 2f) * scale + offset.y
            )
            drawCircle(Color(0xFF4DD0E1), radius = 14.dp.toPx(), center = c, style = Stroke(2.dp.toPx()))
        }
    }
}
