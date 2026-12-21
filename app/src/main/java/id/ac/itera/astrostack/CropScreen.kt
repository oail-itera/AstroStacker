package id.ac.itera.astrostack

import android.graphics.Bitmap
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import id.ac.itera.astrostack.engine.CropMath
import id.ac.itera.astrostack.engine.CropRect
import kotlin.math.min
import kotlin.math.roundToInt

private class Geom(val ox: Float, val oy: Float, val dw: Float, val dh: Float)

/** Posisi gambar di dalam kotak tampilan (ContentScale.Fit, di tengah). */
private fun geom(w: Float, h: Float, bw: Int, bh: Int): Geom {
    val s = min(w / bw, h / bh)
    val dw = bw * s
    val dh = bh * s
    return Geom((w - dw) / 2f, (h - dh) / 2f, dw, dh)
}

/** Rasio aspek preset: null = bebas, -1 = sama dengan gambar asli. */
private val PRESETS = listOf<Pair<String, Float?>>(
    "Bebas" to null, "Asli" to -1f, "1:1" to 1f, "4:3" to 4f / 3f, "3:4" to 3f / 4f,
    "3:2" to 1.5f, "2:3" to 2f / 3f, "16:9" to 16f / 9f, "9:16" to 9f / 16f
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CropEditor(vm: EditorViewModel) {
    BackHandler { vm.cancelCrop() }
    val bmp = vm.cropPreview
    var preset by remember { mutableIntStateOf(0) }

    // rasio dalam satuan ternormalisasi (lebar/tinggi relatif ukuran gambar)
    fun aspectN(i: Int): Float? {
        val a = PRESETS[i].second ?: return null
        if (vm.fullW == 0 || vm.fullH == 0) return null
        val px = if (a < 0f) vm.fullW / vm.fullH.toFloat() else a
        return px * vm.fullH / vm.fullW
    }

    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { vm.cancelCrop() }) { Text("Batal") }
            Text("Crop", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Button(onClick = { vm.applyCrop() }, enabled = !vm.busy) { Text("Terapkan") }
        }

        Box(
            Modifier.fillMaxWidth().weight(1f).background(Color.Black).clipToBounds(),
            contentAlignment = Alignment.Center
        ) {
            if (bmp != null) {
                CropOverlay(bmp, vm.cropDraft, aspectN(preset)) { vm.cropDraft = it }
            } else {
                Text("Memuat…", color = Color.Gray)
            }
        }

        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val d = vm.cropDraft
            Text(
                "Ukuran hasil: ${(d.w * vm.fullW).roundToInt()} × ${(d.h * vm.fullH).roundToInt()} px " +
                        "(asli ${vm.fullW} × ${vm.fullH})",
                style = MaterialTheme.typography.bodyMedium
            )
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PRESETS.forEachIndexed { i, (label, _) ->
                    FilterChip(
                        selected = preset == i,
                        onClick = {
                            preset = i
                            aspectN(i)?.let { vm.cropDraft = CropMath.fitAspect(vm.cropDraft, it) }
                        },
                        label = { Text(label) }
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.autoTrimDraft() }, modifier = Modifier.weight(1f)) { Text("Buang tepi kosong") }
                OutlinedButton(onClick = { preset = 0; vm.cropDraft = CropRect.FULL }, modifier = Modifier.weight(1f)) { Text("Reset") }
            }
            Text(
                "Seret sudut untuk mengubah ukuran, seret bagian tengah untuk menggeser. " +
                        "\"Buang tepi kosong\" memotong pinggiran gelap sisa alignment stacking. " +
                        "Setelah diterapkan, auto warna/stretch dan background extraction dihitung ulang hanya dari area crop.",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )
        }
    }
}

@Composable
private fun CropOverlay(bmp: Bitmap, rect: CropRect, aspectN: Float?, onChange: (CropRect) -> Unit) {
    val img = remember(bmp) { bmp.asImageBitmap() }
    val cur by rememberUpdatedState(rect)
    val asp by rememberUpdatedState(aspectN)
    val change by rememberUpdatedState(onChange)

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(bmp) {
                var mode = -1
                var live = cur
                detectDragGestures(
                    onDragStart = { p ->
                        live = cur
                        val g = geom(size.width.toFloat(), size.height.toFloat(), bmp.width, bmp.height)
                        val c = live
                        val corners = listOf(
                            Offset(g.ox + c.l * g.dw, g.oy + c.t * g.dh),
                            Offset(g.ox + c.r * g.dw, g.oy + c.t * g.dh),
                            Offset(g.ox + c.r * g.dw, g.oy + c.b * g.dh),
                            Offset(g.ox + c.l * g.dw, g.oy + c.b * g.dh)
                        )
                        val near = corners.indices.minByOrNull { (corners[it] - p).getDistance() } ?: 0
                        val inside = p.x in corners[0].x..corners[2].x && p.y in corners[0].y..corners[2].y
                        mode = when {
                            (corners[near] - p).getDistance() < 48.dp.toPx() -> near
                            inside -> 4
                            else -> -1
                        }
                    },
                    onDragEnd = { mode = -1 },
                    onDragCancel = { mode = -1 }
                ) { ch, delta ->
                    if (mode >= 0) {
                        ch.consume()
                        val g = geom(size.width.toFloat(), size.height.toFloat(), bmp.width, bmp.height)
                        live = CropMath.drag(live, mode, delta.x / g.dw, delta.y / g.dh, asp)
                        change(live)
                    }
                }
            }
    ) {
        Image(img, contentDescription = "Pratinjau crop", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        Canvas(Modifier.fillMaxSize()) {
            val g = geom(size.width, size.height, bmp.width, bmp.height)
            val l = g.ox + rect.l * g.dw
            val t = g.oy + rect.t * g.dh
            val r = g.ox + rect.r * g.dw
            val b = g.oy + rect.b * g.dh
            val dim = Color.Black.copy(alpha = 0.6f)
            drawRect(dim, Offset(0f, 0f), Size(size.width, t))
            drawRect(dim, Offset(0f, b), Size(size.width, size.height - b))
            drawRect(dim, Offset(0f, t), Size(l, b - t))
            drawRect(dim, Offset(r, t), Size(size.width - r, b - t))
            // garis sepertiga
            val guide = Color.White.copy(alpha = 0.35f)
            for (k in 1..2) {
                val x = l + (r - l) * k / 3f
                val y = t + (b - t) * k / 3f
                drawLine(guide, Offset(x, t), Offset(x, b), strokeWidth = 1.dp.toPx())
                drawLine(guide, Offset(l, y), Offset(r, y), strokeWidth = 1.dp.toPx())
            }
            drawRect(Color.White, Offset(l, t), Size(r - l, b - t), style = Stroke(2.dp.toPx()))
            // pegangan sudut berbentuk L
            val len = 18.dp.toPx()
            val sw = 4.dp.toPx()
            for ((cx, cy, sx, sy) in listOf(
                arrayOf(l, t, 1f, 1f), arrayOf(r, t, -1f, 1f), arrayOf(r, b, -1f, -1f), arrayOf(l, b, 1f, -1f)
            )) {
                drawLine(Color.White, Offset(cx, cy), Offset(cx + sx * len, cy), strokeWidth = sw)
                drawLine(Color.White, Offset(cx, cy), Offset(cx, cy + sy * len), strokeWidth = sw)
            }
        }
    }
}
