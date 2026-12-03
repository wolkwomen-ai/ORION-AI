# ARION local AI build notes

- Android package remains `uz.arion.ai`.
- Native target is `arm64-v8a`.
- llama.cpp is pinned to `ff37ac728ed3f09440f090ae189f782d97297a6d`.
- The Android app can import a GGUF file into app-private storage and has a local-only chat route.
- The 70B research target is not a phone runtime target for a 6 GB RAM Galaxy A17.
- Build and device verification are pending; do not distribute this branch as a tested APK until CI and physical-device checks pass.
