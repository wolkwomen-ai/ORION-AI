# ARION BRAIN — katta model va telefon ichidagi mustaqil ish rejasi

## Maqsad va o'zgarmas talablar

ARIONning asosiy AI modeli, xotirasi, agent boshqaruvi va lokal servisi foydalanuvchining Android telefonida ishlashi kerak. Groq, OpenRouter, boshqa tijoriy AI API yoki Termux/Pydroid asosiy ishlash uchun talab qilinmaydi. Internet faqat tashqi axborot va foydalanuvchi tanlagan tashqi xizmatlar uchun ishlatiladi.

Mavjud ARION 4.0.2 o'zgartirilmaydi. Ishlar faqat `arion-independent-5.0` branchida bajariladi. Ilova identifikatori `uz.arion.ai` saqlanadi.

## Muhim apparat chegarasi

Sinov qurilmasi: Samsung Galaxy A17, Android 16, ARM64, 6 GB RAM.

70B (70 milliard parametr) modelni ushbu telefonda to'liq xotiraga yuklab, inference qilish amaliy emas. 4-bit quantization ham o'nlab GB model fayli va RAM talab qiladi; Android tizimi, ilova va kontekst uchun ham xotira kerak. Model faylini telefon omboriga ko'chirish uning RAMda ishlashini anglatmaydi.

Shuning uchun ikki alohida maqsadni aralashtirmaymiz:

1. **ARION BIG model maqsadi:** katta, o'zimiz boshqaradigan ARION modelini yaratish/tayyorlash. 70B — uzoq muddatli tadqiqot maqsadi, telefonning bevosita ishga tushirish talabi emas.
2. **ARION PHONE runtime:** A17 da ishlashi amaliy jihatdan tasdiqlangan quantized model. Uning aniq hajmi benchmarkdan keyin belgilanadi; oldindan 1B/3B/8B deb kafolat berilmaydi.

Agar foydalanuvchi hech qanday alohida server yoki bulutga bog'lanmaslikni talab qilsa, 70B training va 70B inference telefonning o'zida amalga oshmaydi. Bu cheklovni yashirmaslik kerak. Model bir marta tayyorlanib, barcha og'irliklari telefonning o'zida saqlansa, kundalik inference uchinchi tomon AI xizmatiga ulanmasdan bajarilishi mumkin — ammo telefon xotirasi va RAM chegarasida.

## Modelni yaratish yo'li

- Model arxitekturasi, tokenizer, ma'lumotlar to'plami, baholash to'plami va ARION tizim ko'rsatmalari versiyalanadi.
- Faqat foydalanish huquqi aniq bo'lgan ma'lumotlar bilan ishlanadi. Shaxsiy ma'lumotlar ruxsatsiz yig'ilmaydi.
- Noldan 70B pretraining uchun katta GPU klasteri, katta elektr/saqlash budjeti va juda katta sifatli token korpusi kerak. Bu A17 telefonida bajarilmaydi.
- Amaliy boshlanish: ochiq litsenziyali bazaviy modelni tanlash, litsenziya va tijoriy foydalanish shartlarini tekshirish, ARION ma'lumotlari bilan moslashtirish, keyin telefon uchun distillatsiya/quantization qilish.
- Agar maqsad bazaviy modeldan ham to'liq mustaqil, noldan o'qitilgan 70B bo'lsa, bu alohida hisoblash infratuzilmasi va ma'lumotlar loyihasi bo'ladi. Bunday resurs yo'q paytda tayyor deb da'vo qilinmaydi.

## Android runtime tanlovi

Birinchi tekshiriladigan runtime — llama.cpp Android/JNI va GGUF. Rasmiy Android misoli GGUF faylini ilovaning private storage joyidan yuklash hamda Android ichida inference qilish yo'lini ko'rsatadi. Android ARM64 build uchun NDK/CMake sozlamalari kerak.

Rasmiy hujjatlar:
- https://github.com/ggml-org/llama.cpp/blob/master/docs/android.md
- https://github.com/ggml-org/llama.cpp/blob/master/docs/build.md

Runtime qarori A17 da haqiqiy testdan keyin qabul qilinadi. CPU/NPU/GPU tezlashuvi mavjud deb oldindan taxmin qilinmaydi.

## Telefon ichidagi servislar

- `ArionModelRuntime`: modelni yuklash, inference, to'xtatish, xato holati.
- `ArionModelStore`: GGUF faylini app-private storage ichida saqlash, hajm va SHA-256 tekshirish.
- `ArionLocalDatabase`: chat, xotira, vazifa, mahsulot va ledger ma'lumotlari.
- `ArionAgentCore`: model taklif qilgan amallarni siyosat bilan tekshirish.
- `ArionLocalService`: ichki Android service; ilova ichidagi modullar HTTP/Termux orqali emas, Kotlin interfeyslar orqali aloqa qiladi.
- `ArionSync`: internet bo'lsa tashqi manbalarni olish va navbatni sinxronlash. AI javoblari uchun tashqi API fallback bo'lmaydi.

## Xavfsizlik

Modelning matni hech qachon o'z-o'zidan pul o'tkazish, real savdo, shartnoma imzolash, hisob xavfsizligini o'zgartirish yoki tashqi tomonga xabar yuborish huquqini bermaydi. Bunday harakatlar alohida siyosat va foydalanuvchi tasdig'idan o'tadi. Maxfiy kalitlar GitHub, log yoki model promptiga yozilmaydi.

## Amalga oshirish bosqichlari

1. Qurilma va mavjud Kotlin loyihasini inventarizatsiya qilish — bajarilmoqda.
2. Model runtime interfeysi va model faylini boshqarish asosini qo'shish.
3. llama.cpp JNI/NDK ni alohida build moduliga qo'shish va ARM64 buildni tekshirish.
4. Litsenziyasi mos, telefon uchun sinov modelini tanlash; hajm, RAM, token/s, qizish va o'zbekcha sifatni o'lchash.
5. Lokal inference'ni ARION chatiga ulash; tashqi AI API chaqiruvlarini lokal model bilan almashtirish.
6. Telefon ichidagi xotira, vazifa va hisobot qatlamlarini doimiy bazaga o'tkazish.
7. Oflayn testlar, Android fon cheklovlari, batareya va xotira sinovlari.
8. Faqat build, imzo va qurilma testlari muvaffaqiyatli bo'lgach APK chiqarish.

## Hozirgi holat

Ushbu hujjat loyiha rejasidir. Hozircha model og'irliklari, JNI kutubxonasi, ishlaydigan inference yoki APK mavjud deb hisoblanmaydi. Har bir bosqich faqat tekshiruvdan o'tgach "tayyor" deb belgilanadi.
