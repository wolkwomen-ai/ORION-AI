# ARION 5.0 — Mustaqil, Local-first Arxitektura

## Maqsad
ARION Android ilovasi telefonda internet bo'lmasa ham asosiy funksiyalarni bajarsin; internet mavjud bo'lganda o'zimiz boshqaradigan alohida server bilan xavfsiz sinxronlansin. ARION 4.0.2 ishlab turgan asosiy tarmog'i o'zgartirilmaydi. 5.0 ishlari alohida `arion-independent-5.0` branchida olib boriladi.

## Asosiy qismlar

### 1. Android / ARION Phone
- Mavjud `uz.arion.ai` ilovasining UI va funksiyalarini saqlab, keyingi versiyada yangilanadi.
- Lokal ma'lumotlar: Room (SQLite) bazasi.
- Lokal navbat: Outbox/Inbox jadvallari; har bir yozuv UUID va idempotency key bilan.
- Mahalliy AI inference: Android uchun mos native runtime (birinchi prototipda llama.cpp Android/JNI yoki tekshirilgan yengil runtime).
- Model telefonga mos kichik, quantized model bo'ladi; aniq model RAM, APK hajmi, tezlik va o'zbekcha sifat testidan keyin tanlanadi.
- Oflayn funksiyalar: chat, lokal xotira, vazifalar ro'yxati, reja, mahalliy qoralama mahsulotlar, hisobot va navbatga yozish.
- Oflayn nutq: qurilmada ishlaydigan STT/TTS mavjudligi va o'zbek tili sifati alohida sinovdan o'tkaziladi; ishlamasa, matnli rejim saqlanadi.

### 2. ARION Own Server
- Foydalanuvchi boshqaradigan alohida doimiy ishlaydigan qurilmada joylashadi.
- API: FastAPI, HTTPS, token/device authentication, rate limit va audit log.
- Ma'lumotlar bazasi: PostgreSQL (serverda); migratsiyalar bilan. SQLite faqat lokal dev/test yoki bitta qurilmali prototip uchun.
- Fayllar: serverdagi doimiy diskka saqlanadi; `/tmp` doimiy saqlash sifatida ishlatilmaydi.
- Server agentlari: tadqiqot, mahsulot tayyorlash, xizmat buyurtmalari, sinxronlash va hisobot.
- Server tashqaridan ochiq bo'lishi shart emas: avval LAN/VPN orqali sinov; remote access faqat TLS va autentifikatsiya bilan.

### 3. AI model arxitekturasi
- Model router: avval telefonning lokal modeli; serverda alohida model ishlashi mumkin.
- Ochiq vaznli model tanlanib, ARION ko'rsatmalari, o'zbekcha ma'lumotlar va sifat testlari bilan moslashtiriladi.
- Birinchi bosqichda noldan katta foundation model o'qitilmaydi. LoRA/fine-tuning faqat yetarli, qonuniy ma'lumot va server hisoblash quvvati aniqlangach.
- Tashqi AI API majburiy bog'liqlik bo'lmaydi; keyinchalik faqat foydalanuvchi yoqsa ixtiyoriy fallback bo'lishi mumkin.
- Model natijalari xavfli amallarni bevosita bajarmaydi; tool layer ruxsatlarni tekshiradi.

### 4. Oflayn/onlayn sinxronlash
- Telefon internet bo'lmaganda barcha yangi yozuvlarni lokal Outbox'ga qo'shadi.
- Internet qaytganda serverga batch yuboradi.
- Server UUID/idempotency key bo'yicha takroriy yozuvlarni qayta qo'llamaydi.
- Konflikt siyosati: moliyaviy yozuvlar append-only; chat va vazifalarda versiya raqami va aniq conflict resolution; hech qachon moliyaviy summalarni jim birlashtirmaslik.
- Serverdan kelgan yangilanishlar Inbox orqali tekshiriladi va lokal bazaga tranzaksiya bilan qo'llanadi.

## Moliyaviy va xavfsizlik qoidalari
- ARION daromadni faqat to'lov provayderi webhook'i yoki bankdan tasdiqlangan dalil bilan "tasdiqlangan" deb belgilaydi.
- Ichki hisobdagi kutilayotgan summa bankka tushgan pul hisoblanmaydi.
- Xarajat, to'lov, pul o'tkazish, ommaviy xabar yuborish, e'lonni nashr qilish va shartnoma kabi tashqi ta'sirli amallar foydalanuvchi tasdig'isiz bajarilmaydi.
- API kalitlari Android kodiga yoki Git repozitoriyga yozilmaydi; server secret store yoki qurilmaning xavfsiz saqlash joyida bo'ladi.
- Backup shifrlangan, tiklash jarayoni sinovdan o'tkaziladi.

## Bosqichlar
1. Ushbu arxitektura hujjati va alohida branch — tayyor.
2. Mavjud 4.0.2 backend va Android kodining to'liq inventarizatsiyasi.
3. Server uchun doimiy saqlash, PostgreSQL va autentifikatsiya/sinxronlash API dizayni.
4. Android Room + Outbox/Inbox prototipi.
5. Android lokal model runtime prototipi va A17 qurilmada benchmark.
6. Server AI runtime va agentlarni ulash.
7. Oflayn/onlayn sinxronlash testlari, backup/restore, xavfsizlik tekshiruvi.
8. Sinovdan keyin imzolangan yangilanish APK; eski ilova o'chirilmaydi.

## Hozircha ochiq qarorlar
- Alohida server qurilmasi turi va texnik xususiyatlari.
- Telefon uchun mos modelning aniq nomi va quantization darajasi.
- Serverning uy tarmog'ida yoki masofaviy xavfsiz ulanish orqali ishlashi.
- Android ilovasining release signing kaliti saqlanganligi va yangilash uchun mavjudligi.

## Muhim cheklov
Telefonning o'zi ham server, ham AI model, ham doimiy internet manbai bo'la olmaydi. Alohida server doimiy ishlashi uchun alohida qurilma, elektr va tarmoq kerak. Server egasi foydalanuvchi bo'ladi; tashqi hosting faqat ixtiyoriy.
