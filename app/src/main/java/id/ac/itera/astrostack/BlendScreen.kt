package id.ac.itera.astrostack

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt

private class BGeom(val ox: Float, val oy: Float, val s: Float)

/** Skala & posisi gambar pratinjau (pw × ph) di dalam kotak tampilan (ContentScale.Fit). */
private fun bgeom(w: Float, h: Float, pw: Int, ph: Int): BGeom {
    val s = min(w / pw, h / ph)
    return BGeom((w - pw * s) / 2f, (h - ph * s) / 2f, s)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlendScreen(vm: BlendViewModel, onBack: () -> Unit, onDone: (File, SkyMask) -> Unit) {
    BackHandler(onBack = onBack)
    val enabled = !vm.busy && vm.preview != null
    // jejak jari: lingkaran kuas & garis horizon yang sedang digambar (koordinat layar)
    var finger by remember { mutableStateOf<Offset?>(null) }
    val path = remember { mutableStateListOf<Offset>() }

    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Kembali") }
            Text("Blend latar depan", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (vm.busy) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Button(onClick = { vm.finish(onDone) }, enabled = enabled) { Text("Lanjut edit") }
        }

        Box(
            Modifier
                .fillMaxWidth()
                .weight(0.5f)
                .background(Color.Black)
                .clipToBounds()
                .pointerInput(vm.pw, vm.ph, vm.tool) {
                    if (vm.pw == 0) return@pointerInput
                    var last: Offset? = null
                    fun toPreview(p: Offset): Offset {
                        val g = bgeom(size.width.toFloat(), size.height.toFloat(), vm.pw, vm.ph)
                        return Offset((p.x - g.ox) / g.s, (p.y - g.oy) / g.s)
                    }
                    detectDragGestures(
                        onDragStart = { p ->
                            finger = p
                            if (vm.tool == 2) {
                                path.clear(); path.add(p)
                            } else {
                                vm.beginStroke()
                                val q = toPreview(p)
                                vm.strokeTo(q.x, q.y, q.x, q.y)
                                last = q
                            }
                        },
                        onDragEnd = {
                            if (vm.tool == 2 && path.size >= 2) {
                                vm.horizon(path.map { val q = toPreview(it); q.x to q.y })
                            }
                            path.clear(); finger = null; last = null
                        },
                        onDragCancel = { path.clear(); finger = null; last = null }
                    ) { ch, _ ->
                        ch.consume()
                        val p = ch.position
                        finger = p
                        if (vm.tool == 2) {
                            path.add(p)
                        } else {
                            val q = toPreview(p)
                            val l = last ?: q
                            vm.strokeTo(l.x, l.y, q.x, q.y)
                            last = q
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val bmp = vm.preview
            if (bmp != null) {
                Image(bmp.asImageBitmap(), "Pratinjau blend", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                Canvas(Modifier.fillMaxSize()) {
                    val g = bgeom(size.width, size.height, vm.pw, vm.ph)
                    finger?.let { f ->
                        if (vm.tool != 2) {
                            drawCircle(Color.White, radius = vm.brush * g.s, center = f, style = Stroke(1.5.dp.toPx()))
                        }
                    }
                    for (i in 1 until path.size) {
                        drawLine(Color.Yellow, path[i - 1], path[i], strokeWidth = 3.dp.toPx())
                    }
                }
            } else {
                Text(if (vm.busy) "Memuat…" else "Belum ada data", color = Color.Gray)
            }
        }

        Column(
            Modifier
                .fillMaxWidth()
                .weight(0.5f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (vm.status.isNotEmpty()) Text(vm.status, style = MaterialTheme.typography.bodySmall)

            Text("Tampilan", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Gabungan", "Stack langit", "Stack latar depan").forEachIndexed { i, label ->
                    FilterChip(selected = vm.view == i, onClick = { vm.updateView(i) }, label = { Text(label) }, enabled = enabled)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = vm.overlay, onCheckedChange = { vm.updateOverlay(it) }, enabled = enabled)
                Spacer(Modifier.width(8.dp))
                Text("Arsir merah area latar depan")
            }

            Text("Alat masker", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Kuas langit", "Kuas latar depan", "Garis horizon").forEachIndexed { i, label ->
                    FilterChip(selected = vm.tool == i, onClick = { vm.tool = i }, label = { Text(label) }, enabled = enabled)
                }
            }
            if (vm.tool != 2) {
                Row {
                    Text("Ukuran kuas", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text("${vm.brush.roundToInt()} px", style = MaterialTheme.typography.bodySmall)
                }
                Slider(value = vm.brush, onValueChange = { vm.brush = it }, valueRange = 4f..200f, enabled = enabled)
            }
            Row {
                Text("Feather (kehalusan tepi)", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text("${vm.feather} px", style = MaterialTheme.typography.bodySmall)
            }
            Slider(
                value = vm.feather.toFloat(),
                onValueChange = { val r = it.roundToInt(); if (r != vm.feather) vm.updateFeather(r) },
                valueRange = 0f..60f,
                enabled = enabled
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.autoMask() }, enabled = enabled, modifier = Modifier.weight(1f)) { Text("Masker otomatis") }
                OutlinedButton(onClick = { vm.undoLast() }, enabled = enabled && vm.canUndo, modifier = Modifier.weight(1f)) { Text("Urungkan") }
            }
            Text(
                when (vm.tool) {
                    0 -> "Usap area yang seharusnya LANGIT (diambil dari stack yang diselaraskan ke bintang)."
                    1 -> "Usap area LATAR DEPAN (pohon, bangunan, batang) agar diambil dari stack tanpa alignment."
                    else -> "Tarik satu garis dari kiri ke kanan mengikuti horizon: di atas garis = langit, di bawah = latar depan. " +
                            "Lanjutkan dengan kuas untuk pohon atau objek yang menjulang."
                },
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )
            Text(
                "Tips: lihat \"Stack latar depan\" untuk memastikan tanah tajam, lalu kembali ke \"Gabungan\" dan periksa tepi " +
                        "pohon. Hasil blend diteruskan ke editor; sampel background extraction di area latar depan diabaikan otomatis.",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )
        }
    }
}
