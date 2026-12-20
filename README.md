# WAiNK_irl

A native Android app (Kotlin, Jetpack Compose, CameraX, MediaPipe, Room) that identifies motorized vehicles in real time or from photos — **cars, motorcycles, trucks, aircraft, watercraft, and specialty motorized vehicles** — along with their build year, estimated market value, and performance specs in a high-contrast tactical HUD overlay.

## Features

- **Live HUD & Photo Scanner Modes**
  - **Live HUD** *(default)*: Runs on-device vehicle detection (`MediaPipe EfficientDet-Lite0`) over CameraX `ImageAnalysis` (`1080p` in Accurate profile, `720p` in Fast profile) with multi-object spatial tracking, an on-demand `MobileNetV3-Small` visual identity gate to prevent cross-vehicle overwrites while panning, a WYSIWYG reticle box, and a floating single-year make/model banner.
  - **Progressive 2-Pass Multi-Angle Recognition**: Fires Pass 1 immediately on the first sharp, centered crop for fast lock-on, then automatically sends 2–3 angle-diverse WebP crops in a single vision request if you keep panning around the vehicle, refining the HUD banner and logged Garage entry in-place.
  - **Smart Lock & Shutter Controls**: Optical-zoom-aware best-frame scoring saves the sharpest frame to the Garage; tap empty space to focus/meter or tap another tracked vehicle to switch lock immediately; cancel lock-on anytime with the `X` button; supports hardware two-stage camera shutter/focus keys.
  - **Photo Mode & Gallery Import**: Switchable to pure manual photo mode in Settings, with gallery photo import and full sensor-driven orientation handling even when system Auto-Rotate is off.
- **Multi-Lens Camera Control & Instant Pinch-to-Zoom**
  - Discovers exposed rear lenses (ultra-wide, wide, telephoto) with quick lens pills, persisted flash mode, and continuous pinch-to-zoom auto lens switching.
  - Frame-synchronized OpenGL ES 2.0 virtual zoom preview (`VirtualZoomPreview`) delivers instant pinch responsiveness without rapid zoom-in/out rebounds, paired with a sliding zoom indicator above the fixed lens pills that appears only between standard stops.
- **Full-Quality Photos, EXIF, Opt-In Location & Gallery Export**
  - **Lossless Storage & Camera-Grade EXIF**: Photo captures and JPEG gallery imports are stored untouched at full sensor resolution with OEM EXIF intact; Live HUD frames save at full native resolution (JPEG Q95) with per-frame Camera2 optical EXIF (focal length, 35 mm equiv., aperture, shutter speed, ISO, digital zoom, timestamp + timezone offset).
  - **File & EXIF Info Sheet**: Top-right `i` button on every result, Garage, and Bin photo shows file size, resolution/MP, camera optics, and EXIF metadata separately from vehicle recognition data.
  - **Opt-In Save Location & Map Links**: Disabled by default; enabling **Save location** in Settings embeds GPS coordinates and altitude via Android's standard `LocationManager` (no Play Services required). Geotagged photos dynamically display a top-right Map button and a **Show on map** link in the EXIF sheet.
  - **Export to Gallery**: Save individual photos from the EXIF sheet or batch-export the entire Garage losslessly (full resolution + EXIF/GPS) to `Pictures/WAiNK_irl` via `MediaStore`, automatically skipping already-exported photos.
- **Multi-Provider Vision Engine + Offline Demo Mode**
  - **Google Gemini** (`gemini-3.5-flash-lite` default), **OpenAI** (`gpt-4.1-mini` / `gpt-4.1` / `gpt-4o`), **OpenRouter** (Claude, Grok, GPT, Qwen-VL, Llama Vision, Gemini, and more via one key), **Groq** (ultra-low-latency Llama 4 Scout/Maverick), and **Custom OpenAI-Compatible Endpoints** (Ollama, LM Studio, vLLM, Fireworks, xAI — no API key required for local servers).
  - Independent persisted API keys, live `/models` discovery with automatic vision filtering & ranking (top 4 shown with expand toggle), custom model ID entry, and structured JSON schema fallbacks.
  - **Inference Profiles**: **Accurate** (`1080p` live stream, up to `2048px` WebP crop, default vision resolution & reasoning) and **Fast** (`720p` live stream, up to `1024px` WebP crop, `MEDIA_RESOLUTION_MEDIUM`, minimal reasoning).
  - **Built-in Offline Demo Mode**: Works out of the box with no API key for testing the HUD, Garage, and regional pricing.
- **Global Market Region & Currency (ISO 3166-1 & ISO 4217)**
  - Searchable, A–Z list of all countries/regions (plus European Union & Global Average) and currencies.
  - **Coupled mode** *(default)* automatically matches currency to market region; **Independent mode** appraises in one market while displaying values in any other currency.
  - Switching currency in Settings optionally batch-converts existing Garage sightings via live FX rates; any scan or Garage entry can also be re-appraised on the spot with current settings.
- **Garage Log & 30-Day Bin**
  - Persists sightings locally with Room (`CARS`, `BIKES`, `TRUCKS`, `AIRCRAFT`, `BOATS`, `OTHER` filters + search + estimated fleet value).
  - Full-screen swipeable photo pager with swipe-down HUD card collapse, orientation-aware framing, market/currency switcher, guarded re-appraisal, and bulk Gallery export.
  - Soft-delete moves sightings to a **30-day Bin** (with dismissible confirmation dialog, full-screen preview, restore, permanent delete, total size to be deleted, and automatic 30-day expiry purge).

## Setup & Building

1. **Requirements**: Android Studio (JDK 17, Android SDK 35) and an Android device (API 26+).
2. *(Optional)* Pre-configure a default Gemini API key in `local.properties` (gitignored):
   ```properties
   sdk.dir=/path/to/Android/sdk
   GEMINI_API_KEY=your_gemini_api_key_here
   ```
   Or launch directly in **Demo Mode** and configure any supported provider in **Settings**.
3. Build and run unit tests using **OpenJDK 17**:
   ```bash
   ./gradlew assembleDebug testDebugUnitTest --no-daemon
   ```

## Architecture

```text
CameraX (VirtualZoomPreview + ImageAnalysis + ImageCapture) + LocationSnapshotProvider
   ├─► Live Mode: LocalVehicleDetector (EfficientDet-Lite0) + LocalVehicleEmbedder (MobileNetV3)
   │     └─► LiveVehicleTracker + FrameQualityScorer
   │           └─► ImagePreprocessor (upright WebP crops + full-res Q95 EXIF JPEG)
   └─► Photo / Gallery Mode: ImagePreprocessor (lossless JPEG + EXIF / local vehicle crop)
         └─► VehicleRecognitionCoordinator
               ├─► GeminiVehicleRecognitionEngine (Gemini REST + structured JSON)
               ├─► OpenAiCompatibleRecognitionEngine (OpenAI / OpenRouter / Groq / Custom)
               └─► DemoVehicleRecognitionEngine (offline simulator)
                     └─► LiveReticleOverlay / VehicleHudCard / PhotoFileInfoBottomSheet
                           └─► SightingRepository (Room DB) + SettingsRepository + GalleryExporter
```

## License

`WAiNK_irl` is licensed under the **[PolyForm Noncommercial License 1.0.0](LICENSE)** — free for personal, hobby, and other noncommercial use and redistribution. Commercial use (including paid apps, subscriptions, or managed API services) requires a separate license from the author.

Required Notice: Copyright Moritz Mucha (https://github.com/moritzmucha/waink_irl)
