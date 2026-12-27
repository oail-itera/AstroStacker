package id.ac.itera.astrostack

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { AppRoot() }
            }
        }
    }
}

@Composable
fun AppRoot() {
    val stackVm: StackViewModel = viewModel()
    val editVm: EditorViewModel = viewModel()
    val blendVm: BlendViewModel = viewModel()
    val videoVm: VideoViewModel = viewModel()
    val timelapseVm: TimelapseViewModel = viewModel()
    var screen by rememberSaveable { mutableStateOf("stack") }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    when (screen) {
        "edit" -> EditorScreen(editVm, onBack = { screen = "stack" })
        "about" -> AboutScreen(onBack = { screen = "stack" })
        "blend" -> BlendScreen(
            blendVm,
            onBack = { screen = "stack" },
            onDone = { f, mask -> editVm.openFile(f, "Hasil blend", mask); screen = "edit" }
        )
        // statusBarsPadding di sini "memakai" inset status bar, sehingga systemBarsPadding di layar
        // di bawahnya tidak menambah jarak dobel
        else -> Column(Modifier.fillMaxSize().statusBarsPadding()) {
            // Tab Foto (layar stacking yang sudah ada) | Video (lucky imaging & timelapse) | Timelapse (foto → video)
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Foto") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Video") })
                Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("Timelapse") })
            }
            if (tab == 0) {
                StackScreen(
                    stackVm,
                    onEditResult = { f -> editVm.openFile(f, "Hasil stack"); screen = "edit" },
                    onEditUri = { u -> editVm.openUri(u); screen = "edit" },
                    onAbout = { screen = "about" },
                    onBlend = { sky, fg -> blendVm.open(sky, fg, stackVm.resultMask, stackVm.resultFineMask); screen = "blend" }
                )
            } else if (tab == 1) {
                VideoScreen(
                    videoVm,
                    onEdit = { f, auto -> editVm.openFile(f, "Hasil video", null, auto); screen = "edit" }
                )
            } else {
                TimelapseScreen(timelapseVm)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StackScreen(
    vm: StackViewModel,
    onEditResult: (java.io.File) -> Unit,
    onEditUri: (Uri) -> Unit,
    onAbout: () -> Unit,
    onBlend: (java.io.File, java.io.File) -> Unit
) {
    val openForEdit = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(onEditUri)
    }
    val view = LocalView.current
    DisposableEffect(vm.running) {
        view.keepScreenOn = vm.running
        onDispose { view.keepScreenOn = false }
    }
    val stamp = remember(vm.preview) { SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) }
    val saveTiff = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/tiff")) { uri ->
        uri?.let { vm.save(it, tiff = true) }
    }
    val saveJpeg = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { uri ->
        uri?.let { vm.save(it, tiff = false) }
    }

    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(
                painter = painterResource(R.drawable.logo_app),
                contentDescription = "Logo AstroStacker",
                modifier = Modifier.size(48.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Stacking astrofoto dari JPG, HEIF, dan DNG",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            TextButton(onClick = onAbout) { Text("Tentang") }
        }

        val idle = !vm.running
        OutlinedButton(
            onClick = { openForEdit.launch(arrayOf("image/tiff", "image/jpeg", "image/png", "image/*")) },
            enabled = idle,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Buka gambar untuk diedit (TIFF/JPEG/PNG)") }
        FrameCard("Light", "Foto objek langit (wajib, minimal 2)", vm.lights, idle)
        FrameCard("Dark", "Lensa ditutup, ISO & eksposur sama dengan light", vm.darks, idle)
        FrameCard("Flat", "Bidang terang merata, fokus & aperture sama", vm.flats, idle)
        FrameCard("Bias", "Eksposur tercepat, lensa ditutup", vm.biases, idle)

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("Mode", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !vm.startrail,
                        onClick = { vm.startrail = false },
                        label = { Text("Stacking (align bintang)") },
                        enabled = idle
                    )
                    FilterChip(
                        selected = vm.startrail,
                        onClick = { vm.startrail = true },
                        label = { Text("Star trail") },
                        enabled = idle
                    )
                }
                if (vm.startrail) {
                    Text(
                        "Tanpa registrasi: tiap piksel mengambil nilai paling terang dari semua frame. " +
                                "Frame diurutkan menurut nama file. Kamera harus diam di tripod.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = vm.comet, onCheckedChange = { vm.comet = it }, enabled = idle)
                        Spacer(Modifier.width(8.dp))
                        Text("Efek komet (ekor jejak memudar)")
                    }
                } else {
                Text("Sigma clipping κ = ${"%.1f".format(vm.kappa)}")
                Text(
                    "Lebih kecil = lebih agresif membuang jejak satelit/pesawat",
                    style = MaterialTheme.typography.bodySmall
                )
                Slider(
                    value = vm.kappa,
                    onValueChange = { vm.kappa = it },
                    valueRange = 1.5f..4f,
                    steps = 4,
                    enabled = idle
                )
                Text("Area acuan alignment: ${(vm.area * 100).toInt()}% tengah frame")
                Text(
                    "Bintang hanya dicari di area ini. Kecilkan agar cap waktu, latar depan, dan tepi lensa diabaikan.",
                    style = MaterialTheme.typography.bodySmall
                )
                Slider(
                    value = vm.area,
                    onValueChange = { vm.area = (Math.round(it * 10f) / 10f) },
                    valueRange = 0.3f..1f,
                    steps = 6,
                    enabled = idle
                )
                Text("Model registrasi", style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Otomatis" to 3, "Kuadrat" to 2, "Geser + putar" to 1).forEach { (label, ord) ->
                        FilterChip(selected = vm.regOrder == ord, onClick = { vm.regOrder = ord }, label = { Text(label) }, enabled = idle)
                    }
                }
                Text(
                    "Otomatis memakai model kubik bila bintang cukup (lensa sudut lebar HP). " +
                            "Pilih Geser + putar untuk lensa tele/teleskop atau bila bintang sangat sedikit.",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = vm.foreground, onCheckedChange = { vm.foreground = it }, enabled = idle)
                    Spacer(Modifier.width(8.dp))
                    Text("Bekukan latar depan (pohon, bangunan, tanah)")
                }
                if (vm.foreground) {
                    Text(
                        "Selain stack langit, dibuat juga stack tanpa alignment agar tanah/pohon tetap tajam. " +
                                "Setelah selesai, tekan \"Blend latar depan\" untuk mengatur masker.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    FrameCard(
                        "Latar depan terpisah (opsional)",
                        "Mis. foto blue hour/eksposur panjang dari posisi sama; kosongkan untuk memakai light",
                        vm.fgFrames, idle
                    )
                }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = vm.halfRes, onCheckedChange = { vm.halfRes = it }, enabled = idle)
                    Spacer(Modifier.width(8.dp))
                    Text("Setengah resolusi (lebih cepat & hemat memori)")
                }
            }
        }

        if (vm.running) {
            LinearProgressIndicator(progress = { vm.progress }, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { vm.cancel() }, modifier = Modifier.fillMaxWidth()) { Text("Batalkan") }
        } else {
            Button(
                onClick = { vm.start() },
                enabled = vm.lights.size >= 2,
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (vm.startrail) "Buat star trail" else "Mulai stacking") }
        }

        vm.preview?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Hasil stacking",
                modifier = Modifier.fillMaxWidth(),
                contentScale = ContentScale.FillWidth
            )
            val fgFile = vm.resultFg
            if (fgFile != null) {
                Button(
                    onClick = { vm.resultTiff?.let { onBlend(it, fgFile) } },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Blend latar depan (masker langit/tanah)") }
            }
            Button(
                onClick = { vm.resultTiff?.let(onEditResult) },
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (fgFile != null) "Edit hasil tanpa blend" else "Edit hasil (stretch, warna, SCNR…)") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { saveTiff.launch("stack_$stamp.tif") }, modifier = Modifier.weight(1f)) {
                    Text("Simpan TIFF 16-bit")
                }
                OutlinedButton(onClick = { saveJpeg.launch("stack_$stamp.jpg") }, modifier = Modifier.weight(1f)) {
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

@Composable
fun FrameCard(title: String, hint: String, list: SnapshotStateList<Uri>, enabled: Boolean) {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        list.addAll(uris.filter { it !in list })
    }
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("$title: ${list.size} file", style = MaterialTheme.typography.titleMedium)
                Text(hint, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { list.clear() }, enabled = enabled && list.isNotEmpty()) { Text("Hapus") }
            Button(onClick = { pick.launch(arrayOf("image/*")) }, enabled = enabled) { Text("Pilih") }
        }
    }
}
