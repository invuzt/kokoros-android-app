# Kokoros Android (Kokoro TTS) - sherpa-onnx build

Aplikasi Android untuk TTS **Kokoro** (offline, native via ONNX Runtime) dengan UI Kotlin.  
Project ini dibuat untuk **dibuild lewat GitHub Actions**.

## Fitur

- Input teks panjang
- Pilih speaker, speed, bahasa/lang hint
- **Model setup 2 cara:**
  - **Download saat pertama buka** (otomatis unduh file model Kokoro multi-lang dari HuggingFace)
  - **Pakai folder model yang sudah ada** di HP (pilih folder via Storage Access Framework; file disalin ke storage app)
- Hasil audio WAV disimpan ke **`Download/Kokoros/`** dan diputar langsung

## Catatan format model

App ini memakai **sherpa-onnx Kokoro** (format: `model.onnx`, `voices.bin`, `tokens.txt`, lexicon, fst).  
Ini **berbeda** dari format `kokoro-onnx` (`kokoro-v1.0.onnx` + `voices-v1.0.bin`) yang ada di `/Download/kokoro/kokoros` Anda.

- Jika Anda punya **folder model sherpa-kokoro** yang lengkap, gunakan tombol **Pilih Folder Model**.
- Jika tidak, gunakan **Download** (direkomendasikan) - app akan mengambil paket `csukuangfj/kokoro-multi-lang-v1_0` yang kompatibel.

## Build di GitHub Actions

1. Push repo ini ke GitHub.
2. Buka **Actions** > **Build Kokoros Android APK** > **Run workflow**.
3. Download artifact `kokoros-debug-apk`.
4. Install APK di Android **arm64-v8a**.

Workflow akan mengunduh `sherpa-onnx` AAR resmi dan membuild APK debug.

## Struktur

```text
.github/workflows/build-apk.yml
android/
  app/libs/sherpa-onnx.aar          # diunduh saat CI
  app/src/main/java/com/k2fsa/sherpa/onnx/Tts.kt  # Kotlin API sherpa-onnx
  app/src/main/java/com/kokoros/app/MainActivity.kt
```

## Kenapa sherpa-onnx?

Jalur Kokoros Rust asli (ort + espeak-rs) ke Android butuh cross-compile NDK yang rapuh. `sherpa-onnx` sudah menyediakan AAR Android + Kokoro TTS, jadi jauh lebih mungkin berhasil di CI dan stabil di HP. Kualitas/model Kokoro tetap ONNX native.
