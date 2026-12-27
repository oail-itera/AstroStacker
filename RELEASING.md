# Cara mengunggah dan merilis AstroStacker di GitHub

## Cara utama: lewat GitHub Codespaces (dipakai untuk setiap update)

Tidak perlu memasang Git di laptop; folder tersembunyi `.github` dan `.gitignore` ikut terunggah.

1. Buka repo di GitHub → **Code → tab Codespaces → Create codespace on main**
   (atau buka Codespace yang sudah ada di <https://github.com/codespaces>).
2. Seret file **AstroStacker.zip** (tidak perlu diekstrak) ke panel **Explorer** di kiri.
3. Buka **Terminal** (menu ☰ → Terminal → New Terminal), lalu jalankan
   (ganti pesan commit sesuai versinya):

   ```bash
   unzip -o AstroStacker.zip
   cp -r AstroStacker/. .
   rm -rf AstroStacker AstroStacker.zip
   git add -A
   git update-index --chmod=+x gradlew
   git commit -m "AstroStacker 1.5.2"
   git push
   ```

4. Buka tab **Actions**: workflow **Build** berjalan (± 4–6 menit). Centang hijau = berhasil.
   Jika silang merah, buka run-nya dan salin pesan error-nya.
5. Buat rilis seperti langkah **4. Buat rilis** di bawah (tag baru, mis. `v1.5.2`).
6. Hentikan/hapus Codespace di <https://github.com/codespaces> agar kuota gratis tidak terpakai.

> File yang dihapus dari proyek tidak ikut terhapus oleh `cp`. Jika sebuah rilis menghapus file,
> catatan rilis dari pengembang akan menyebut perintah `git rm` yang perlu dijalankan.

---

# Cara lama: unggah lewat browser (rilis pertama)

Semua langkah bisa dilakukan lewat browser, tanpa perlu memasang Git.
APK dibuat otomatis oleh GitHub Actions, jadi tidak perlu build di komputer sendiri.

## 1. Buat repository

1. Masuk ke <https://github.com>, klik **+** (kanan atas) → **New repository**.
2. **Repository name**: `AstroStacker`
3. Pilih **Public** (agar orang lain bisa mengunduh rilisnya).
4. **Jangan** centang *Add a README*, *.gitignore*, atau *license* (semuanya sudah ada di folder ini).
5. Klik **Create repository**.

## 2. Unggah kode

1. Di halaman repo yang masih kosong, klik tautan **uploading an existing file**.
2. Buka folder `AstroStacker` di File Explorer, tekan **Ctrl+A** untuk memilih **isinya**
   (`.github`, `app`, `docs`, `gradle`, `README.md`, `NOTICE`, `gradlew`, dst.), lalu seret ke halaman GitHub.
   - Seret **isi** foldernya, **bukan** folder `AstroStacker`-nya. Kalau foldernya yang diseret,
     semua file masuk ke subfolder dan build otomatis tidak akan berjalan.
   - Pastikan folder `.github` ikut. Jika tidak terlihat di Explorer, aktifkan
     **View → Show → Hidden items**.
3. Tunggu sampai semua file selesai terunggah (± 63 file), isi *Commit changes* dengan
   `AstroStacker 1.0.0`, lalu klik **Commit changes**.
4. Buka tab **Actions**. Workflow **Build** akan berjalan (± 4–6 menit).
   Tanda centang hijau berarti kode berhasil dikompilasi. APK uji ada di bagian **Artifacts**
   pada halaman run tersebut.
   - Jika muncul tanda silang merah, buka run-nya, salin pesan error-nya, dan perbaiki dulu
     sebelum merilis.
   - Jika tab Actions meminta konfirmasi, klik **I understand my workflows, go ahead and enable them**.

## 3. (Sangat disarankan, sekali saja) Kunci tanda tangan rilis

Android hanya mau memperbarui aplikasi bila versi baru ditandatangani dengan kunci yang **sama**.
Tanpa langkah ini, setiap rilis memakai kunci acak, sehingga pengguna harus menghapus aplikasi
dulu setiap kali memperbarui.

**a. Buat keystore lewat Android Studio** (tanpa perintah):

1. Buka proyek `AstroStacker` di Android Studio.
2. Menu **Build → Generate Signed App Bundle / APK… → APK → Next**.
3. Di bagian *Key store path* klik **Create new…**, lalu isi:
   - *Key store path*: mis. `D:\kunci\astrostacker-release.jks` (**simpan di luar folder proyek**)
   - *Password* keystore, *Alias*: `astrostacker`, *Password* kunci, *Validity*: 25+ tahun,
     *First and Last Name*: `Tim Pengembang AstroStacker`, *Organization*: `Observatorium Astronomi Itera Lampung`
4. Klik **OK**, lalu **Cancel** (kita hanya butuh file `.jks`-nya).

> Simpan file `.jks` dan sandinya di tempat aman (mis. Drive institusi). Jika hilang,
> rilis berikutnya tidak bisa memperbarui aplikasi yang sudah terpasang.

**b. Ubah keystore menjadi teks base64** lewat **PowerShell** (tekan Start, ketik `PowerShell`):

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("D:\kunci\astrostacker-release.jks")) | Set-Clipboard
```

Isi base64 sekarang ada di clipboard.

**c. Simpan sebagai Secret di GitHub**: repo → **Settings → Secrets and variables → Actions →
New repository secret**. Buat empat secret:

| Name | Secret |
|---|---|
| `SIGNING_KEYSTORE_BASE64` | tempel (Ctrl+V) hasil langkah b |
| `SIGNING_STORE_PASSWORD` | sandi keystore |
| `SIGNING_KEY_ALIAS` | `astrostacker` |
| `SIGNING_KEY_PASSWORD` | sandi kunci |

## 4. Buat rilis

1. Di halaman repo, klik **Releases** (kolom kanan) → **Draft a new release**
   (atau **Create a new release**).
2. **Choose a tag** → ketik `v1.0.0` → **Create new tag: v1.0.0 on publish**.
3. **Release title**: `AstroStacker v1.0.0`
4. Klik **Generate release notes** atau tulis catatan sendiri, mis.:

   ```
   Rilis pertama AstroStacker.
   - Stacking JPG/HEIF/DNG dengan kalibrasi dark/flat/bias dan sigma clipping
   - Alignment bintang + koreksi distorsi lensa sudut lebar
   - Foreground blending dan mode star trail
   - Editor: crop, background extraction (polinomial/RBF), warna, SCNR, stretch
   Unduh file AstroStacker-v1.0.0.apk di bawah lalu pasang di HP (Android 9.0+).
   ```
5. Klik **Publish release**.
6. Buka tab **Actions**: workflow **Release** berjalan (± 5 menit). Setelah selesai,
   `AstroStacker-v1.0.0.apk` muncul otomatis di bagian **Assets** rilis.

Tautan unduhan yang bisa dibagikan:
`https://github.com/<akun-anda>/AstroStacker/releases/latest`

## 5. Rilis berikutnya

1. Ubah kode, unggah file yang berubah (**Add file → Upload files**, seret dengan struktur
   folder yang sama), lalu **Commit changes**.
2. Buat rilis baru dengan tag lebih tinggi, mis. `v1.5.3` (perbaikan) atau `v1.6.0` (fitur baru).
   Nomor versi di aplikasi otomatis mengikuti tag.

## Alternatif: lewat Git (jika tersedia)

```bash
cd AstroStacker
git init -b main
git add -A
git update-index --chmod=+x gradlew
git commit -m "AstroStacker 1.0.0"
git remote add origin https://github.com/<akun-anda>/AstroStacker.git
git push -u origin main
```

Lalu buat rilis seperti langkah 4.

## Build rilis di komputer sendiri (opsional)

```bash
export SIGNING_KEYSTORE_PATH=/path/ke/astrostacker-release.jks
export SIGNING_STORE_PASSWORD=...
export SIGNING_KEY_ALIAS=astrostacker
export SIGNING_KEY_PASSWORD=...
export VERSION_NAME=1.0.0
./gradlew assembleRelease
```
