# ARION 5.0 — telefon ichidagi mustaqil tizim

## O'zgarmas maqsad
ARIONning AI modeli, inference mexanizmi, xotirasi, vazifalar boshqaruvi va lokal serveri Samsung Galaxy A17 telefonining o'zida ishlaydi. Asosiy AI suhbat Groq, OpenRouter, OpenAI, Gemini, Render, Termux, Pydroid yoki boshqa tashqi AI/serverga so'rov yubormaydi.

Mavjud ARION 4.0.2 va uning release tarmog'i o'zgartirilmaydi. Ish faqat `arion-independent-5.0` branchida davom etadi. Android applicationId `uz.arion.ai` saqlanadi.

## Hozirgi amaliy qurilma
- Samsung Galaxy A17, Android 16, ARM64, 6 GB RAM.
- Model fayli app-private `filesDir/arion_neural/arion-phone.arn` ichida.
- O'z modeli: Kotlin tilida yozilgan byte-level tokenizer + kichik Elman RNN.
- Parametrlar: 256 byte token, 24 hidden unit; o'qitish 8 KB matn bilan cheklangan.
- O'qitish va inference telefonning CPU'sida bajariladi.
- Lokal HTTP server faqat `127.0.0.1:18765` ga bind qiladi; LAN yoki internet interfeysida tinglamaydi.
- Server endpointlari: `GET /health`, `GET /model/status`.
- Chat yo'li o'z modelga yo'naltirilgan; cloud AI fallback olib tashlangan.

## Haqiqat va cheklovlar
Bu birinchi ishlaydigan o'zimiz yozgan neyron tarmoq prototipi, lekin hozircha ChatGPT darajasidagi suhbat modeli emas. Byte-level RNN kichik matndan keyingi belgilarni taxmin qilishni o'rganadi. Kichik o'quv matni bilan mantiqiy savollarga to'g'ri javob bera olishi kutilmaydi. O'zbek tilida sifatli katta model uchun katta va huquqiy foydalanishga ruxsatli korpus, ko'p parametrli arxitektura, uzoq o'qitish va hisoblash quvvati kerak.

6 GB RAMli telefon kichik modelni ishga tushirish, tajriba va cheklangan o'qitish uchun ishlatiladi. Katta modelni noldan o'qitish uchun uning hisoblash quvvati yetarli emas. Bu cheklovni yashirmaslik kerak.

## Modullar
1. **ArionNeuralCore** — byte tokenizer, RNN forward pass, backpropagation through time, sampling va o'zining `.arn` model fayl formati.
2. **ArionLocalHttpServer** — loopback-only mini HTTP server; health va model holati.
3. **ArionMemory** — hozirgi ilovadagi mahalliy xotira; keyingi bosqichda yagona lokal SQLite bazaga ko'chirish.
4. **ARION Android UI** — modelni o'qitish, holatni ko'rish va chat.
5. **Internet moduli** — keyinchalik alohida va ixtiyoriy; asosiy AI inference undan mustaqil bo'ladi.

## Xavfsizlik
- Model matni va og'irliklari internetga yuborilmaydi.
- Server faqat 127.0.0.1 da ishlaydi.
- Internetdagi nashr, tashqi xabar, pul o'tkazish yoki boshqa qaytarib bo'lmaydigan amal uchun alohida tasdiq kerak.
- Model o'qitish uchun faqat foydalanuvchi foydalanishga haqli bo'lgan matn ishlatilishi kerak.

## Amalga oshirish holati
- [x] Alohida `arion-independent-5.0` branch.
- [x] O'zimiz yozgan kichik RNN va byte tokenizer.
- [x] Telefonda modelni o'qitish va `.arn` formatida saqlash.
- [x] Chatni cloud AI fallback'siz o'z modelga yo'naltirish.
- [x] Loopback-only lokal HTTP server.
- [x] Build konfiguratsiyasidan llama.cpp/NDK inference bog'liqligini olib tashlash.
- [ ] CI build natijasini tekshirish.
- [ ] Galaxy A17 fizik qurilmada o'rnatish va crash sinovi.
- [ ] O'qitish tezligi, RAM, qizish, batareya va javob sifati benchmarki.
- [ ] Mahalliy SQLite/Room xotira va serverni alohida Android Service qilish.
- [ ] Kattaroq tokenizer/model arxitekturasi va sifatli o'zbekcha dataset.
- [ ] 4.0.2 ustiga yangilashdan oldin signing key mosligini tekshirish.

Hech qaysi qurilma testi o'tmaguncha tizimni yakuniy yoki tayyor deb e'lon qilmang.
