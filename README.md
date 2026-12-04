# Kokoros Android (Kokoro TTS) - sherpa-onnx build

Aplikasi Android untuk TTS **Kokoro** (offline, native via ONNX Runtime) dengan UI Kotlin.  
Project ini dibuat untuk **dibuild lewat GitHub Actions**.

## Fitur

- Input teks panjang
- Pilih speaker Kokoro v1.0 (nama asli, mis. `af_heart`, `af_bella`, `af_sarah`)
- Speed, language hint (`en-us`)
- **Model setup 2 cara:**
  - **Download saat pertama buka** (unduh paket `csukuangfj/kokoro-multi-lang-v1_0` fp32 + `espeak-ng-data`)
  - **Pakai folder model yang sudah ada** di HP (pilih folder via Storage Access Framework)
- Hasil audio WAV disimpan ke **`Download/Kokoros/`** dan diputar langsung

## Catatan kualitas

- Default download memakai **`model.onnx` fp32** (lebih besar, biasanya lebih natural) dibanding int8.
- Jika kamu import folder model yang berisi `model.int8.onnx`, app juga bisa memakainya (lebih cepat/ringan, kualitas bisa sedikit turun).

## Catatan format model

App ini memakai **sherpa-onnx Kokoro** (format: `model.onnx`/`model.int8.onnx`, `voices.bin`, `tokens.txt`, lexicon, fst, `espeak-ng-data`).  
Ini **berbeda** dari format `kokoro-onnx` (`kokoro-v1.0.onnx` + `voices-v1.0.bin`).

- Gunakan **Download** untuk paket yang kompatibel, atau
- **Pilih Folder Model** untuk folder sherpa-kokoro lengkap.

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
  app/src/main/java/com/k2fsa/sherpa/onnx/Tts.kt
  app/src/main/java/com/kokoros/app/MainActivity.kt
```
