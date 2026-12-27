package id.ac.itera.astrostack

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Pustaka pihak ketiga yang ikut dikemas di dalam aplikasi (lihat app/build.gradle.kts). */
private data class Library(
    val name: String,
    val artifact: String,
    val version: String,
    val copyright: String,
    val license: String,
    val url: String
)

private const val APACHE = "Apache License 2.0"

private val LIBRARIES = listOf(
    Library(
        "Kotlin Standard Library", "org.jetbrains.kotlin:kotlin-stdlib", "2.1.0",
        "Copyright JetBrains s.r.o. dan kontributor Kotlin Programming Language", APACHE,
        "https://github.com/JetBrains/kotlin"
    ),
    Library(
        "kotlinx.coroutines", "org.jetbrains.kotlinx:kotlinx-coroutines-android", "1.9.0",
        "Copyright JetBrains s.r.o. dan kontributor Kotlin Programming Language", APACHE,
        "https://github.com/Kotlin/kotlinx.coroutines"
    ),
    Library(
        "AndroidX Core KTX", "androidx.core:core-ktx", "1.15.0",
        "Copyright The Android Open Source Project", APACHE,
        "https://developer.android.com/jetpack/androidx/releases/core"
    ),
    Library(
        "AndroidX Activity Compose", "androidx.activity:activity-compose", "1.9.3",
        "Copyright The Android Open Source Project", APACHE,
        "https://developer.android.com/jetpack/androidx/releases/activity"
    ),
    Library(
        "AndroidX Lifecycle (runtime, ViewModel Compose)", "androidx.lifecycle:lifecycle-*", "2.8.7",
        "Copyright The Android Open Source Project", APACHE,
        "https://developer.android.com/jetpack/androidx/releases/lifecycle"
    ),
    Library(
        "Jetpack Compose UI", "androidx.compose.ui:ui (BOM 2024.12.01)", "1.7.6",
        "Copyright The Android Open Source Project", APACHE,
        "https://developer.android.com/jetpack/androidx/releases/compose-ui"
    ),
    Library(
        "Compose Material 3", "androidx.compose.material3:material3 (BOM 2024.12.01)", "1.3.1",
        "Copyright The Android Open Source Project", APACHE,
        "https://developer.android.com/jetpack/androidx/releases/compose-material3"
    ),
)

/** Algoritma yang diimplementasikan sendiri di aplikasi ini, beserta sumber/rujukannya. */
private data class Reference(val topic: String, val source: String)

private val REFERENCES = listOf(
    Reference(
        "Pencocokan pola segitiga untuk registrasi bintang",
        "Valdes, F. G., Campusano, L. E., Velasquez, J. D., & Stetson, P. B. (1995). " +
                "FOCAS Automatic Catalog Matching Algorithms. PASP, 107, 1119."
    ),
    Reference(
        "Rata-rata & simpangan baku bertahap (stacking hemat memori)",
        "Welford, B. P. (1962). Note on a Method for Calculating Corrected Sums of Squares and Products. " +
                "Technometrics, 4(3), 419–420."
    ),
    Reference(
        "Thin-plate spline (background extraction mode RBF)",
        "Bookstein, F. L. (1989). Principal Warps: Thin-Plate Splines and the Decomposition of Deformations. " +
                "IEEE TPAMI, 11(6), 567–585."
    ),
    Reference(
        "Phase correlation (alignment global video Bulan/planet)",
        "Kuglin, C. D., & Hines, D. C. (1975). The Phase Correlation Image Alignment Method. " +
                "Proc. IEEE Int. Conf. on Cybernetics and Society, 163–165."
    ),
    Reference(
        "Lucas–Kanade (alignment multi-titik lucky imaging)",
        "Lucas, B. D., & Kanade, T. (1981). An Iterative Image Registration Technique with an Application " +
                "to Stereo Vision. Proc. IJCAI, 674–679."
    ),
    Reference(
        "Wavelet à trous (penajaman ala Registax)",
        "Holschneider, M., Kronland-Martinet, R., Morlet, J., & Tchamitchian, Ph. (1989). A Real-Time Algorithm " +
                "for Signal Analysis with the Help of the Wavelet Transform; Starck, J.-L., & Murtagh, F. (2006). " +
                "Astronomical Image and Data Analysis, Springer."
    ),
    Reference(
        "Pemisahan langit dan latar depan berdasarkan rata-rata lokal dua kelas",
        "Li, C., Kao, C., Gore, J., & Ding, Z. (2007). Implicit Active Contours Driven by Local Binary " +
                "Fitting Energy. IEEE CVPR."
    ),
    Reference(
        "Dekode Lossless JPEG pada DNG",
        "ITU-T Recommendation T.81 (1992) | ISO/IEC 10918-1: Digital Compression and Coding of " +
                "Continuous-Tone Still Images, proses lossless (SOF3)."
    ),
    Reference(
        "Format DNG (CFA, black/white level, tile)",
        "Adobe Systems. Digital Negative (DNG) Specification."
    ),
    Reference(
        "Format TIFF 16-bit",
        "Adobe Systems. TIFF Revision 6.0 Specification (1992)."
    ),
    Reference(
        "Konversi sRGB ke linear",
        "IEC 61966-2-1:1999. Multimedia systems and equipment — Colour measurement and management — Default RGB colour space — sRGB."
    ),
)

/** Perangkat lunak yang menginspirasi alur kerja/fitur; tidak ada kode mereka yang disalin atau dikemas. */
private val INSPIRATIONS = listOf(
    "Siril (siril.org) — alur stacking, background extraction polinomial/RBF dengan sampel yang bisa diedit.",
    "DeepSkyStacker (deepskystacker.free.fr) — registrasi dengan model distorsi polinomial.",
    "PixInsight (Pleiades Astrophoto) — fungsi midtones transfer (auto-stretch STF) dan SCNR average neutral.",
    "Sequator — gagasan memisahkan langit dan latar depan (foreground blending) dengan masker.",
    "AutoStakkert! dan Registax — alur lucky imaging (pilih frame terbaik, titik alignment) dan penajaman wavelet.",
    "StarStaX — gagasan star trail bertahap dengan jejak memudar.",
    "LibRaw (libraw.org) — dipakai hanya saat pengujian untuk memverifikasi decoder DNG; tidak dikemas di aplikasi."
)

@Composable
fun AboutScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val ctx = LocalContext.current
    val uri = LocalUriHandler.current
    var licenseText by remember { mutableStateOf<String?>(null) }
    val version = remember {
        try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "-"
        } catch (_: Exception) {
            "-"
        }
    }

    if (licenseText != null) {
        BackHandler { licenseText = null }
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { licenseText = null }) { Text("‹ Kembali") }
                Text(APACHE, style = MaterialTheme.typography.titleMedium)
            }
            Text(
                licenseText ?: "",
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp
            )
        }
        return
    }

    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TextButton(onClick = onBack) { Text("‹ Kembali") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.logo_app), "Logo AstroStacker", Modifier.size(56.dp))
            Spacer(Modifier.width(12.dp))
            Column {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
                Text("Versi $version", style = MaterialTheme.typography.bodySmall)
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Dikembangkan oleh", style = MaterialTheme.typography.labelMedium, color = Color.Gray)
                Text("Tim Pengembang AstroStacker", style = MaterialTheme.typography.titleSmall)
                Text("Observatorium Astronomi Itera Lampung", style = MaterialTheme.typography.bodyMedium)
                Text("Institut Teknologi Sumatera", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.size(6.dp))
                Text("Dibuat dengan bantuan Claude Opus 5.5 dan Claude Opus 5.6 (Anthropic)", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
        }

        Text("Lisensi sumber terbuka", style = MaterialTheme.typography.titleMedium)
        Text(
            "Aplikasi ini memakai pustaka sumber terbuka berikut. Terima kasih kepada para pengembang dan kontributornya.",
            style = MaterialTheme.typography.bodySmall
        )
        for (lib in LIBRARIES) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(lib.name, style = MaterialTheme.typography.titleSmall)
                    Text("${lib.artifact} · ${lib.version}", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    Text(lib.copyright, style = MaterialTheme.typography.bodySmall)
                    Row {
                        TextButton(onClick = {
                            licenseText = try {
                                ctx.assets.open("licenses/apache-2.0.txt").bufferedReader().use { it.readText() }
                            } catch (e: Exception) {
                                "Teks lisensi tidak ditemukan: ${e.message}\n\nhttps://www.apache.org/licenses/LICENSE-2.0"
                            }
                        }) { Text(lib.license) }
                        TextButton(onClick = { uri.openUri(lib.url) }) { Text("Situs proyek") }
                    }
                }
            }
        }

        Text("Referensi algoritma", style = MaterialTheme.typography.titleMedium)
        Text(
            "Algoritma berikut ditulis sendiri untuk aplikasi ini berdasarkan publikasi dan spesifikasi terbuka:",
            style = MaterialTheme.typography.bodySmall
        )
        for (ref in REFERENCES) {
            Column {
                Text(ref.topic, style = MaterialTheme.typography.bodyMedium)
                Text(ref.source, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
        }

        Text("Penghargaan", style = MaterialTheme.typography.titleMedium)
        Text(
            "Fitur aplikasi ini terinspirasi dari perangkat lunak astrofotografi berikut. " +
                    "Tidak ada kode sumber mereka yang disalin atau disertakan.",
            style = MaterialTheme.typography.bodySmall
        )
        for (s in INSPIRATIONS) Text("• $s", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.size(24.dp))
    }
}
