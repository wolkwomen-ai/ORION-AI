# ARION independent phone AI — verified code status

- Target device: Samsung Galaxy A17, Android 16, ARM64, 6 GB RAM.
- Android package: `uz.arion.ai`. The existing stable ARION 4.0.2 installation must remain untouched during development.
- Development branch: `arion-independent-5.0`.
- Inference implementation: first-party Kotlin BPE-token Elman RNN in `ArionBpeNeuralCore.kt`.
- Tokenizer: deterministic byte-level BPE in `ArionBpeTokenizer.kt`; base 256 UTF-8 byte IDs plus learned merges.
- Model checkpoint: app-private `filesDir/arion_neural/arion-phone-bpe.arn`.
- Tokenizer file: app-private `filesDir/arion_neural/arion-tokenizer.bpe`. The model checkpoint stores a SHA-256 binding to this exact tokenizer file.
- Training corpus: app-private storage, bounded to 2 MB; the UI reads up to 64 KB, creates a small 384-token vocabulary from at most 4,000 characters on first training, and trains on at most 12,000 characters. The RNN caps a training sequence at 1,200 BPE tokens, with one or two epochs. TXT import uses Android's document picker and enforces the same 2 MB corpus limit.
- Local retrieval: `ArionTrainingCorpus.searchRelevant()` ranks saved text passages by query-term overlap. The chat prompt includes up to three matching passages (maximum 1,600 characters) plus saved user notes. This is keyword retrieval, not semantic embeddings; it can miss paraphrases and cannot make the small RNN reliably reason.
- Neural network size: Elman RNN, 24 hidden units. This is a very small on-device text-continuation experiment, not a general-purpose conversational model.
- Chat route: uses the local BPE model only; there is intentionally no cloud-AI fallback. Saved relevant passages are supplied as prompt context when keyword matching finds them.
- Local server: embedded HTTP server binds only to `127.0.0.1:18765`. Routes: `GET /health`, `GET /model/status`, and `POST /generate` with JSON body `{"prompt":"...","max_tokens":120}`. The generation route returns 503 until the model is trained.
- Server lifecycle: `ArionLocalServerService` runs as a foreground Android service and is started by the app. Android can still stop the process under force-stop, battery restrictions, or severe resource pressure.
- External AI inference dependencies (Groq, OpenRouter, hosted model APIs, Edge TTS and llama.cpp JNI) are not used by this local inference path.

## Build and device verification

- GitHub Actions has successfully compiled the BPE model-core stability fixes, local server generation endpoint, TXT import, and offline capability-label corrections.
- The newest local-corpus retrieval and prompt-integration commits are still awaiting CI results; do not treat them as build-verified until both workflows pass.
- No claim is made that the current branch APK has been installed or runtime-tested on the physical Galaxy A17.
- Actual inference quality, training convergence, latency, RAM use, thermal behavior, battery use, and Android background survival still require device measurements.
- Android speech recognition and text-to-speech depend on locally installed Android language services; Uzbek offline support is not guaranteed.
- A release APK that upgrades the installed 4.0.2 requires the original signing key and a higher version code. Keep the stable app installed until package, signature, and upgrade compatibility are verified.

## Important capability limit

This phone cannot train a ChatGPT-scale model from scratch. The current 24-unit RNN is only a first-party learning/inference foundation and will not reliably answer arbitrary questions. A much stronger fully local assistant requires a substantially different model architecture, carefully prepared training data, a compatible optimized inference runtime, and realistic storage/RAM/thermal profiling. Do not describe ARION as production-ready, fully autonomous, or capable of earning money by itself until those capabilities and real external actions are implemented and verified.
