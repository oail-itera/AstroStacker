package id.ac.itera.astrostack

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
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
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.graphicsLayer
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
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let { vm.usePhoto(it) } }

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

        // satu jari = kuas / garis horizon, dua jari = zoom & geser
        var zoom by remember { mutableFloatStateOf(1f) }
        var pan by remember { mutableStateOf(Offset.Zero) }
        Box(
            Modifier
                .fillMaxWidth()
                .weight(0.5f)
                .background(Color.Black)
                .clipToBounds()
                .pointerInput(vm.pw, vm.ph, vm.tool) {
                    if (vm.pw == 0) return@pointerInput
                    fun toPreview(p: Offset): Offset {
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val x = cx + (p.x - cx - pan.x) / zoom
                        val y = cy + (p.y - cy - pan.y) / zoom
                        val g = bgeom(size.width.toFloat(), size.height.toFloat(), vm.pw, vm.ph)
                        return Offset((x - g.ox) / g.s, (y - g.oy) / g.s)
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        var last: Offset? = null
                        var transforming = false
                        var moved = false
                        while (true) {
                            val ev = awaitPointerEvent()
                            val pressed = ev.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break
                            if (pressed.size >= 2) {
                                // sapuan yang terlanjur dimulai sebelum jari kedua menempel dibatalkan
                                if (!transforming && last != null) vm.undoLast()
                                transforming = true
                                last = null
                                finger = null
                                path.clear()
                                val z = (zoom * ev.calculateZoom()).coerceIn(1f, 10f)
                                pan = if (z == 1f) Offset.Zero else pan * (z / zoom) + ev.calculatePan()
                                zoom = z
                                ev.changes.forEach { it.consume() }
                            } else if (!transforming) {
                                val p = pressed[0].position
                                if (!moved && (p - down.position).getDistance() < viewConfiguration.touchSlop / 2) continue
                                pressed[0].consume()
                                finger = p
                                if (vm.tool == 2) {
                                    if (!moved) path.add(down.position)
                                    path.add(p)
                                } else {
                                    if (!moved) vm.beginStroke()
                                    val q = toPreview(p)
                                    val l = last ?: toPreview(down.position)
                                    vm.strokeTo(l.x, l.y, q.x, q.y, vm.brush / zoom)
                                    last = q
                                }
                                moved = true
                            }
                        }
                        if (vm.tool == 2 && !transforming && path.size >= 2) {
                            vm.horizon(path.map { val q = toPreview(it); q.x to q.y })
                        }
                        path.clear()
                        finger = null
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val bmp = vm.preview
            if (bmp != null) {
                Image(
                    bmp.asImageBitmap(), "Pratinjau blend",
                    Modifier.fillMaxSize().graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = pan.x, translationY = pan.y),
                    contentScale = ContentScale.Fit
                )
                Canvas(Modifier.fillMaxSize()) {
                    val g = bgeom(size.width, size.height, vm.pw, vm.ph)
                    finger?.let { f ->
                        // ukuran kuas tetap di layar: saat zoom, area yang diusap jadi lebih kecil
                        if (vm.tool != 2) drawCircle(Color.White, radius = vm.brush * g.s, center = f, style = Stroke(1.5.dp.toPx()))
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

            Text("Latar depan", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pickPhoto.launch(arrayOf("image/*")) }, enabled = enabled, modifier = Modifier.weight(1f)) {
                    Text(if (vm.photoUsed) "Ganti foto" else "Pakai foto lain")
                }
                if (vm.photoUsed) {
                    OutlinedButton(onClick = { vm.useStackForeground() }, enabled = enabled, modifier = Modifier.weight(1f)) { Text("Dari stacking") }
                }
            }
            Text(
                "Foto lain bisa diambil saat senja, siang, atau dengan eksposur panjang, asalkan posisi tripod, zoom, dan rasionya sama. " +
                        "Posisinya disesuaikan otomatis.",
                style = MaterialTheme.typography.bodySmall, color = Color.Gray
            )
            Row {
                Text("Kecerahan latar depan", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text("%+.1f EV".format(vm.ev), style = MaterialTheme.typography.bodySmall)
            }
            Slider(value = vm.ev, onValueChange = { vm.updateEv((it * 10f).roundToInt() / 10f) }, valueRange = -4f..4f, enabled = enabled)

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
                OutlinedButton(onClick = { vm.resetMask() }, enabled = enabled, modifier = Modifier.weight(1f)) { Text("Masker otomatis") }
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
                "Satu jari = kuas, dua jari = zoom dan geser. Ukuran kuas mengikuti layar, jadi zoom dulu untuk memperbaiki tepi yang halus. " +
                        "Hasil blend diteruskan ke editor; sampel background extraction di area latar depan diabaikan otomatis.",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )
        }
    }
}
