# ARION 5.1 — local GGUF model integration

This branch adds an optional llama.cpp CPU inference path to the ARION 5.0 Kotlin application. The existing tiny BPE/RNN and retrieval code remain as fallback; the stable 4.0.2 package is not changed.

## Included
- Android document picker for a user-supplied GGUF model.
- Import into app-private filesDir/models/arion-local.gguf; validates the GGUF magic header and available storage.
- JNI bridge in ArionLlamaEngine.kt.
- C++ llama.cpp runtime wrapper in app/src/main/cpp/arion_llama_jni.cpp.
- Gradle CMake configuration restricted to arm64-v8a.
- Build workflow fetches upstream llama.cpp source before building.
- Chat path prefers the loaded GGUF model and supplies Qwen ChatML-formatted Uzbek instructions, saved notes, and locally retrieved passages.
- 2048-token context, 3 CPU threads, bounded prompt length and 256 generated tokens by default.

## Galaxy A17 setup
1. Build and install the debug APK. Debug uses applicationIdSuffix '.lab502', so it installs beside stable uz.arion.ai rather than replacing it.
2. Open ARION → menu → Katta oflayn GGUF modelini tanlash.
3. Select a compatible GGUF instruction model, for example Qwen2.5-1.5B-Instruct Q4_K_M. The model is not bundled into the APK.
4. Wait for the import and model load confirmation. The model is copied into ARION private storage.
5. Ask a short Uzbek question and confirm the reply header says the GGUF offline model.

## Resource notes
A 1B–1.5B Q4 model is still a large file and may use substantial RAM. Close other apps, keep sufficient free storage, and start with short prompts. Performance, thermal behavior, and actual memory use must be measured on the physical A17. A successful compile does not prove the model will fit or run smoothly.

## Verification status
The source integration is committed, but no successful GitHub Actions build or physical-device test is claimed yet. The exact upstream llama.cpp revision is fetched by the workflow at build time; API or NDK changes can still cause a build failure. Do not replace stable ARION 4.0.2 until the debug build, runtime load, inference, and upgrade/signature path have been verified.
