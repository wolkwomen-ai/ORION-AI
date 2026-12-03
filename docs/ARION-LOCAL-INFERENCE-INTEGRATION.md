# ARION 5.0 — o'z neyron dvigatelimiz

## Maqsad
Ushbu branchda AI inference uchun Groq, OpenRouter, llama.cpp yoki boshqa tayyor AI dvigateliga tayanilmaydi. Birinchi bosqichda kichik, o'zimiz yozgan byte-level Elman RNN ishlatiladi.

## Hozirgi model
Manba: `kotlin_arion/app/src/main/java/uz/arion/ai/ArionNeuralCore.kt`

- Tokenizer: UTF-8 byte-level (256 token).
- Arxitektura: Elman RNN, 24 hidden unit, tanh activation, softmax output.
- Training: truncated BPTT, SGD, gradient clipping.
- O'quv matni: maksimal 8 KB; ilova ichidagi dialogdan beriladi.
- Model fayli: app-private `filesDir/arion_neural/arion-phone.arn`.
- Inference: telefonda CPU; internet va AI API talab qilinmaydi.

Bu kichik prototip matn davom ettirishni o'rganadi. Hozircha murakkab savol-javob, fakt tekshirish, uzoq kontekst va ChatGPT darajasidagi mantiqni bajarmaydi. Buning uchun katta korpus va ancha katta arxitektura kerak.

## Lokal server
Manba: `ArionLocalHttpServer.kt`
- Bind: `127.0.0.1:18765` (loopback only).
- `GET /health` — server holati.
- `GET /model/status` — model o'qitilgan/o'qitilmagan holati.
- Ilova `onCreate` da serverni ishga tushiradi va `onDestroy` da to'xtatadi.
- Bu hozircha ilova jarayoniga bog'langan server; mustaqil Android foreground service emas.

## Chat yo'li
`MainActivity.askBackend` foydalanuvchi savolini bevosita `ArionNeuralCore` ga uzatadi. Groq/OpenRouter/cloud AI fallback yo'li olib tashlangan. Model o'qitilmagan bo'lsa, ilova buni ochiq aytadi; tashqi modelga yashirincha o'tmaydi.

## Qurilmada sinash
1. ARION 5.0 debug APK build muvaffaqiyatli bo'lishi kerak.
2. Galaxy A17 ga o'rnatib oching.
3. Menyu → ARION telefon modeli → O'z modelimizni o'qitish.
4. Foydalanishga haqli bo'lgan kamida 300 bayt o'zbekcha matn kiriting (yaxshisi 2–8 KB).
5. O'qitish tugagach, qisqa matn bilan chatni sinang.
6. Brauzer yoki boshqa lokal HTTP klientdan `http://127.0.0.1:18765/health` va `/model/status` ni tekshiring.
7. RAM, CPU vaqti, harorat, batareya, crash va matn sifatini qayd qiling.

## Build
Build faqat Android SDK/Gradle va Kotlin kodidan foydalanadi; llama.cpp/NDK/CMake inference bog'liqligi olib tashlangan. Android OS va Android SDK platforma talablari bo'lib qoladi.

## Keyingi ishlar
- Build va A17 qurilma sinovi.
- Xotirani SQLite bazaga birlashtirish.
- Serverni Android Service sifatida boshqarish va Android fon cheklovlarini hisobga olish.
- Model arxitekturasini kattalashtirish, dataset pipeline va model versiyalash.
- O'zbekcha sifatli korpusni huquqiy ruxsat bilan yig'ish.
