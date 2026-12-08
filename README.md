# Kyp CM (Collect Media) v0.1.0

APK penangkap media ala IDM. Package `kyp.cm`, minimal Android 10, © 2026 Kunang22.

## Fitur v0.1
- Browser bawaan yang otomatis menangkap video (mp4/webm/mov, HLS m3u8), audio, dan gambar dari halaman yang dibuka.
- Tombol "x video • y gambar" membuka daftar media: filter Semua/Video/Gambar, thumbnail gambar, pilih kualitas HLS, centang lalu unduh banyak sekaligus. Tahan baris untuk menyalin link.
- Download manager: multi-part (1–8 koneksi), jeda/lanjut, batal, ulangi, antrean, notifikasi progres.
- HLS digabung lalu diubah ke MP4 tanpa FFmpeg (MediaMuxer). Juga mendukung HLS AES-128.
- Bubble melayang: salin link video di aplikasi mana pun, ketuk bubble, dan link terbuka di Kyp CM. Tahan bubble untuk menutupnya. Saat mengunduh, bubble menampilkan persen.
- Share link dari aplikasi lain ke Kyp CM.
- Hasil tersimpan di `Download/KypCM/Video`, `Gambar`, `Audio`.

## Belum didukung
- DASH (.mpd)
- Video ber-DRM (Netflix, dll.)
- YouTube
- Siaran live

## Cara build APK

**Opsi A – GitHub (tanpa install apa pun)**
1. Buat repo baru di GitHub, lalu upload semua isi folder ini.
2. Buka tab **Actions** dan tunggu "Build Kyp CM APK" selesai (±5 menit).
3. Unduh artifact **KypCM-apk**, ekstrak, lalu install `app-debug.apk`.

**Opsi B – Android Studio**
Buka folder ini, tunggu proses Gradle sync, lalu pilih *Build → Build APK(s)*.
