# WAiNK_irl

A native Android app (Kotlin, Jetpack Compose, CameraX, MediaPipe, Room) that identifies motorized vehicles in real time or from photos — **cars, motorcycles, trucks, aircraft, watercraft, and specialty motorized vehicles** — along with their build year, estimated market value, and performance specs in a high-contrast tactical HUD overlay.

## Features

- **Live HUD & Photo Scanner Modes**
  - **Live HUD** *(default)*: Runs on-device vehicle detection (`MediaPipe EfficientDet-Lite0`) over CameraX `ImageAnalysis` (`1080p` in Accurate profile, `720p` in Fast profile) with a class-agnostic spatial continuity tracker, velocity-adaptive reticle smoothing, and a floating single-year make/model banner.
  - **Progressive 2-Pass Multi-Angle Recognition**: Fires Pass 1 immediately on the first sharp, centered crop for fast lock-on, then automatically sends 2–3 angle-diverse WebP crops in a single Gemini request if the user keeps panning around the vehicle, refining the HUD banner and logged Garage entry in-place.
  - **Best-Frame Selection**: Scores live candidate frames locally on RMS edge sharpness, camera stability, framing, and detector confidence so the sharpest recent frame is saved to the Garage (and tapping Shutter while locked freezes instantly onto it; if no local detection is active, Shutter falls back to manual `ImageCapture`).
  - **Photo Mode & Gallery Import**: Switchable to pure manual photo mode in Settings, with gallery photo import and full sensor-driven orientation handling even when system Auto-Rotate is off.
- **Multi-Lens Camera Control**
  - Discovers exposed rear lenses (ultra-wide, wide, telephoto) with quick lens chips and continuous pinch-to-zoom auto lens switching, plus persisted flash mode.
- **Multi-Provider Vision Engine + Offline Demo Mode**
  - **Google Gemini** (`gemini-3.5-flash-lite` default), **OpenAI** (`gpt-4.1-mini` / `gpt-4.1` / `gpt-4o`), **OpenRouter** (Claude, Grok, GPT, Qwen-VL, Llama Vision, Gemini, and more via one key), **Groq** (ultra-low-latency Llama 4 Scout/Maverick), and **Custom OpenAI-Compatible Endpoints** (Ollama, LM Studio, vLLM, Fireworks, xAI — no API key required for local servers).
  - Independent persisted API keys, live `/models` discovery with automatic vision filtering & ranking (top 4 shown with expand toggle), custom model ID entry, and structured JSON schema fallbacks.
  - **Inference Profiles**: **Accurate** (`1080p` live stream, up to `2048px` WebP crop, default vision resolution & reasoning) and **Fast** (`720p` live stream, up to `1024px` WebP crop, `MEDIA_RESOLUTION_MEDIUM`, minimal reasoning).
  - **Built-in Offline Demo Mode**: Works out of the box with no API key for testing the HUD, Garage, and regional pricing.
- **Global Market Region & Currency (ISO 3166-1 & ISO 4217)**
  - Searchable, A–Z list of all countries/regions (plus European Union & Global Average) and currencies.
  - **Coupled Mode** *(default)* automatically matches currency to market region; **Independent Mode** appraises in one market while displaying values in any other currency.
  - Switching currency in Settings optionally batch-converts existing Garage sightings via live FX rates; any scan or Garage entry can also be re-appraised on the spot with current settings.
- **Garage Log**
  - Persists sightings locally with Room (`CARS`, `BIKES`, `TRUCKS`, `AIRCRAFT`, `BOATS`, `OTHER` filters + search + estimated fleet value).
  - Full-screen swipeable photo pager with swipe-down HUD card collapse, orientation-aware framing, market/currency switcher, and guarded re-appraisal.

## Setup & Building

1. **Requirements**: Android Studio (JDK 17, Android SDK 35) and an Android device (API 26+).
2. *(Optional)* Pre-configure your Gemini API key in `local.properties` (gitignored):
   ```properties
   sdk.dir=/path/to/Android/sdk
   GEMINI_API_KEY=your_gemini_api_key_here
   ```
   Or launch directly in **Demo Mode** and paste your Gemini API key in **Settings**.
3. Build and run unit tests using **OpenJDK 17**:
   ```bash
   ./gradlew assembleDebug testDebugUnitTest --no-daemon
   ```

## Architecture

```text
CameraX (Preview + ImageAnalysis + ImageCapture)
   ├─► Live Mode: LocalVehicleDetector (EfficientDet-Lite0)
   │     └─► LiveVehicleTracker + FrameQualityScorer
   │           └─► ImagePreprocessor (upright WebP crops + best display JPEG)
   └─► Photo / Gallery Mode: ImagePreprocessor (EXIF upright + local vehicle crop)
         └─► VehicleRecognitionCoordinator
               ├─► GeminiVehicleRecognitionEngine (Gemini REST + structured JSON)
               ├─► OpenAiCompatibleRecognitionEngine (OpenAI / OpenRouter / Groq / Custom)
               └─► DemoVehicleRecognitionEngine (offline simulator)
                     └─► LiveReticleOverlay / VehicleHudCard / TargetReticleOverlay
                           └─► SightingRepository (Room DB) + SettingsRepository (DataStore)
```

## License

`WAiNK_irl` is licensed under the **[PolyForm Noncommercial License 1.0.0](LICENSE)** — free for personal, hobby, and other noncommercial use and redistribution. Commercial use (including paid apps, subscriptions, or managed API services) requires a separate license from the author.

Required Notice: Copyright Moritz Mucha (https://github.com/moritzmucha/waink_irl)
