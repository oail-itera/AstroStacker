<p align="center">
  <img src="docs/logo.png" width="144" alt="AstroStacker logo">
</p>

<h1 align="center">AstroStacker</h1>

<p align="center">
  Stacking, star trail, dan pengolahan astrofoto langsung di ponsel Android — dari JPG, HEIF, maupun DNG.<br>
  <i>Astrophotography stacking, star trails and editing on your Android phone — from JPG, HEIF or DNG.</i>
</p>

<p align="center">
  <a href="../../releases/latest"><b>⬇ Unduh APK terbaru</b></a>
</p>

---

## Fitur

### Stacking
| Fitur | Keterangan |
|---|---|
| **Input** | JPG, HEIF/HEIC, dan DNG dari ponsel mana pun. DNG mentah (tanpa kompresi atau Lossless JPEG seperti GCam/Lightroom) dibaca linear lalu di-debayer superpixel 2×2 |
| **Kalibrasi** | Master dark, flat, dan bias (sigma-clipped) |
| **Alignment bintang** | Pencocokan pola segitiga (geser + rotasi medan), lalu **model distorsi polinomial kubik** dari ratusan bintang — bintang di tepi lensa sudut lebar ponsel tetap bulat |
| **Area acuan** | Pencarian bintang dibatasi ke tengah frame (30–100%) agar cap waktu dan latar depan diabaikan |
| **Sigma clipping** | κ 1,5–4,0 untuk membuang jejak satelit, pesawat, dan hot pixel |
| **Foreground blending** | Stack latar depan tanpa alignment dibuat bersamaan, lalu digabung dengan masker otomatis + kuas + garis horizon |
| **Star trail** | Mode lighten tanpa registrasi, opsi efek komet |
| **Keluaran** | TIFF RGB 16-bit **linear** (untuk Siril/PixInsight/Photoshop) dan JPEG ter-stretch |

### Editor
| Fitur | Keterangan |
|---|---|
| **Crop** | Rasio bebas/asli/1:1/4:3/3:2/16:9 (dan tegak), **buang tepi kosong** sisa alignment otomatis |
| **Background extraction** | Polinomial derajat 1–4 atau **RBF** (thin-plate spline) seperti Siril; sampel bisa diketuk untuk dipakai/ditolak |
| **Warna** | Netralisasi latar, kalibrasi warna berbasis bintang, white balance manual, SCNR (hapus green noise), saturasi |
| **Stretch** | Auto-stretch (STF) dan manual: titik hitam, midtone, titik putih |
| **Simpan** | JPEG atau TIFF 16-bit dalam resolusi penuh |

Semua proses berjalan di ponsel, tanpa internet dan tanpa izin penyimpanan (file dipilih lewat pemilih file Android).
Memori tidak bergantung pada jumlah frame; foto 12 MP butuh ±340 MB tanpa kalibrasi.

## Cara pakai singkat

1. **Light**: pilih foto langit, disarankan **≥10 frame** (sigma clipping efektif mulai ±8–10 frame).
2. Opsional: **Dark** (lensa ditutup, ISO & eksposur sama), **Flat**, **Bias**.
3. Pilih mode **Stacking** atau **Star trail**, lalu tekan tombol mulai. Layar dibiarkan menyala selama proses.
4. Bila *Pisahkan latar depan* aktif, tekan **Blend latar depan** untuk mengatur masker langit/tanah.
5. Buka **Editor**: crop → background extraction → warna → stretch → simpan.

Tips:
- Matikan watermark/cap waktu di aplikasi kamera.
- Untuk lensa sudut lebar ponsel di tripod tanpa tracking, eksposur per frame sebaiknya < 15–20 detik.
- Hasil terbaik dari DNG; kalibrasi dark/flat pada JPG/HEIF hanya perkiraan karena gambar sudah diproses kamera.
- Semua frame (light & kalibrasi) harus berukuran dan berorientasi sama.

## Persyaratan

- Android 9.0 (API 28) atau lebih baru.
- Disarankan RAM ≥ 6 GB untuk foto 12 MP resolusi penuh; bila memori kurang, aplikasi otomatis memakai setengah resolusi.

## Build dari kode sumber

1. Android Studio → **Open** → pilih folder proyek ini, tunggu Gradle sync.
2. **Run** ke ponsel, atau `./gradlew assembleDebug`.

APK rilis dibuat otomatis oleh GitHub Actions saat sebuah *release* dipublikasikan (lihat [RELEASING.md](RELEASING.md)).

### Struktur kode
```
app/src/main/java/id/ac/itera/astrostack/
  engine/
    FrameLoader.kt     dekode JPG/HEIF/DNG → kanal float linear
    DngReader.kt       parser DNG/TIFF (CFA, black/white level, strip/tile)
    LosslessJpeg.kt    decoder Lossless JPEG (SOF3) untuk DNG terkompresi
    StarDetector.kt    deteksi bintang + statistik robust (median/MAD)
    Aligner.kt         pencocokan segitiga, transformasi similarity, warp
    Distortion.kt      model distorsi polinomial (kubik) dari ratusan bintang
    Stacker.kt         kappa-sigma clipping dua tahap (hemat memori)
    StackEngine.kt     alur stacking / star trail / stack latar depan per kanal
    EditCore.kt        pipeline editor, auto warna & stretch, background extraction
    Blend.kt           masker otomatis, kuas, horizon, feather, blend
    Crop.kt            crop & pangkas tepi kosong
    TiffIO.kt          baca/tulis TIFF 16-bit
  MainActivity.kt, *Screen.kt, *ViewModel.kt   UI Jetpack Compose
```

## Kredit

Dikembangkan oleh **Tim Pengembang AstroStacker** di Observatorium Astronomi Itera Lampung,
Institut Teknologi Sumatera. Dibuat dengan bantuan Claude Opus 5.5.

Fitur terinspirasi dari Siril, DeepSkyStacker, PixInsight, dan Sequator; tidak ada kode sumber mereka yang disertakan.
Rincian pustaka pihak ketiga dan referensi algoritma ada di [NOTICE](NOTICE) dan di menu **Tentang** aplikasi.

## Lisensi

Apache License 2.0 — lihat [LICENSE](LICENSE).
