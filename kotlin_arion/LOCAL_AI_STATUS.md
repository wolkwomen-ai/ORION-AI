# ARION independent phone AI — current status

- Target: Samsung Galaxy A17, Android 16, ARM64, 6 GB RAM.
- App package: `uz.arion.ai`; existing ARION 4.0.2 release is kept separate.
- First-party model code: `ArionNeuralCore.kt` — UTF-8 byte tokenizer, small Elman RNN, local training, custom `.arn` weights.
- Local model path: app-private `filesDir/arion_neural/arion-phone.arn`.
- Local server: `ArionLocalHttpServer.kt`, binds only to `127.0.0.1:18765`; health and model status endpoints.
- Chat route: uses the first-party local model only; no cloud AI fallback.
- Build: NDK/CMake/llama.cpp inference path removed from the independent branch. Android SDK/Gradle remain required to build the Android app.
- Current training budget: 8 KB text, 24 hidden units, 3 epochs from the UI. This is a tiny text-continuation experiment, not yet a capable conversational assistant.

## Not yet verified
- Latest Android CI build must pass.
- APK must be installed and tested on the physical Galaxy A17.
- Runtime speed, memory, heat, battery, model output quality and crash stability must be measured.
- The local server currently lives only as long as the Activity/app process; a dedicated Android Service is still pending.
- Local SQLite/Room memory consolidation and larger training pipeline are pending.
- A release APK that can update 4.0.2 requires the original signing key and a higher version code.

Do not claim production-ready, fully trained, or ChatGPT-level capability before those tests.
