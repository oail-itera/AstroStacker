package id.ac.itera.astrostack

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sqrt

// Pemetaan slider (0..1) ke parameter supaya nilai kecil mudah diatur
private const val BLACK_MAX = 0.25f
private const val MID_SPAN = 3.699f            // log10(0.5 / 1e-4)
private fun blackFrom(s: Float) = BLACK_MAX * s * s
private fun blackTo(v: Float) = sqrt((v / BLACK_MAX).coerceIn(0f, 1f))
private fun midFrom(s: Float) = 10f.pow(log10(0.5f) - s * MID_SPAN)
private fun midTo(m: Float) = ((log10(0.5f) - log10(m.coerceIn(1e-4f, 0.5f))) / MID_SPAN).coerceIn(0f, 1f)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(vm: EditorViewModel, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    if (vm.cropping) {
        CropEditor(vm)
        return
    }
    val p = vm.params
    val enabled = !vm.busy && vm.preview != null
    val stamp = remember(vm.title) { SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) }
    val saveJpeg = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { u ->
        u?.let { vm.export(it, jpeg = true) }
    }
    val saveTiff = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/tiff")) { u ->
        u?.let { vm.export(it, jpeg = false) }
    }

    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        // Bilah atas
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Kembali") }
            Image(painterResource(R.drawable.logo_app), "Logo AstroStacker", Modifier.size(28.dp))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text("Editor", style = MaterialTheme.typography.titleMedium)
                Text(vm.title, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
            if (vm.busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        }

        // Pratinjau (cubit untuk zoom, ketuk dua jari untuk geser)
        var scale by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        var boxSize by remember { mutableStateOf(IntSize.Zero) }
        val tapEnabled = p.bgExtract && p.showSamples && !vm.busy
        Box(
            Modifier
                .fillMaxWidth()
                .weight(0.45f)
                .background(Color.Black)
                .clipToBounds()
                .onSizeChanged { boxSize = it }
                .pointerInput(tapEnabled, vm.preview) {
                    if (!tapEnabled) return@pointerInput
                    detectTapGestures { pos ->
                        val bmp = vm.preview ?: return@detectTapGestures
                        // batalkan zoom/geser (graphicsLayer berporos di tengah)
                        val cx = boxSize.width / 2f
                        val cy = boxSize.height / 2f
                        val px = cx + (pos.x - cx - offset.x) / scale
                        val py = cy + (pos.y - cy - offset.y) / scale
                        // ContentScale.Fit: gambar di tengah box
                        val fit = minOf(boxSize.width / bmp.width.toFloat(), boxSize.height / bmp.height.toFloat())
                        val dw = bmp.width * fit
                        val dh = bmp.height * fit
                        val u = (px - (boxSize.width - dw) / 2f) / dw * 2f - 1f
                        val v = (py - (boxSize.height - dh) / 2f) / dh * 2f - 1f
                        if (u in -1f..1f && v in -1f..1f) vm.toggleSampleAt(u, v)
                    }
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 8f)
                        offset = if (scale == 1f) Offset.Zero else offset + pan
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            vm.preview?.let { bmp ->
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Pratinjau",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().graphicsLayer(
                        scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y
                    )
                )
            } ?: Text(if (vm.busy) "Memuat…" else "Belum ada gambar", color = Color.Gray)
        }

        // Kontrol
        Column(
            Modifier
                .fillMaxWidth()
                .weight(0.55f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (vm.status.isNotEmpty()) Text(vm.status, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalButton(onClick = { vm.autoAll() }, enabled = enabled, modifier = Modifier.weight(1f)) { Text("Auto") }
                FilledTonalButton(onClick = { vm.autoColor() }, enabled = enabled, modifier = Modifier.weight(1f)) { Text("Warna") }
                FilledTonalButton(onClick = { vm.autoStretch() }, enabled = enabled, modifier = Modifier.weight(1f)) { Text("Stretch") }
                OutlinedButton(onClick = { vm.reset() }, enabled = enabled, modifier = Modifier.weight(1f)) { Text("Reset") }
            }

            // Crop: dilakukan pertama; pengeditan setelahnya hanya memakai area crop
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Crop", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    Text(
                        if (vm.crop.isFull) "Seluruh gambar (${vm.workW}×${vm.workH})"
                        else "${vm.workW}×${vm.workH} px dari ${vm.fullW}×${vm.fullH}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                OutlinedButton(onClick = { vm.startCrop() }, enabled = enabled) { Text("Atur crop") }
            }

            Section("Background extraction")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = p.bgExtract, onCheckedChange = { vm.update(p.copy(bgExtract = it)) }, enabled = enabled)
                Spacer(Modifier.width(8.dp))
                Text("Hapus gradien latar (polusi cahaya, vignetting)")
            }
            if (p.bgExtract) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = p.bgMethod == 0, enabled = enabled,
                        onClick = { vm.update(p.copy(bgMethod = 0)) },
                        label = { Text("Polinomial") }
                    )
                    FilterChip(
                        selected = p.bgMethod == 1, enabled = enabled,
                        onClick = { vm.update(p.copy(bgMethod = 1)) },
                        label = { Text("RBF") }
                    )
                }
                if (p.bgMethod == 0) {
                    ParamSlider("Derajat polinomial", "${p.bgDegree}", (p.bgDegree - 1) / 3f, enabled) {
                        val d = Math.round(it * 3f) + 1
                        if (d != p.bgDegree) vm.update(p.copy(bgDegree = d))
                    }
                } else {
                    ParamSlider("Smoothing", "%.2f".format(p.bgSmoothing), p.bgSmoothing, enabled) {
                        val v = Math.round(it * 20f) / 20f
                        if (v != p.bgSmoothing) vm.update(p.copy(bgSmoothing = v))
                    }
                }
                ParamSlider("Toleransi sampel", "%.1f".format(p.bgTolerance), (p.bgTolerance - 0.3f) / 3.7f, enabled) {
                    val t = Math.round((0.3f + it * 3.7f) * 10f) / 10f
                    if (t != p.bgTolerance) vm.update(p.copy(bgTolerance = t))
                }
                ParamSlider("Sampel per baris", "${p.bgGrid}", (p.bgGrid - 12) / 28f, enabled) {
                    val g = Math.round(12f + it * 28f)
                    if (g != p.bgGrid) vm.update(p.copy(bgGrid = g))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = p.showSamples, onCheckedChange = { vm.update(p.copy(showSamples = it)) }, enabled = enabled)
                    Spacer(Modifier.width(8.dp))
                    Text("Tampilkan & edit sampel", Modifier.weight(1f))
                    TextButton(onClick = { vm.resetSamples() }, enabled = enabled) { Text("Reset sampel") }
                }
                Text(
                    (if (p.showSamples) "Ketuk kotak di pratinjau untuk mengubah dipakai (hijau) / ditolak (merah); " +
                            "kotak terisi penuh = diubah manual. " else "") +
                            if (p.bgMethod == 0) "Derajat 1–2 untuk foto Bima Sakti; 3–4 untuk gradien rumit."
                            else "RBF mengikuti gradien tak beraturan (kubah cahaya kota, airglow). Smoothing kecil = lebih detail, " +
                                    "tapi pastikan sampel di atas Bima Sakti ditolak (merah) agar tidak ikut terhapus.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Gray
                )
            }

            Section("Stretch")
            ParamSlider("Titik hitam", "%.4f".format(p.black), blackTo(p.black), enabled) {
                vm.update(p.copy(black = blackFrom(it)))
            }
            ParamSlider("Kekuatan stretch", "midtone %.4f".format(p.mid), midTo(p.mid), enabled) {
                vm.update(p.copy(mid = midFrom(it)))
            }
            ParamSlider("Titik putih", "%.2f".format(p.white), (p.white - 0.05f) / 0.95f, enabled) {
                vm.update(p.copy(white = 0.05f + it * 0.95f))
            }

            Section("Warna")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = p.neutralize, onCheckedChange = { vm.update(p.copy(neutralize = it)) }, enabled = enabled)
                Spacer(Modifier.width(8.dp))
                Text("Netralkan latar langit")
            }
            ParamSlider("White balance merah", "×%.2f".format(p.gainR), (log2(p.gainR) + 2f) / 4f, enabled) {
                vm.update(p.copy(gainR = 2f.pow(it * 4f - 2f)))
            }
            ParamSlider("White balance biru", "×%.2f".format(p.gainB), (log2(p.gainB) + 2f) / 4f, enabled) {
                vm.update(p.copy(gainB = 2f.pow(it * 4f - 2f)))
            }
            ParamSlider("Hapus green noise (SCNR)", "${(p.scnr * 100).toInt()}%", p.scnr, enabled) {
                vm.update(p.copy(scnr = it))
            }
            ParamSlider("Saturasi", "%.2f".format(p.saturation), p.saturation / 3f, enabled) {
                vm.update(p.copy(saturation = it * 3f))
            }

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { saveJpeg.launch("edit_$stamp.jpg") }, enabled = enabled, modifier = Modifier.weight(1f)) {
                    Text("Simpan JPEG")
                }
                OutlinedButton(onClick = { saveTiff.launch("edit_$stamp.tif") }, enabled = enabled, modifier = Modifier.weight(1f)) {
                    Text("Simpan TIFF 16-bit")
                }
            }
            Text(
                "Pratinjau memakai resolusi kecil; file disimpan dalam resolusi penuh.",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp)
    )
}

@Composable
private fun ParamSlider(label: String, value: String, pos: Float, enabled: Boolean, onChange: (Float) -> Unit) {
    Column {
        Row {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(value, style = MaterialTheme.typography.bodySmall)
        }
        Slider(value = pos.coerceIn(0f, 1f), onValueChange = onChange, enabled = enabled)
    }
}
