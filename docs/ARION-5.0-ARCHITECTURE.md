# ARION 5.0 — telefon ichidagi mustaqil tizim

## O'zgarmas maqsad
ARIONning asosiy AI inference, o'quv korpusi, model fayllari, xotira/retrieval va lokal HTTP serveri Android telefonning o'zida ishlaydi. Asosiy chat Groq, OpenRouter, OpenAI, Gemini, Render yoki boshqa tashqi AI inference xizmatiga so'rov yubormaydi.

Mavjud ARION 4.0.2 saqlanadi. Ish faqat `arion-independent-5.0` branchida olib boriladi. Android applicationId `uz.arion.ai`. Debug build alohida `.lab` applicationId bilan yonma-yon o'rnatilishi mumkin; release esa faqat mos imzolash kaliti va yuqoriroq versionCode bilan eski ilovani yangilashi mumkin.

## Qurilma va real cheklov
- Sinov maqsadidagi qurilma: Samsung Galaxy A17, Android 16, ARM64, 6 GB RAM.
- Telefon kichik modelni ishga tushirish va cheklangan tajribalar uchun mos; ChatGPT darajasidagi katta modelni noldan o'qitish uchun yetarli emas.
- Android foreground service ham OS tomonidan to'xtatilishi mumkin. `START_STICKY` uzluksiz ishlash kafolati emas.
- Offline o'zbekcha nutqni tanish va TTS qurilmada tegishli til paketi mavjudligiga bog'liq.

## Hozirgi model zanjiri
1. `ArionBpeTokenizer.kt`: deterministik byte-level BPE; boshlang'ich token ID 0..255, o'rganilgan merge tokenlari keyingi IDlardan; lug'at limiti 4096. Tokenizer faylga saqlanadi.
2. `ArionBpeNeuralCore.kt`: Kotlin tilida yozilgan kichik Elman RNN, hidden size 24 va sequence length 16. BPTT bilan cheklangan o'qitish va token generatsiyasi bor. Checkpoint `ARNBPE1` formatida tokenizer SHA-256 qiymatiga bog'langan; tokenizer o'zgarsa mos kelmaydigan checkpoint rad etiladi.
3. Model fayllari: `filesDir/arion_neural/arion-phone-bpe.arn` va `filesDir/arion_neural/arion-tokenizer.bpe`.
4. Hozirgi model ChatGPT darajasidagi suhbat modeli emas. U juda kichik tajribaviy til modeli; uzun, mantiqiy va faktik javoblar sifati past bo'lishi mumkin.

## O'quv korpusi va qidiruv
- `ArionTrainingCorpus.kt` matnlarni ilovaning maxfiy katalogida saqlaydi, SHA-256 orqali aynan takrorlangan matnlarni to'sadi va jami hajmni 2 MiB bilan cheklaydi.
- TXT import Android Storage Access Framework orqali bajariladi; fayl matni korpusga qo'shiladi, importning o'zi modelni o'qitmaydi.
- `searchRelevant()` BM25 lexical ranking ishlatadi: so'z chastotasi, hujjat chastotasi va passage uzunligini hisobga oladi; 850 belgilik bo'laklarni reytinglaydi va eng mos bo'laklarni qaytaradi.
- BM25 kalit so'zlarga asoslangan qidiruvdir, semantik embedding yoki haqiqiy tushunish emas. Qidiruv topgan manba parchalarini javob bilan birga ko'rsatish foydalanuvchiga javob nimaga tayanganini ko'rishga yordam beradi.
- `extractAnswer()` topilgan korpus bo'laklaridagi gaplarni ajratadi va savol so'zlari bilan IDF/coverage bo'yicha mosligini baholab, asl manbadagi gaplarni qaytaradi. Bu generativ javob emas: manba matnini tanlab olish va qayta ko'rsatish usuli. Savolga mos gap topilmasa, BM25 parchasi zaxira sifatida ishlatiladi.
- Chat oqimida manba mavjud bo'lsa, avval `extractAnswer()` natijasi ko'rsatiladi; u bo'sh bo'lsa BM25 parchasi ko'rsatiladi. Tegishli manba topilmasa, RNN generatsiyasi faqat "ishonchliligi cheklangan tajriba javobi" sifatida belgilanadi.
- Korpusdan qidirish va asl gaplarni ajratish RNN modelining tayyorligidan mustaqil; RNN faqat mos saqlangan manba topilmaganda va model o'qitilgan bo'lsa ishga tushadi.
- Extractive qidiruv ham faqat kalit so'zlar mosligiga tayanadi; u faktlarni mustaqil tekshirmaydi, semantik embedding emas va noto'g'ri moslikni butunlay bartaraf etmaydi.
- Korpus limiti, bo'laklash va qidiruv hali yirik bilim bazasi uchun mo'ljallanmagan.

## Keyingi model bosqichi: kichik decoder-only Transformer (reja, hali kod emas)

RNNni shunchaki "Transformer" deb qayta nomlash mumkin emas. Keyingi model alohida ArionTinyTransformer.kt komponenti sifatida, avvalgi RNN checkpointlarini buzmasdan ishlab chiqiladi.

Dastlabki A17 uchun ehtiyotkor konfiguratsiya:
- Tokenizer: mavjud BPE; checkpoint tokenizer SHA-256 bilan bog'lanadi.
- Lug'at: dastlab 384 token; mavjud tokenizer fayli o'zgartirilmaydi.
- Kontekst oynasi: 64 token; modeldan uzunroq kontekst so'ralganda aniq kesiladi.
- Decoder bloklari: 2 ta, har birida 2-head causal self-attention, residual ulanish, LayerNorm va GELU feed-forward.
- Yashirin o'lcham: 32; feed-forward o'lchami: 64.
- Token embedding va chiqish projection vaznlari weight tying bilan bo'lishiladi; pozitsion embedding alohida.
- FP32 vaznlar taxminan 0.13 MiB atrofida bo'ladi; optimizer holati va vaqtinchalik aktivatsiyalar qo'shimcha RAM talab qiladi. Bu hisob faqat parametr o'lchami, ish tezligi yoki sifat kafolati emas.
- O'qitish: causal next-token cross-entropy, to'liq backpropagation, Adam yoki AdamW, gradient clipping, mini-batch/ketma-ketlik chegaralari, loss monitoring va atomik checkpoint.
- Checkpoint alohida magic/version, konfiguratsiya va tokenizer hashini saqlaydi; RNN faylini hech qachon ustidan yozmaydi.

Qabul mezonlari: causal mask kelajak tokenlarini ko'rmasligi unit test bilan isbotlanadi; loss kichik sun'iy korpusda kamayishi kerak; save/load natijasi bir xil logits berishi kerak; tokenizer mos kelmasa yuklash rad etiladi; A17 benchmarkida RAM, vaqt, qizish va batareya o'lchanadi. Ushbu mezonlar bajarilmaguncha Transformer mavjud yoki APKga qo'shilgan deb aytilmaydi.

Muhim sifat cheklovi: kichik modelni noldan o'qitish arxitekturani o'zimiz nazorat qilish imkonini beradi, lekin 2 MiB korpus bilan ChatGPT darajasidagi bilim va mantiqni bermaydi. Dataset sifati, hajmi va undan foydalanish huquqi model natijasini keskin belgilaydi.

## Lokal server
- `ArionLocalHttpServer.kt` faqat `127.0.0.1:18765` ga bind qiladi.
- Endpointlar: `GET /health`, `GET /model/status`, `POST /generate`.
- `POST /generate` JSON prompt va token limiti oladi; model tayyor bo'lmasa 503 qaytaradi.
- `ArionLocalServerService.kt` foreground service orqali serverni boshlaydi. Bu Android OS tomonidan majburan to'xtatilmaslik kafolati emas.
- Loopback server LAN yoki internetdan ochiq emas.

## Chat va nutq
- Chat yo'li mahalliy BPE/RNN modelidan foydalanadi; cloud AI fallback yo'q.
- Lokal TTS Android qurilmada o'rnatilgan ovoz xizmatiga bog'liq. O'zbekcha offline ovoz barcha qurilmalarda kafolatlanmaydi.
- Nutqni tanish Android SpeechRecognizer provayderiga bog'liq; offline so'rov parametri provayderda offline model borligini kafolatlamaydi.

## Xavfsizlik va moliyaviy amallar
- Model, korpus va xotira ilovaning private storage katalogida saqlanadi.
- Tashqi internet tadqiqoti hozircha to'liq ulanmagan; ilova internetdagi ma'lumotni tekshirdim deb da'vo qilmasligi kerak.
- Mahsulot g'oyasi yoki matn loyihasi avtomatik ravishda sotuv, daromad yoki to'lov degani emas.
- Nashr qilish, mijozga xabar yuborish, pul o'tkazish yoki boshqa qaytarib bo'lmaydigan tashqi amal alohida foydalanuvchi tasdig'ini talab qiladi.

## Amalga oshirish holati
- [x] Alohida `arion-independent-5.0` branch.
- [x] BPE tokenizer va kichik o'zimiz yozgan Elman RNN.
- [x] Telefonda cheklangan model o'qitish va checkpoint saqlash.
- [x] Cloud AI fallback'siz mahalliy chat yo'li.
- [x] 2 MiB gacha deduplikatsiyalangan mahalliy o'quv korpusi va TXT import.
- [x] BM25 asosidagi kalit-so'zli passage retrieval.
- [x] Loopback-only lokal HTTP server va foreground service.
- [x] Kotlin Android debug build CI muvaffaqiyatli.
- [x] Kotlin Android signed release build CI muvaffaqiyatli.
- [ ] Signed APK artefaktini qurilmaga o'rnatishdan oldin applicationId, versionCode va eski 4.0.2 signing certificate mosligini tekshirish.
- [ ] Galaxy A17 fizik qurilmada o'rnatish, crash va ishlash sinovi.
- [ ] O'qitish tezligi, RAM, qizish, batareya va javob sifati benchmarki.
- [ ] Kattaroq tokenizer/model arxitekturasi va sifatli, foydalanishga ruxsatli o'zbekcha dataset.
- [x] BM25 natijalaridan asl manba gaplarini tanlaydigan cheklangan extractive javob ekstraksiyasi.
- [ ] Baholangan semantik retrieval (hozirgi BM25 va extractive usul uning o'rnini bosmaydi).
- [ ] Mahalliy SQLite/Room yagona xotira ombori va xizmat hayotiyligi yaxshilanishi.

## Release mezoni
CI build muvaffaqiyati APK telefonning o'zida ishlashini isbotlamaydi. Qurilma testi, imzo sertifikati mosligi va versiya tekshiruvi o'tmaguncha ARION 5.0 ni tayyor deb e'lon qilmang va foydalanuvchiga 4.0.2 ni o'chirishni aytmang.
