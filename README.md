<p align="center">
  <img src="docs/logo.png" width="144" alt="AstroStacker logo">
</p>

<h1 align="center">AstroStacker</h1>

<p align="center">
  Stacking, star trail, lucky imaging Bulan/planet, video timelapse, dan pengolahan astrofoto langsung di ponsel Android — dari foto maupun video.<br>
  <i>Astrophotography stacking, star trails, lunar/planetary lucky imaging and editing on your Android phone — from photos or video.</i>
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
| **Alignment bintang** | Pencocokan pola segitiga (geser + rotasi medan), lalu **model distorsi polinomial kubik** dari ratusan bintang — bintang di tepi lensa sudut lebar ponsel tetap bulat. Skala deteksi dipilih otomatis dan hot pixel sensor dibuang sebelum deteksi, sehingga bintang yang kurang fokus atau frame ber-noise tetap bisa diselaraskan. Model registrasi bisa dipilih: Otomatis (hingga kubik), Kuadrat, atau Geser + putar |
| **Area acuan** | Pencarian bintang dibatasi ke tengah frame (30–100%) agar cap waktu dan latar depan diabaikan |
| **Sigma clipping** | κ 1,5–4,0 untuk membuang jejak satelit, pesawat, dan hot pixel |
| **Bekukan latar depan** | Langit dan darat dipisahkan otomatis (patokan: bintang yang bergerak + kecerahan lokal), pohon/bangunan disembunyikan saat stacking langit sehingga tidak tersapu, lalu digabung kembali dalam keadaan tajam. Masker bisa diperbaiki dengan kuas (zoom dua jari) atau garis horizon |
| **Foto latar depan lain** | Latar depan bisa diganti foto senja/siang/eksposur panjang dari posisi tripod yang sama; posisi disesuaikan otomatis, kecerahan bisa diatur |
| **Star trail** | Mode lighten tanpa registrasi, opsi efek komet |
| **Keluaran** | TIFF RGB 16-bit **linear** (untuk Siril/PixInsight/Photoshop) dan JPEG ter-stretch |

### Video (tab **Video**)
| Fitur | Keterangan |
|---|---|
| **Bulan / Matahari / Planet** | Lucky imaging dari video HP (mis. HP ditempel di eyepiece teleskop manual): ketajaman tiap frame dinilai, 5–100% terbaik dipakai, alignment global (phase correlation) + **multi-titik** (Lucas–Kanade) — Bulan yang hanyut di frame tetap terkejar |
| **Penajaman wavelet** | 5 lapis seperti Registax + peredam noise, pratinjau dengan zoom, preset Bulan |
| **Timelapse → Stacking / Star trail** | Frame video (setiap ke-N, maks 1000) diproses mesin stacking atau star trail yang sama dengan tab Foto |
| **Input** | Video MP4/3GP/MKV yang bisa didekode HP (H.264/HEVC/…), rotasi & ruang warna dibaca dari metadata |

### Timelapse (tab **Timelapse**)
| Fitur | Keterangan |
|---|---|
| **Foto → video** | Kumpulan JPG/HEIF/DNG menjadi MP4 (H.264): 12/24/30/60 fps, 720p/1080p/4K, 16:9 atau rasio asli, tiga tingkat kualitas. Urut otomatis menurut waktu ambil (EXIF), atau nama file bila waktunya tidak lengkap |
| **Komet** | Bintang diselaraskan, lalu komet dilacak dari dua ketukan (foto pertama & terakhir). Kamera bisa diam terhadap bintang atau **mengikuti komet**, dengan perbesaran 1–8× |
| **Star trail** | Jejak terbentuk bertahap; blending tetap (lighten) atau memudar dengan panjang ekor yang bisa diatur |
| **Perataan kecerahan** | Mengurangi kedipan: semua foto diukur dulu, lalu dikoreksi per kanal warna. Lampu lewat, awan, dan senja tidak mengacaukan koreksi; area acuan bisa dipilih dengan kotak |
| **Pengaturan lain** | Durasi tiap foto, transisi halus, tahan gambar terakhir, putar 90° |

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
4. Bila *Bekukan latar depan* aktif, tekan **Blend latar depan** untuk memeriksa masker atau memakai foto latar depan lain.
5. Buka **Editor**: crop → background extraction → warna → stretch → simpan.

**Bulan dari video:** tab **Video** → *Pilih video* → mode *Bulan / Matahari / Planet* → *Mulai lucky imaging*
→ atur *Penajaman wavelet* (mulai dari *Preset Bulan*) → simpan atau *Lanjut ke editor*.
Tips merekam: kunci fokus & eksposur di aplikasi kamera, matikan stabilisasi video dan HDR, rekam 20–60 detik.
⚠ Untuk Matahari selalu gunakan filter surya yang benar.

**Video dari foto:** tab **Timelapse** → *Pilih foto* → pilih mode → atur FPS & resolusi → *Buat video* → *Simpan video MP4*.
Untuk komet, zoom lalu ketuk inti komet di foto pertama dan terakhir. DNG di-stretch otomatis dengan satu pengaturan untuk semua foto.

Tips:
- Matikan watermark/cap waktu di aplikasi kamera.
- Untuk lensa sudut lebar ponsel di tripod tanpa tracking, eksposur per frame sebaiknya < 15–20 detik.
- Hasil terbaik dari DNG; kalibrasi dark/flat pada JPG/HEIF hanya perkiraan karena gambar sudah diproses kamera.
- Semua frame (light & kalibrasi) harus berukuran dan berorientasi sama.

## Persyaratan

- Android 9.0 (API 28) atau lebih baru.
- Disarankan RAM ≥ 6 GB untuk foto 12 MP resolusi penuh; bila memori kurang, aplikasi otomatis memakai setengah resolusi.

## Gagal memasang APK?

- **"Aplikasi tidak terpasang" padahal versi lama sudah ada:** hapus AstroStacker lama, lalu pasang lagi.
  Versi 1.5.2 ke bawah ditandatangani dengan kunci yang berbeda-beda; mulai 1.5.3 pembaruan bisa langsung dipasang.
  Foto dan hasil yang sudah disimpan tidak ikut terhapus.
- **Diblokir Play Protect:** ketuk *Detail lainnya* → *Tetap instal*. APK di luar Play Store sering diperingatkan.
- **Sumber tidak dikenal:** izinkan pemasangan untuk aplikasi yang dipakai membuka APK (Chrome atau pengelola file).
- **"Ada masalah saat mengurai paket":** unduhan tidak lengkap; unduh ulang langsung dari halaman rilis.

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
    SkySegmenter.kt    pemisah langit/latar depan otomatis
    ForegroundPhoto.kt penyelarasan foto latar depan pengganti
    VideoReader.kt     dekode video (MediaCodec) → RGB, ekstraksi frame timelapse
    Lucky.kt           lucky imaging: penilaian frame, phase correlation, titik alignment, stack
    Wavelet.kt         penajaman wavelet à trous
    TimelapseCore.kt   ukuran video, resampling, jejak bintang, lintasan komet
    TimelapseMaker.kt  penyusun frame timelapse / star trail / komet
    Deflicker.kt       perataan kecerahan antar-foto
    PhotoFrames.kt     pemuat foto + waktu EXIF untuk timelapse
    VideoEncoder.kt    penulis MP4 H.264 (MediaCodec + MediaMuxer)
    Crop.kt            crop & pangkas tepi kosong
    TiffIO.kt          baca/tulis TIFF 16-bit
  MainActivity.kt, *Screen.kt, *ViewModel.kt   UI Jetpack Compose
```

## Kredit

Dikembangkan oleh **Tim Pengembang AstroStacker** di Observatorium Astronomi Itera Lampung,
Institut Teknologi Sumatera. Dibuat dengan bantuan Claude Opus 5.5 dan Claude Opus 5.6 (Anthropic).

Fitur terinspirasi dari Siril, DeepSkyStacker, PixInsight, Sequator, AutoStakkert!, Registax, dan StarStaX; tidak ada kode sumber mereka yang disertakan.
Rincian pustaka pihak ketiga dan referensi algoritma ada di [NOTICE](NOTICE) dan di menu **Tentang** aplikasi.

## Lisensi

Apache License 2.0 — lihat [LICENSE](LICENSE).
