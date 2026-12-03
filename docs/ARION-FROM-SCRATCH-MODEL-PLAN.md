# ARION AI — noldan model yaratish rejasi

Holat: loyiha spetsifikatsiyasi; hali yangi model implementatsiyasi yoki o'qitilgan model emas.

## Maqsad
Samsung Galaxy A17 (ARM64, Android 16, 6 GB RAM) qurilmasida internetdagi AI API yoki tayyor inference serverisiz ishlaydigan, ARION jamoasi yozgan model arxitekturasi, tokenizer, o'qitish kodi, inference va model fayl formatini yaratish.

Android OS, Android SDK va qurilma drayverlari platforma talablari bo'lib qoladi. Mustaqil degani — tashqi AI provayderiga so'rov yubormaslik va asosiy modelni telefonda ishlatish.

## Muhim chegaralar
- Telefon ChatGPT kattaligidagi modelni noldan o'qitish uchun yetarli hisoblash quvvatiga ega emas.
- Dastlabki model kichik bo'ladi; javob sifati o'quv korpusi, model sig'imi va o'qitish vaqtiga bog'liq.
- Hech qanday tayyor model vazni yoki tashqi AI API ishlatilmaydi.
- O'quv matnlari foydalanuvchi foydalanish huquqiga ega bo'lgan manbalardan olinadi.
- Telefon qizishi, batareya, RAM va bo'sh disk maydoni har bosqichda o'lchanadi.

## Taklif etilayotgan birinchi arxitektura
- Model: decoder-only Transformer, autoregressive next-token prediction.
- Tokenizer: ARION yozgan UTF-8 matn uchun BPE tokenizer; o'zbek lotin/kirill, apostrof va o'zbekcha maxsus harflar testlari majburiy.
- Dastlabki konfiguratsiya: vocab 4,096; context 256 token; 4 qatlam; hidden size 128; 4 attention head; FFN 512; embedding/output weight tying.
- Taxminiy parametrlar: 1.3–1.6 million oralig'i (aniq son implementatsiyada hisoblanadi).
- Float32 vaznlar taxminan 5–7 MB; trening paytidagi optimizer/gradient/activation xotirasi bundan ancha katta bo'ladi.
- Dastlab kichik korpus va kichik batch bilan tajriba; keyin qurilma benchmarkiga qarab konfiguratsiya tanlanadi.
- Model formati versiyalangan, checksumli va atomik saqlanadigan fayl bo'ladi.

## Bosqichlar va qabul mezonlari

### 0. Hozirgi prototipni audit qilish
- ArionNeuralCore tajriba kodi sifatida qoladi.
- Joriy vaznlarni yangi arxitekturaga mos deb hisoblamaslik.
- Yangi modelni alohida ArionModelV1 modulida yozish; eski chat yoki barqaror 4.0.2 ni buzmaslik.

### 1. Tokenizer
- BPE o'qitish va encode/decode implementatsiyasi.
- UTF-8 round-trip sinovlari: o', g', o‘, g‘, oʻ, ғ, қ, ҳ, shuningdek kirill va lotin.
- Noma'lum/buzuq baytlar uchun xavfsiz decode.
- Takrorlanuvchi va deterministik token IDlar.

### 2. Model yadrosi
- Embedding, causal self-attention, positional encoding, feed-forward, residual va normalization.
- Next-token logits va sampling.
- Kichik tensor/linear algebra funksiyalari uchun sonli testlar.
- Model vaznlarini saqlash/yuklash va format versiyasi.

### 3. O'qitish
- Train/validation bo'linishi; foydalanuvchi matnini yashirincha tarmoqqa yubormaslik.
- Cross-entropy loss, gradient clipping, learning-rate schedule.
- Checkpoint va davom ettirib o'qitish; har safar vaznlarni reset qilmaslik.
- O'qitishni to'xtatish/qayta davom ettirish, progress, xato va harorat nazorati.
- Dastlab qisqa batchlar; qurilmada benchmarkdan keyin limitlar belgilanadi.

### 4. Inference va ARION ilovasi
- Model chat javobini faqat lokal inference orqali yaratadi.
- Model yo'q yoki buzilgan bo'lsa, buni ochiq ko'rsatadi; cloud fallback bo'lmaydi.
- Android foreground service, ish jarayoni bildirishnomasi va foydalanuvchi to'xtatish tugmasi.
- Lokal server faqat loopback interfeysida; autentifikatsiya/so'rov cheklovlari bilan.

### 5. Xotira va agent
- SQLite/Room mahalliy xotira; foydalanuvchi ko'rishi, eksport qilishi va o'chirishi mumkin.
- Model vazni bilan suhbat xotirasini ajratish: xotira avtomatik ravishda modelni qayta o'qitmaydi.
- Agent amallari ruxsatlar bilan; pul, nashr, xabar yuborish va boshqa tashqi amallar har safar aniq tasdiq talab qiladi.

## Dastlabki sinovlar
1. Tokenizer round-trip va deterministikligi.
2. Tensor operatsiyalari uchun unit testlar.
3. Bir batch overfit testi — loss pasayishi.
4. Checkpointdan qayta yuklab aynan bir xil logits olish.
5. 10 daqiqalik qurilma sinovi: RAM, CPU, harorat, batareya.
6. Korpusdan tashqari validation loss va o'zbekcha sifat testi.

## Birinchi ish paketi
Avval tokenizer va testlarni mustaqil modul sifatida yozish. Tokenizer sinovlardan o'tmaguncha Transformer va UIga ulashni boshlamaslik.