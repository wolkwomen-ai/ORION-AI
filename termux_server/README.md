# ARION 5.0 — Termux lokal server

Bu server hozircha faqat telefonning o'zida ishlaydi va faqat `127.0.0.1:8765` manziliga ulanadi. Uni internetga ochmang.

## Samsung Galaxy A17 da o'rnatish
1. Termux ilovasini ishonchli F-Droid yoki Termux GitHub manbasidan o'rnating.
2. Termuxni ochib quyidagilarni bajaring:

```sh
pkg update -y && pkg upgrade -y
pkg install python git -y
git clone -b arion-independent-5.0 https://github.com/wolkwomen-ai/ORION-AI.git
cd ORION-AI/termux_server
chmod +x start.sh
./start.sh
```

3. Server ishga tushganda `http://127.0.0.1:8765/health` manzilini telefondagi brauzerda ochib tekshiring.
4. API token `termux_server/data/local.token` faylida saqlanadi. Uni hech kimga yubormang va chatga joylamang.

## Hozirgi imkoniyatlar
- SQLite doimiy lokal baza
- Vazifalar, mahsulot qoralamalari va daromad/xarajat yozuvlari
- Hisobot va sog'liq tekshiruvi
- Bearer token bilan himoyalangan boshqaruv API

## Xavfsizlik va cheklovlar
- Server loopback bilan cheklangan; boshqa qurilmalardan va internetdan kira olmaydi.
- `/health` ochiq, qolgan API yo'llari token talab qiladi.
- Ledger yozuvi bank tushumi emas. Haqiqiy daromad faqat to'lov provayderi/bank tasdig'i bilan belgilanadi.
- Hozircha AI modeli ulanmagan; keyingi bosqichda telefonda ishlaydigan mos quantized model alohida integratsiya qilinadi.
- Android batareya tejash va fon cheklovlari serverni to'xtatishi mumkin. 24/7 ochiq server deb hisoblamang.
- Moliyaviy o'tkazma, real savdo, xabar yuborish yoki shartnoma imzolash funksiyalari bu serverda mavjud emas.
