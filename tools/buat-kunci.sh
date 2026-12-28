#!/usr/bin/env bash
# Membuat kunci tanda tangan rilis AstroStacker. Cukup dijalankan SEKALI seumur aplikasi.
set -euo pipefail
cd "$(dirname "$0")/.."
D=kunci-rilis
if [ -e "$D/astrostacker-release.jks" ]; then
  echo "Kunci sudah ada di folder $D, tidak dibuat ulang."
  exit 1
fi
command -v keytool >/dev/null || { echo "keytool tidak ditemukan. Pasang dulu: sudo apt-get update && sudo apt-get install -y default-jre-headless"; exit 1; }
mkdir -p "$D"
chmod 700 "$D"
echo '*' > "$D/.gitignore"          # isi folder ini tidak pernah ikut terunggah
SANDI=$(head -c 32 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | cut -c1-24)
keytool -genkeypair -keystore "$D/astrostacker-release.jks" -storetype PKCS12 \
  -alias astrostacker -keyalg RSA -keysize 3072 -validity 18250 \
  -storepass "$SANDI" -keypass "$SANDI" \
  -dname "CN=Tim Pengembang AstroStacker, OU=Observatorium Astronomi Itera Lampung, O=Institut Teknologi Sumatera, C=ID" 2>/dev/null
base64 -w0 "$D/astrostacker-release.jks" > "$D/1-SIGNING_KEYSTORE_BASE64.txt"
printf '%s' "$SANDI" > "$D/2-SIGNING_STORE_PASSWORD.txt"
printf '%s' astrostacker > "$D/3-SIGNING_KEY_ALIAS.txt"
printf '%s' "$SANDI" > "$D/4-SIGNING_KEY_PASSWORD.txt"
echo "Selesai. Buka folder $D: tiap file .txt adalah isi satu Secret, nama file = nama Secret."
echo "Unduh astrostacker-release.jks dan file sandinya, simpan di tempat aman. JANGAN dibagikan."
