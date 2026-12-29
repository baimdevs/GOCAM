# GOCAM (`com.gocam.id`)

Aplikasi kamera Android ringan berbasis **Kotlin + Camera2 + C++ NDK** (tanpa ketergantungan OpenCV sehingga ukuran APK kecil dan pemrosesan cepat).

## Fitur Utama
- **1:1 Natural**: Mematikan penajaman/denoise agresif bawaan ISP dan memakai matriks konversi BT.709 netral agar warna & kontras mendekati dunia nyata tanpa over-saturasi.
- **Mengurangi Noise (Denoise)**: Filter bilateral 3x3 *edge-preserving* pada kanal Y (luminance) + perataan kroma 3x3 pada U/V langsung di C++.
- **Menjernihkan (Jernih / Clarity)**: *Unsharp mask* halus dengan ambang *coring* sehingga detail tepi tajam tanpa memperbesar noise di area polos.
- **Stabilizer**: Mengaktifkan OIS/EIS bawaan perangkat ditambah kompensasi *gyroscope* (EMA low-pass) dan crop aman 4% di C++.

## Cara Build APK
1. Ekstrak file zip ini lalu buka folder `GOCAM` di **Android Studio**.
2. Pastikan komponen **NDK** dan **CMake 3.22.1** terpasang lewat *SDK Manager -> SDK Tools*.
3. Klik **Sync Project with Gradle Files**.
4. Build & jalankan ke HP Android (`minSdk 24`, `targetSdk 35`).

## Pengembangan Selanjutnya (Opsional)
- Mengganti `ProcessYuvToRgba` ke multi-frame burst stacking (RAW/DNG) untuk hasil low-light lebih bersih.
- Menambahkan SIMD NEON eksplisit pada loop bilateral/clarity jika ingin akselerasi tambahan di `arm64-v8a`.
- Menambahkan perekaman video (MediaCodec/MediaMuxer) dengan stabilisasi frame berbasis *quaternion* gyro.
