# ARION PHONE — first-party local prototype

This branch now uses an in-house, minimal byte-level RNN implemented in Kotlin.

## Build and test
- Open this project with Android Studio, or use the repository GitHub Actions workflow.
- The app starts a loopback-only server on 127.0.0.1:18765.
- Open the app menu and choose "ARION telefon modeli".
- Choose "O‘z modelimizni o‘qitish" and paste at least 300 bytes of Uzbek text you have the right to use.
- Training is capped at 8 KB and three passes to limit CPU and battery use on a 6 GB phone.
- The model is saved privately as `files/arion_neural/arion-phone.arn`.
- Chat uses this local model only. It does not silently call a cloud AI provider.

## Important limits
This is a small byte-level Elman RNN text-continuation experiment, not a capable general-purpose assistant. It may produce poor or nonsensical answers. It is a foundation for our own training and runtime work, not a finished AI.
The server currently stops when the Activity is destroyed; background service lifecycle is a later task.
Offline speech uses an installed Android Uzbek voice only if the voice is available without a network connection. No Edge/Bing TTS request is made.

Android OS, Android SDK and the AndroidX compatibility library remain platform/build dependencies. "No external AI service" does not mean the app can operate independently of Android itself.
