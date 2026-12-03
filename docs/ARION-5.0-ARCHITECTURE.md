# ARION 5.0 — Telefon ichidagi mustaqil tizim

## O'zgarmas maqsad
ARIONning AI inference modeli, xotirasi, vazifalar boshqaruvi va servis qatlami bitta Samsung Galaxy A17 telefonidagi bitta Android ilova ichida ishlaydi. Asosiy ishlash uchun Groq, OpenRouter, Render, Termux, Pydroid yoki boshqa tashqi AI/server talab qilinmaydi.

Mavjud ARION 4.0.2 o'zgartirilmaydi. Barcha ishlar faqat `arion-independent-5.0` branchida olib boriladi. Android applicationId `uz.arion.ai` saqlanadi.

## Muhim apparat chegarasi
Sinov qurilmasi: Samsung Galaxy A17, Android 16, ARM64, 6 GB RAM.

70B parametrli modelni 6 GB RAMli telefonda to'liq ishga tushirish amaliy emas. 4-bit quantization ham o'nlab GB saqlash joyi va RAM talab qiladi. Model faylini telefon xotirasiga yuklash uning telefonda inference qila olishini anglatmaydi.

Shu sababli ikki vazifa alohida:
- ARION BIG: uzoq muddatli katta model yaratish va ARIONga tegishli og'irliklarni tayyorlash.
- ARION PHONE: A17 da benchmarkdan o'tgan, telefonda to'liq ishlaydigan model nusxasi.

Telefon uchun aniq parametrlar soni taxmin bilan belgilanmaydi; model RAM, tezlik, qizish, batareya va o'zbek tili sifati bo'yicha qurilmada sinovdan o'tkaziladi. 70B ni noldan o'qitish uchun telefon yetarli emas; katta modelni tayyorlash uchun alohida GPU hisoblash quvvati kerak bo'ladi. Agar foydalanuvchi hech qanday alohida hisoblash qurilmasi yoki hostingni qabul qilmasa, 70B yaratish bosqichi bajarilmaydi. Buni yashirmaslik kerak.

## Ichki arxitektura

### 1. ARION AI runtime
- Android ARM64 native inference; birinchi tekshiriladigan yo'l llama.cpp Android/JNI + GGUF.
- Model fayli APK ichiga qadoqlanmaydi; ilova modelni alohida boshqaradi va app-private storage ichida saqlaydi.
- Runtime model metadata, fayl hajmi, checksum, xotira talabi va xatolarni tekshiradi.
- Tashqi AI API asosiy yoki zaxira javob beruvchi sifatida ishlatilmaydi.
- Runtime ishlamasa, ARION buni ochiq aytadi; tashqi AI ga yashirincha o'tmaydi.

### 2. ARION Local Service
- Android ilovasi ichidagi Kotlin servis va repository qatlamlari.
- Ichki modullar to'g'ridan-to'g'ri Kotlin interfeyslari orqali gaplashadi; loopback HTTP, Termux yoki Pydroid shart emas.
- Zarur bo'lsa Android foreground service orqali foydalanuvchi yoqqan rejalashtirilgan ishlar bajariladi.
- Android batareya optimizatsiyasi, force-stop va qurilma o'chishi fon ishlarini to'xtatishi mumkin. 24/7 kafolat berilmaydi.

### 3. ARION Memory / Database
- Lokal SQLite/Room bazasi: suhbat, xotira, vazifalar, mahsulotlar, hisobotlar va ledger.
- Maxfiy ma'lumotlar Android Keystore bilan shifrlanadi.
- Moliyaviy yozuvlar append-only; daromad faqat tasdiqlangan to'lov dalili bo'lsa haqiqiy daromad deb belgilanadi.
- Zaxira nusxa va tiklash sinovdan o'tkaziladi.

### 4. ARION Agent
- Model faqat taklif va reja beradi.
- `ArionAgentCore` siyosati ruxsat etilgan ishlarni tekshiradi.
- Tadqiqot, qoralama va mahalliy tahlil avtomatik bo'lishi mumkin.
- Pul o'tkazish, real savdo, shartnoma, xavfsizlik sozlamasi, tashqi xabar yoki nashr qilish alohida tasdiq talab qiladi.

### 5. Internet moduli
- Internet mavjud bo'lsa, ARION foydalanuvchi belgilagan umumiy internet ruxsati doirasida avtomatik qidiruv/sinxronlash qilishi mumkin.
- Internetdagi saytlar, banklar, marketpleyslar va to'lov provayderlari tashqi tizim bo'lib qoladi; ARIONning AI modeli ularga qaram bo'lmaydi.
- Internet bo'lmasa, lokal model va ma'lumotlar bilan ishlaydi.
- Tashqi xizmatga login, karta ma'lumotlari, maxfiy kalit yoki SMS kodni avtomatik yuborish mumkin emas.

## Runtime manbalari
- llama.cpp Android: https://github.com/ggml-org/llama.cpp/blob/master/docs/android.md
- llama.cpp Android NDK build: https://github.com/ggml-org/llama.cpp/blob/master/docs/build.md

Runtime tanlovi va optimizatsiya faqat A17 qurilmadagi amaliy testdan keyin tasdiqlanadi.

## Ish bosqichlari
1. Mustaqil branch va arxitektura — mavjud.
2. Lokal model runtime interfeysi va model faylini boshqarish skeleti — qo'shildi; hali inference bajarmaydi.
3. llama.cpp JNI/NDK integratsiyasi va ARM64 build.
4. Model tanlash, litsenziyani tekshirish va A17 benchmark.
5. MainActivity AI oqimini lokal modelga ulash; Groq/OpenRouter oqimini olib tashlash faqat lokal inference sinovdan o'tgach.
6. Lokal Room/SQLite xotira va servis.
7. Internet qidiruvini AI javobidan ajratib, lokal modelga kontekst sifatida berish.
8. Oflayn, fon rejimi, batareya, qizish va tiklash sinovlari.
9. APK imzolash kaliti tekshirilgach, eski ilova ustiga o'rnatiladigan yangilanish.

## Hozirgi holat
- 4.0.2 manba kodi o'zgartirilmagan.
- 5.0 branchida arxitektura hujjatlari va `ArionModelRuntime` interfeysi qo'shilgan.
- Hali JNI kutubxonasi, model og'irliklari, ishlaydigan inference yoki yangi APK yo'q.
- Hech bir bosqich tekshirilmaguncha tayyor deb e'lon qilinmaydi.
