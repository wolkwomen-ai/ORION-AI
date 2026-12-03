# ARION 5.0 — telefon ichidagi AI dvigatelini ulash

## Qaror

ARION 5.0 uchun asosiy mahalliy inference dvigateli sifatida `llama.cpp` tanlandi. U GGUF formatidagi model og'irliklarini Android ARM64 qurilmada ishga tushira oladi. ARION ilovasi model faylini o'zining app-private xotirasida saqlaydi; inference uchun Groq/OpenRouter API chaqirilmaydi.

Rasmiy Android yo'li: `ggml-org/llama.cpp` reposidagi `examples/llama.android` namunasi. Rasmiy namuna Kotlin `AiChat` facade, `InferenceEngine`, `GgufMetadataReader` va token oqimini `Flow` orqali ko'rsatadi. Uni ARION bilan birlashtirishdan oldin uning Gradle/NDK talablarini aynan repo holatida tekshirish kerak.

Manba: https://github.com/ggml-org/llama.cpp/blob/master/docs/android.md

## Qurilma va cheklovlar

- Nishon qurilma: Samsung Galaxy A17, Android 16, ARM64, 6 GB RAM.
- Ilova identifikatori: `uz.arion.ai`; mavjud 4.0.2 ilova identifikatori o'zgartirilmaydi.
- Model fayli APK ichiga joylanmaydi: katta fayl ilova yangilanishini haddan tashqari kattalashtiradi. Model alohida yuklanadi yoki import qilinadi, hajmi va SHA-256 qiymati tekshiriladi.
- 70B model telefonning 6 GB RAMida ishlamaydi. Uni telefonga ko'chirish ishga tushirish degani emas. 70B — alohida katta model yaratish/ta'lim maqsadi; telefondagi runtime esa qurilmada sinovdan o'tgan quantized modelni ishlatadi.
- A17 da aniq model hajmi, kontekst uzunligi va tezlik benchmarkdan keyin belgilanadi. Oldindan unumdorlik kafolati berilmaydi.

## Android native build parametrlari

Rasmiy llama.cpp Android cross-build hujjati quyidagi portativ ARM64 sozlamalarini ko'rsatadi:

```bash
cmake -S . -B build-android \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-28 \
  -DGGML_NATIVE=OFF \
  -DGGML_OPENMP=OFF \
  -DGGML_LLAMAFILE=OFF \
  -DLLAMA_OPENSSL=OFF
cmake --build build-android --config Release --parallel
```

Rasmiy hujjat KleidiAI optimizatsiyasini ARM64 uchun ixtiyoriy deb ko'rsatadi. Dastlab portativ build, keyin qurilma CPU xususiyatlari tasdiqlansa optimizatsiya sinovi qilinadi. Global `-march` flaglari qo'shilmaydi.

Manba: https://github.com/ggml-org/llama.cpp/blob/master/docs/build.md

## ARION bilan integratsiya bosqichlari

1. Rasmiy `llama.android` namunasining hozirgi API va Gradle talablarini tekshirish.
2. Mos native kutubxona va Kotlin bindingni ARION moduliga olib kirish; versiya/commitni pin qilish.
3. `ArionModelRuntime` interfeysiga haqiqiy implementatsiya yozish; model yuklash, token oqimi, bekor qilish va resurslarni bo'shatish.
4. Modelni faqat app-private katalogda boshqarish; import/yuklashda bo'sh joy, to'liq fayl va checksum tekshiruvi.
5. MainActivity chat oqimini avval lokal runtime bilan ishlatish; xato bo'lsa tashqi AI'ga yashirin fallback qilmaslik.
6. A17 qurilmada benchmark: model yuklash vaqti, RAM, token/sekund, harorat, batareya va uzoq sessiya barqarorligi.
7. Faqat build va qurilma sinovlari o'tgach, APK versiyasini oshirish. Release signing key mavjudligi tasdiqlanmaguncha over-install APK tayyor deb aytilmaydi.

## Joriy kod holati (2026-12-03)

- `ArionModelRuntime.kt` — runtime interfeysi va model fayli tekshiruvi mavjud.
- `ArionLlamaCppRuntime.kt` — Kotlin runtime sinfi qo'shildi.
- `app/src/main/cpp/CMakeLists.txt` — llama.cpp manbasini aniq commit `ff37ac728ed3f09440f090ae189f782d97297a6d` dan yig'ish sozlamasi qo'shildi.
- `app/src/main/cpp/arion_llama_jni.cpp` — modelni yuklash, tokenlash va greedy token generation uchun JNI bridge qo'shildi.
- `app/build.gradle` — ARM64 native CMake build konfiguratsiyasi qo'shildi.
- `MainActivity.kt` — menyuga mahalliy model boshqaruvi, GGUF importi va mahalliy-only chat yo'li qo'shildi. Mahalliy-only rejim yoqilganda cloud AI kaliti so'ralmaydi; model yuklanmagan bo'lsa, xato aniq ko'rsatiladi.
- `.github/workflows/arion-android-local-ai.yml` — Android debug build uchun CI workflow qo'shildi.

## Hali bajarilmagan tekshiruvlar

- CI workflow natijasi hali olinmagan; C++/Kotlin build muvaffaqiyati tasdiqlanmagan.
- Native kutubxona A17 qurilmasida ishga tushgani tasdiqlanmagan.
- GGUF model og'irliklari hali tanlanmagan yoki telefonga o'rnatilmagan.
- Modelga xos chat template qo'llash hali to'liq ulanmagan; hozirgi JNI yo'li oddiy matn promptidan foydalanadi.
- APK build, qurilma testi, tezlik/RAM/issiqlik sinovi va offline javob hali tasdiqlanmagan.
- Bu kod hozircha ishlab chiqish branchida; 4.0.2 release branch yoki APKga kiritilmagan.

Bu hujjat bajarilgan build yoki ishga tushgan model deb talqin qilinmasin.
