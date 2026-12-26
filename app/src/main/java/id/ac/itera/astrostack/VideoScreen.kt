package id.ac.itera.astrostack

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val LAYER_LABELS = listOf("Lapis 1 (detail halus, 1 px)", "Lapis 2 (2 px)", "Lapis 3 (4 px)", "Lapis 4 (8 px)", "Lapis 5 (16 px)")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoScreen(vm: VideoViewModel, onEdit: (File, Boolean) -> Unit) {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.pickVideo(it) }
    }
    val view = LocalView.current
    DisposableEffect(vm.running) {
        view.keepScreenOn = vm.running
        onDispose { view.keepScreenOn = false }
    }
    val stamp = remember(vm.preview) { SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) }
    val saveTiff = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/tiff")) { u ->
        u?.let { vm.save(it, tiff = true) }
    }
    val saveJpeg = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { u ->
        u?.let { vm.save(it, tiff = false) }
    }
    val idle = !vm.running

    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Stack dari video", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Bulan/Matahari/planet dari kamera HP di eyepiece teleskop, atau video timelapse malam.",
            style = MaterialTheme.typography.bodySmall
        )

        // ---- Pilih video ----
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (vm.videoUri == null) "Belum ada video" else vm.videoName, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                        vm.info?.let { inf ->
                            val wh = if (inf.rotation == 90 || inf.rotation == 270) "${inf.height}×${inf.width}" else "${inf.width}×${inf.height}"
                            Text(
                                "$wh · ${"%.1f".format(inf.durationMs / 1000f)} dtk · " +
                                        "${if (inf.fps > 0) "%.0f fps".format(inf.fps) else "fps ?"} · ±${inf.frameCount} frame",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    Button(onClick = { pick.launch(arrayOf("video/*")) }, enabled = idle) { Text("Pilih video") }
                }
            }
        }

        // ---- Mode ----
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Mode", style = MaterialTheme.typography.titleSmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Bulan / Matahari / Planet", "Timelapse → Stacking", "Timelapse → Star trail").forEachIndexed { i, label ->
                        FilterChip(selected = vm.mode == i, onClick = { vm.mode = i }, label = { Text(label) }, enabled = idle)
                    }
                }
                when (vm.mode) {
                    0 -> LuckySettings(vm, idle)
                    else -> TimelapseSettings(vm, idle)
                }
            }
        }

        if (vm.running) {
            LinearProgressIndicator(progress = { vm.progress }, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { vm.cancel() }, modifier = Modifier.fillMaxWidth()) { Text("Batalkan") }
        } else {
            Button(onClick = { vm.start() }, enabled = vm.videoUri != null, modifier = Modifier.fillMaxWidth()) {
                Text(when (vm.mode) { 0 -> "Mulai lucky imaging"; 1 -> "Stack timelapse"; else -> "Buat star trail" })
            }
        }

        // ---- Hasil ----
        vm.preview?.let { bmp ->
            var scale by remember { mutableFloatStateOf(1f) }
            var offset by remember { mutableStateOf(Offset.Zero) }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(320.dp)
                    .background(Color.Black)
                    .clipToBounds()
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 8f)
                            offset = if (scale == 1f) Offset.Zero else offset + pan
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Image(
                    bmp.asImageBitmap(), "Hasil",
                    Modifier.fillMaxSize().graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
                    contentScale = ContentScale.Fit
                )
                if (vm.sharpening) CircularProgressIndicator(Modifier.align(Alignment.TopEnd).padding(8.dp).size(20.dp), strokeWidth = 2.dp)
            }
            Text("Cubit untuk zoom dan memeriksa detail.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)

            if (vm.resultMode == 0) SharpenPanel(vm, idle)

            Button(
                onClick = { vm.toEditor(onEdit) },
                enabled = idle,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Lanjut ke editor (crop, warna, stretch…)") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { saveTiff.launch("video_$stamp.tif") }, enabled = idle, modifier = Modifier.weight(1f)) {
                    Text("Simpan TIFF 16-bit")
                }
                OutlinedButton(onClick = { saveJpeg.launch("video_$stamp.jpg") }, enabled = idle, modifier = Modifier.weight(1f)) {
                    Text("Simpan JPEG")
                }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LuckySettings(vm: VideoViewModel, idle: Boolean) {
    Text(
        "Lucky imaging: frame paling tajam dipilih, diselaraskan per bagian (titik alignment), lalu ditumpuk. " +
                "Cocok untuk HP yang ditempel di eyepiece teleskop manual; Bulan yang bergeser di frame tetap terkejar.",
        style = MaterialTheme.typography.bodySmall
    )
    Text("Frame terbaik dipakai: ${vm.keepPercent.roundToInt()}%")
    Slider(
        value = vm.keepPercent, onValueChange = { vm.keepPercent = (it / 5f).roundToInt() * 5f },
        valueRange = 5f..100f, enabled = idle
    )
    Text(
        "Seeing buruk → 10–20%; seeing bagus atau video pendek → 30–50%.",
        style = MaterialTheme.typography.bodySmall, color = Color.Gray
    )
    Text("Titik alignment", style = MaterialTheme.typography.bodyMedium)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("Kecil" to 48, "Sedang" to 64, "Besar" to 96, "Global saja" to 0).forEach { (label, size) ->
            FilterChip(selected = vm.apSize == size, onClick = { vm.apSize = size }, label = { Text(label) }, enabled = idle)
        }
    }
    Text(
        "Bulan/Matahari: Sedang. Planet kecil di tengah frame: Global saja atau Kecil.",
        style = MaterialTheme.typography.bodySmall, color = Color.Gray
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(checked = vm.normalize, onCheckedChange = { vm.normalize = it }, enabled = idle)
        Spacer(Modifier.width(8.dp))
        Text("Samakan kecerahan antar-frame (auto-exposure HP)")
    }
    Text(
        "⚠ Matahari: selalu pakai filter surya yang benar di depan teleskop. Tanpa filter, mata dan sensor HP bisa rusak.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error
    )
}

@Composable
private fun TimelapseSettings(vm: VideoViewModel, idle: Boolean) {
    Text(
        if (vm.mode == 1) "Frame video diambil lalu diproses seperti foto: alignment bintang + sigma clipping."
        else "Frame video digabung tanpa alignment (nilai paling terang) menjadi jejak bintang.",
        style = MaterialTheme.typography.bodySmall
    )
    Text("Ambil setiap frame ke-${vm.step}")
    Slider(
        value = vm.step.toFloat(), onValueChange = { vm.step = it.roundToInt().coerceIn(1, 30) },
        valueRange = 1f..30f, enabled = idle
    )
    Text("Maksimum frame: ${vm.maxFrames}")
    Slider(
        value = vm.maxFrames.toFloat(), onValueChange = { vm.maxFrames = ((it / 20f).roundToInt() * 20).coerceIn(20, 1000) },
        valueRange = 20f..1000f, enabled = idle
    )
    Text("Perkiraan frame yang diproses: ${vm.estimatedTimelapseFrames()}", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
    if (vm.mode == 1) {
        Text("Area acuan alignment: ${(vm.area * 100).roundToInt()}% tengah frame")
        Slider(
            value = vm.area, onValueChange = { vm.area = Math.round(it * 10f) / 10f },
            valueRange = 0.3f..1f, steps = 6, enabled = idle
        )
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = vm.comet, onCheckedChange = { vm.comet = it }, enabled = idle)
            Spacer(Modifier.width(8.dp))
            Text("Efek komet (ekor jejak memudar)")
        }
    }
    Text(
        "Frame timelapse HP sudah terkompresi 8-bit, jadi hasil stacking langit dalam kalah dari foto DNG; untuk star trail hasilnya tetap bagus.",
        style = MaterialTheme.typography.bodySmall, color = Color.Gray
    )
}

@Composable
private fun SharpenPanel(vm: VideoViewModel, idle: Boolean) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Penajaman wavelet", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Text(
                "Seperti slider Registax: lapis kecil = detail halus (juga noise), lapis besar = struktur kasar. " +
                        "Mulai dari preset lalu sesuaikan sambil zoom.",
                style = MaterialTheme.typography.bodySmall, color = Color.Gray
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.presetMoon() }, enabled = idle, modifier = Modifier.weight(1f)) { Text("Preset Bulan") }
                TextButton(onClick = { vm.resetSharpen() }, enabled = idle, modifier = Modifier.weight(1f)) { Text("Tanpa penajaman") }
            }
            for (i in 0 until 5) {
                Row {
                    Text(LAYER_LABELS[i], Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text("%.1f".format(vm.gains[i]), style = MaterialTheme.typography.bodySmall)
                }
                Slider(value = vm.gains[i], onValueChange = { vm.setGain(i, (it * 10f).roundToInt() / 10f) }, valueRange = 0f..5f, enabled = idle)
            }
            Row {
                Text("Redam noise", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text("%.2f".format(vm.denoise), style = MaterialTheme.typography.bodySmall)
            }
            Slider(value = vm.denoise, onValueChange = { vm.updateDenoise(it) }, valueRange = 0f..1f, enabled = idle)
        }
    }
}
