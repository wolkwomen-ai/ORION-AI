"""Telegram customer and permission-based partner-channel integration for ARION.

Only publishes to channels whose administrators explicitly opt in with
/arion_partner_on after adding the bot as an administrator.
"""
from __future__ import annotations

import hmac
import html
import logging
import secrets
import os
import sqlite3
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import httpx
from fastapi import APIRouter, HTTPException, Request
from promo_image import build_arion_promo_png

router = APIRouter()
logger = logging.getLogger(__name__)
BOT_TOKEN = "".join(os.getenv("TELEGRAM_BOT_TOKEN", "").split())
WEBHOOK_SECRET = "".join(os.getenv("TELEGRAM_WEBHOOK_SECRET", "").split())
API_TOKEN = "".join(os.getenv("ARION_API_TOKEN", "").split())
OPERATOR_CHAT_ID = "".join(os.getenv("TELEGRAM_OPERATOR_CHAT_ID", "").split())
DB_PATH = os.getenv("ARION_DB_PATH", "./arion.sqlite3")

WELCOME = (
    "Assalomu alaykum! 👋\n"
    "<b>ARION Raqamli Studiyasi</b> botiga xush kelibsiz.\n\n"
    "Bizning xizmatlarimiz:\n"
    "🎨 Dizayn va reklama materiallari\n"
    "✍️ Matn, tarjima va kontent tayyorlash\n"
    "🎬 Video uchun ssenariy va g‘oyalar\n"
    "🤖 AI yordamida biznes kontentlari\n\n"
    "Buyurtma berish: /order\n"
    "Xizmatlar: /services\n"
    "Yordam: /help\n\n"
    "Buyurtmangiz operator ko‘rib chiqishi uchun saqlanadi. "
    "Narx va muddat alohida kelishiladi."
)

SERVICES = (
    "🛍 <b>ARION Raqamli Studiyasi — xizmatlar katalogi</b>\\n\\n"
    "🎨 <b>Reklama dizayni — 30 000 so‘mdan</b>\\n"
    "Banner, aksiya rasmi va ijtimoiy tarmoq postlari uchun maket.\\n\\n"
    "✍️ <b>Reklama matni — 20 000 so‘mdan</b>\\n"
    "Telegram/Instagram posti, mahsulot tavsifi va sotuv matni.\\n\\n"
    "📦 <b>Raqamli shablonlar — 60 000 so‘mdan</b>\\n"
    "Tayyor checklist, biznes hujjatlari va kontent to‘plamlari.\\n\\n"
    "🎬 Video ssenariy, tarjima va AI kontent — kelishilgan narxda.\\n\\n"
    "💬 Narxlar boshlang‘ich. Yakuniy narx ish hajmi kelishilgach tasdiqlanadi. "
    "To‘lovdan oldin operator buyurtma va summani tasdiqlaydi.\\n\\n"
    "📝 Buyurtma berish: /order"
)

HELP = (
    "Buyruqlar:\n"
    "/start — botni boshlash\n"
    "/services — xizmatlar ro‘yxati\n"
    "/order — buyurtma qoldirish\n"
    "/help — yordam\n\n"
    "Buyurtma yuborilganda ism, aloqa usuli va kerakli ishni yozing. "
    "Maxfiy karta ma’lumotlari yoki parollarni yubormang."
)


def _db() -> sqlite3.Connection:
    Path(DB_PATH).parent.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(DB_PATH, timeout=20)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA journal_mode=WAL")
    conn.execute("""
        CREATE TABLE IF NOT EXISTS telegram_orders (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            telegram_user_id TEXT NOT NULL,
            username TEXT NOT NULL DEFAULT '',
            full_name TEXT NOT NULL DEFAULT '',
            message TEXT NOT NULL,
            status TEXT NOT NULL DEFAULT 'new',
            created_at TEXT NOT NULL
        )
    """)
    # Additive migrations keep existing order history intact.
    columns = {row["name"] for row in conn.execute("PRAGMA table_info(telegram_orders)")}
    for name, declaration in (
        ("operator_reply", "TEXT NOT NULL DEFAULT ''"),
        ("replied_at", "TEXT NOT NULL DEFAULT ''"),
        ("completed_at", "TEXT NOT NULL DEFAULT ''"),
    ):
        if name not in columns:
            conn.execute(f"ALTER TABLE telegram_orders ADD COLUMN {name} {declaration}")
    conn.commit()
    return conn


SUPABASE_URL = "".join(os.getenv("SUPABASE_URL", "").split()).rstrip("/")
SUPABASE_ANON_KEY = "".join(os.getenv("SUPABASE_ANON_KEY", "").split())
SUPABASE_PUBLISHABLE_KEY = "".join(os.getenv("SUPABASE_PUBLISHABLE_KEY", "").split())
# Supabase publishable keys are API keys, not JWTs. Use the legacy anon JWT
# as the Bearer token while sending the publishable key in the apikey header.
SUPABASE_API_KEY = SUPABASE_PUBLISHABLE_KEY or SUPABASE_ANON_KEY
SUPABASE_AUTH_TOKEN = SUPABASE_ANON_KEY or SUPABASE_PUBLISHABLE_KEY
SUPABASE_APP_KEY = "".join(os.getenv("ARION_SUPABASE_APP_KEY", "").split())


def _use_supabase() -> bool:
    configured = bool(SUPABASE_URL or SUPABASE_API_KEY or SUPABASE_APP_KEY)
    if configured and not all((SUPABASE_URL, SUPABASE_API_KEY, SUPABASE_APP_KEY)):
        raise HTTPException(503, "Supabase ulanish sozlamalari to‘liq emas")
    return configured


async def _supabase_request(method: str, params: dict[str, str] | None = None,
                            payload: dict[str, Any] | None = None) -> list[dict[str, Any]]:
    headers = {
        "apikey": SUPABASE_API_KEY,
        "Authorization": f"Bearer {SUPABASE_AUTH_TOKEN}",
        "x-arion-key": SUPABASE_APP_KEY,
        "Accept": "application/json",
    }
    if method in ("POST", "PATCH"):
        headers["Prefer"] = "return=representation"
    try:
        async with httpx.AsyncClient(timeout=20) as client:
            response = await client.request(
                method, f"{SUPABASE_URL}/rest/v1/arion_orders",
                params=params, json=payload, headers=headers,
            )
            response.raise_for_status()
            return response.json() if response.content else []
    except httpx.HTTPError as exc:
        status = exc.response.status_code if getattr(exc, "response", None) is not None else "unknown"
        detail = (exc.response.text[:300] if getattr(exc, "response", None) is not None else "")
        logger.error("Supabase order request failed; status=%s type=%s detail=%s", status, type(exc).__name__, detail)
        raise HTTPException(503, "ARION buyurtmalar bazasiga ulana olmadi") from None


async def _partner_request(method: str, params: dict[str, str] | None = None,
                           payload: dict[str, Any] | None = None) -> list[dict[str, Any]]:
    if not _use_supabase():
        raise HTTPException(503, "Hamkor kanallar uchun Supabase sozlanmagan")
    headers = {
        "apikey": SUPABASE_API_KEY,
        "Authorization": f"Bearer {SUPABASE_AUTH_TOKEN}",
        "x-arion-key": SUPABASE_APP_KEY,
        "Accept": "application/json",
    }
    if method in ("POST", "PATCH"):
        headers["Prefer"] = "return=representation,resolution=merge-duplicates"
    try:
        async with httpx.AsyncClient(timeout=20) as client:
            response = await client.request(
                method, f"{SUPABASE_URL}/rest/v1/arion_partner_channels",
                params=params, json=payload, headers=headers,
            )
            response.raise_for_status()
            return response.json() if response.content else []
    except httpx.HTTPError as exc:
        status = exc.response.status_code if getattr(exc, "response", None) is not None else "unknown"
        detail = exc.response.text[:250] if getattr(exc, "response", None) is not None else ""
        logger.error("ARION partner-channel database error status=%s type=%s detail=%s",
                     status, type(exc).__name__, detail)
        raise HTTPException(503, "Hamkor kanallar bazasiga ulanishda xatolik") from None


async def register_primary_channel(channel: dict[str, Any]) -> None:
    channel_id = int(channel.get("id") or 0)
    if not channel_id or channel.get("type") != "channel":
        raise HTTPException(400, "Faqat Telegram kanalini asosiy kanal sifatida ulash mumkin")
    await _partner_request("PATCH", {"is_primary": "eq.true"}, {"is_primary": False})
    await _partner_request("POST", {"on_conflict": "channel_id"}, {
        "channel_id": channel_id,
        "channel_title": str(channel.get("title") or "")[:200],
        "channel_username": str(channel.get("username") or "")[:100],
        "status": "approved",
        "is_primary": True,
        "connected_at": datetime.now(timezone.utc).isoformat(),
        "last_error": "",
    })


async def get_primary_channel_id() -> str:
    if _use_supabase():
        rows = await _partner_request("GET", {
            "select": "channel_id", "is_primary": "eq.true",
            "status": "eq.approved", "limit": "1",
        })
        if rows:
            return str(rows[0]["channel_id"])
    return get_channel_id()


async def register_partner_channel(channel: dict[str, Any]) -> None:
    channel_id = int(channel.get("id") or 0)
    if not channel_id or channel.get("type") != "channel":
        raise HTTPException(400, "Faqat Telegram kanalini ulash mumkin")
    await _partner_request("POST", {"on_conflict": "channel_id"}, {
        "channel_id": channel_id,
        "channel_title": str(channel.get("title") or "")[:200],
        "channel_username": str(channel.get("username") or "")[:100],
        "status": "approved",
        "is_primary": False,
        "connected_at": datetime.now(timezone.utc).isoformat(),
        "last_error": "",
    })


async def disable_partner_channel(channel_id: int) -> None:
    await _partner_request("PATCH", {"channel_id": f"eq.{channel_id}", "is_primary": "eq.false"}, {"status": "paused"})


async def due_partner_channels(exclude_channel_id: str = "") -> list[dict[str, Any]]:
    from datetime import timedelta
    cutoff = (datetime.now(timezone.utc) - timedelta(hours=24)).isoformat()
    rows = await _partner_request("GET", {
        "select": "channel_id,channel_title,channel_username",
        "status": "eq.approved",
        "or": f"(last_published_at.is.null,last_published_at.lt.{cutoff})",
        "order": "connected_at.asc", "limit": "50",
    })
    return [row for row in rows if str(row.get("channel_id")) != str(exclude_channel_id)]


async def mark_partner_channel_published(channel_id: int) -> None:
    await _partner_request("PATCH", {"channel_id": f"eq.{channel_id}"}, {
        "last_published_at": datetime.now(timezone.utc).isoformat(), "last_error": ""
    })


async def mark_partner_channel_error(channel_id: int, error: str) -> None:
    await _partner_request("PATCH", {"channel_id": f"eq.{channel_id}"}, {
        "last_error": str(error)[:300]
    })


async def _orders_list() -> list[dict[str, Any]]:
    if _use_supabase():
        rows = await _supabase_request("GET", {
            "select": "id,customer_name,order_text,status,created_at",
            "order": "id.desc", "limit": "10", "status": "neq.test",
        })
        return [{
            "id": row["id"], "full_name": row.get("customer_name") or "",
            "message": row["order_text"], "status": row["status"],
            "created_at": row["created_at"],
        } for row in rows]
    conn = _db()
    try:
        return [dict(row) for row in conn.execute(
            "SELECT id, full_name, message, status, created_at FROM telegram_orders ORDER BY id DESC LIMIT 10"
        ).fetchall()]
    finally:
        conn.close()


async def _orders_customer(order_id: int) -> dict[str, Any] | None:
    if _use_supabase():
        rows = await _supabase_request("GET", {
            "select": "telegram_user_id", "id": f"eq.{order_id}", "limit": "1",
        })
        return rows[0] if rows else None
    conn = _db()
    try:
        row = conn.execute(
            "SELECT telegram_user_id FROM telegram_orders WHERE id = ?", (order_id,)
        ).fetchone()
        return dict(row) if row else None
    finally:
        conn.close()


async def _orders_reply(order_id: int, reply_text: str) -> bool:
    now = datetime.now(timezone.utc).isoformat()
    if _use_supabase():
        rows = await _supabase_request("PATCH", {"id": f"eq.{order_id}"}, {
            "status": "replied", "operator_reply": reply_text[:3500], "replied_at": now,
        })
        return bool(rows)
    conn = _db()
    try:
        cur = conn.execute(
            "UPDATE telegram_orders SET status='replied', operator_reply=?, replied_at=? WHERE id=?",
            (reply_text[:3500], now, order_id),
        )
        conn.commit()
        return cur.rowcount > 0
    finally:
        conn.close()


async def _orders_done(order_id: int) -> bool:
    now = datetime.now(timezone.utc).isoformat()
    if _use_supabase():
        rows = await _supabase_request("PATCH", {"id": f"eq.{order_id}"}, {
            "status": "completed", "completed_at": now,
        })
        return bool(rows)
    conn = _db()
    try:
        cur = conn.execute(
            "UPDATE telegram_orders SET status='completed', completed_at=? WHERE id=?",
            (now, order_id),
        )
        conn.commit()
        return cur.rowcount > 0
    finally:
        conn.close()


async def _orders_insert(user: dict[str, Any], chat_id: int, message_text: str) -> int:
    customer_name = " ".join(
        x for x in [user.get("first_name"), user.get("last_name")] if x
    )[:160]
    username = str(user.get("username", ""))[:100]
    telegram_user_id = int(user.get("id") or chat_id)
    if _use_supabase():
        rows = await _supabase_request("POST", {"select": "id"}, {
            "telegram_user_id": telegram_user_id,
            "telegram_username": username or None,
            "customer_name": customer_name,
            "order_text": message_text[:4000],
            "status": "new",
        })
        if not rows:
            raise HTTPException(503, "Buyurtma bazaga yozilgani tasdiqlanmadi")
        return int(rows[0]["id"])
    conn = _db()
    try:
        cur = conn.execute(
            """INSERT INTO telegram_orders
               (telegram_user_id, username, full_name, message, created_at)
               VALUES(?,?,?,?,?)""",
            (str(telegram_user_id), username, customer_name, message_text[:4000],
             datetime.now(timezone.utc).isoformat()),
        )
        conn.commit()
        return int(cur.lastrowid)
    finally:
        conn.close()


def _channel_setting(name: str, value: str | None = None) -> str:
    conn = _db()
    try:
        conn.execute("""
            CREATE TABLE IF NOT EXISTS telegram_settings (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )
        """)
        if value is not None:
            conn.execute(
                "INSERT INTO telegram_settings(key,value,updated_at) VALUES(?,?,?) "
                "ON CONFLICT(key) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at",
                (name, value, datetime.now(timezone.utc).isoformat()),
            )
            conn.commit()
        row = conn.execute("SELECT value FROM telegram_settings WHERE key=?", (name,)).fetchone()
        return str(row["value"]) if row else ""
    finally:
        conn.close()


def get_channel_id() -> str:
    return "".join(os.getenv("ARION_CHANNEL_ID", "").split()) or _channel_setting("channel_id")


async def publish_channel_post(text: str, target_channel_id: str | int | None = None) -> bool:
    """Publish a branded poster to the primary or an explicitly approved channel."""
    channel_id = str(target_channel_id or await get_primary_channel_id())
    if not channel_id:
        logger.warning("ARION channel publishing skipped: channel is not connected")
        return False
    if not BOT_TOKEN:
        raise HTTPException(503, "Telegram bot tokeni Render’da sozlanmagan")
    poster = build_arion_promo_png()
    url = f"https://api.telegram.org/bot{BOT_TOKEN}/sendPhoto"
    try:
        async with httpx.AsyncClient(timeout=30) as client:
            response = await client.post(
                url,
                data={
                    "chat_id": channel_id,
                    "caption": text[:1000],
                },
                files={"photo": ("arion-studio.png", poster, "image/png")},
            )
            response.raise_for_status()
            data = response.json()
        if not data.get("ok"):
            description = str(data.get("description", "Telegram sendPhoto rad etdi"))[:300]
            raise HTTPException(502, "Telegram API: " + description)
    except httpx.HTTPError as exc:
        status = exc.response.status_code if getattr(exc, "response", None) is not None else "unknown"
        logger.error("Telegram photo publish failed; status=%s type=%s", status, type(exc).__name__)
        raise HTTPException(502, "Telegram kanaliga reklama rasmi yuborilmadi") from None
    logger.info("ARION branded channel poster published")
    return True


async def _telegram(method: str, payload: dict[str, Any]) -> dict[str, Any]:
    if not BOT_TOKEN:
        raise HTTPException(503, "Telegram bot tokeni Render’da sozlanmagan")
    url = f"https://api.telegram.org/bot{BOT_TOKEN}/{method}"
    try:
        async with httpx.AsyncClient(timeout=15) as client:
            response = await client.post(url, json=payload)
            response.raise_for_status()
            data = response.json()
        if not data.get("ok"):
            description = str(data.get("description", "Telegram API rejected the request"))[:300]
            logger.error("Telegram API rejected request: %s", description)
            raise HTTPException(502, "Telegram API: " + description)
        return data
    except httpx.HTTPError as exc:
        status = exc.response.status_code if getattr(exc, "response", None) is not None else "unknown"
        logger.error("Telegram HTTP transport error; status=%s type=%s", status, type(exc).__name__)
        raise HTTPException(502, "Telegram bilan bog‘lanishda xatolik") from None


async def _send(chat_id: int, text: str) -> None:
    await _telegram("sendMessage", {
        "chat_id": chat_id,
        "text": text,
        "parse_mode": "HTML",
        "disable_web_page_preview": True,
    })


@router.get("/v1/integrations/telegram/status")
async def telegram_status():
    """Non-secret configuration status; never returns the bot token."""
    return {
        "provider": "telegram",
        "bot_token_configured": bool(BOT_TOKEN),
        "webhook_secret_configured": bool(WEBHOOK_SECRET),
        "webhook_path": "/v1/integrations/telegram/webhook",
        "customer_replies": bool(BOT_TOKEN and WEBHOOK_SECRET),
        "inline_mode_handler": bool(BOT_TOKEN),
        "channel_publishing": bool(await get_primary_channel_id()),
        "channel_connected": bool(await get_primary_channel_id()),
        "note": "Bot foydalanuvchi yozgandan keyin javob beradi. Ommaviy kanalga avtomatik post yuborish alohida ruxsat va kanal identifikatorini talab qiladi."
    }


@router.post("/v1/integrations/telegram/register-webhook")
async def telegram_register_webhook(request: Request):
    """Register this Render endpoint with Telegram; requires the ARION owner token."""
    auth = request.headers.get("Authorization", "")
    supplied = auth[7:].strip() if auth.lower().startswith("bearer ") else ""
    if not API_TOKEN or not secrets.compare_digest(supplied, API_TOKEN):
        raise HTTPException(401, "ARION egasi ruxsati talab qilinadi")
    if not BOT_TOKEN or not WEBHOOK_SECRET:
        raise HTTPException(503, "TELEGRAM_BOT_TOKEN va TELEGRAM_WEBHOOK_SECRET sozlanmagan")
    base = str(request.base_url).rstrip("/")
    webhook_url = base + "/v1/integrations/telegram/webhook"
    result = await _telegram("setWebhook", {
        "url": webhook_url,
        "secret_token": WEBHOOK_SECRET,
        "allowed_updates": ["message", "channel_post", "inline_query"],
        "drop_pending_updates": False
    })
    return {"ok": True, "webhook_url": webhook_url, "telegram_result": result.get("result")}


@router.post("/v1/integrations/telegram/webhook")
async def telegram_webhook(request: Request):
    if not BOT_TOKEN or not WEBHOOK_SECRET:
        raise HTTPException(503, "Telegram integratsiyasi Render’da sozlanmagan")
    supplied = request.headers.get("X-Telegram-Bot-Api-Secret-Token", "")
    if not supplied or not hmac.compare_digest(supplied, WEBHOOK_SECRET):
        raise HTTPException(401, "Telegram webhook imzosi noto‘g‘ri")
    raw = await request.body()
    if len(raw) > 65536:
        raise HTTPException(413, "Telegram yangilanishi juda katta")
    try:
        update = await request.json()
    except Exception:
        raise HTTPException(400, "Telegram JSON noto‘g‘ri")

    # The owner connects the intended ARION channel by posting /arion_connect there.
    # Telegram sends channel_post updates only when the bot is an administrator.
    channel_post = update.get("channel_post")
    if isinstance(channel_post, dict):
        channel = channel_post.get("chat") or {}
        channel_text = str(channel_post.get("text") or "").strip().split()[0].lower() if channel_post.get("text") else ""
        channel_id = str(channel.get("id") or "")
        if channel_id and channel.get("type") == "channel":
            if channel_text in ("/arion_connect", "/arion_connect@arionstudio2026bot"):
                _channel_setting("channel_id", channel_id)
                _channel_setting("channel_title", str(channel.get("title") or ""))
                persistent = True
                try:
                    await register_primary_channel(channel)
                except HTTPException as exc:
                    persistent = False
                    logger.error("ARION primary channel persistence failed: %s", exc.detail)
                await _telegram("sendMessage", {
                    "chat_id": channel_id,
                    "text": ("✅ ARION asosiy kanali ulandi va doimiy bazaga saqlandi. Birinchi rasmli reklama joylanadi; keyingilari har 15 daqiqada chiqadi."
                             if persistent else "⚠️ Kanal vaqtincha ulandi, lekin doimiy saqlashda xatolik bor. Server logini tekshirish kerak.")
                })
                logger.info("ARION Telegram primary channel connected: %s", channel_id)
                await publish_channel_post(
                    "🎨 ARION Raqamli Studiyasi\n"
                    "Reklama dizayni • Sotuv matni • Mahsulot tavsifi • Tarjima va tahrir\n"
                    "Video ssenariy • AI biznes kontent • Raqamli shablonlar\n\n"
                    "Xizmatga buyurtma berish: @ArionStudio2026Bot",
                    target_channel_id=channel_id,
                )
            elif channel_text in ("/arion_partner_on", "/arion_partner_on@arionstudio2026bot"):
                try:
                    await register_partner_channel(channel)
                    await _telegram("sendMessage", {
                        "chat_id": channel_id,
                        "text": "🤝 ARION hamkor kanali sifatida ulandi. Reklama ko‘pi bilan 24 soatda bir marta joylanadi. To‘xtatish uchun /arion_partner_off yuboring."
                    })
                    await publish_channel_post(
                        "🎨 ARION Raqamli Studiyasi\n"
                        "Reklama dizayni • Sotuv matni • Mahsulot tavsifi • Tarjima/tahrir\n"
                        "Video ssenariy • AI biznes kontent • Raqamli shablonlar\n"
                        "Buyurtma: @ArionStudio2026Bot",
                        target_channel_id=channel_id,
                    )
                    await mark_partner_channel_published(int(channel_id))
                    logger.info("ARION partner channel opted in: %s", channel_id)
                except HTTPException as exc:
                    logger.error("ARION partner opt-in failed for %s: %s", channel_id, exc.detail)
                    await _telegram("sendMessage", {"chat_id": channel_id, "text": "❌ Hamkor kanalini ulashda xatolik. ARION server sozlamalarini tekshirish kerak."})
            elif channel_text in ("/arion_partner_off", "/arion_partner_off@arionstudio2026bot"):
                await disable_partner_channel(int(channel_id))
                await _telegram("sendMessage", {
                    "chat_id": channel_id,
                    "text": "⏸ ARION reklamalari bu kanalda to‘xtatildi."
                })
        return {"ok": True}

    # Inline mode: offer a compact service card that users can insert into chats.
    inline = update.get("inline_query")
    if isinstance(inline, dict):
        query_id = str(inline.get("id", ""))
        if query_id:
            result = {
                "type": "article",
                "id": "arion-services",
                "title": "ARION xizmatlari",
                "description": "Dizayn, reklama, matn, video ssenariy va AI kontent",
                "input_message_content": {
                    "message_text": (
                        "🎨 ARION Raqamli Studiyasi\n"
                        "Dizayn • Reklama • Matn • Video ssenariy • AI kontent\n"
                        "Buyurtma: @ArionStudio2026Bot"
                    )
                }
            }
            await _telegram("answerInlineQuery", {
                "inline_query_id": query_id,
                "results": [result],
                "cache_time": 60,
                "is_personal": True
            })
        return {"ok": True}

    message = update.get("message")
    if not isinstance(message, dict):
        return {"ok": True}
    chat = message.get("chat") or {}
    # Do not process groups/channels or messages without a normal text body.
    if chat.get("type") != "private":
        return {"ok": True}
    chat_id = chat.get("id")
    user = message.get("from") or {}
    text = str(message.get("text") or "").strip()
    if not chat_id or not text:
        return {"ok": True}
    command = text.split()[0].split("@")[0].lower()

    # Private operator console. Only the configured owner chat can inspect,
    # answer, or close customer orders.
    if OPERATOR_CHAT_ID and str(chat_id) == OPERATOR_CHAT_ID:
        if command == "/test-order":
            try:
                if not _use_supabase():
                    raise HTTPException(503, "Supabase sozlanmagan")
                rows = await _supabase_request("POST", {"select": "id"}, {
                    "telegram_user_id": int(user.get("id") or chat_id),
                    "telegram_username": str(user.get("username") or "")[:100] or None,
                    "customer_name": "ARION ichki sinov",
                    "order_text": "SINOV: Telegram operator buyrug‘i orqali Supabase yozuvi tekshirildi.",
                    "status": "test",
                })
                if not rows:
                    raise HTTPException(503, "Sinov yozuvi tasdiqlanmadi")
                await _send(chat_id, f"✅ ARION sinovi muvaffaqiyatli. Supabase’ga test yozuvi #{rows[0]['id']} saqlandi. Haqiqiy mijoz buyurtmasi emas.")
            except HTTPException:
                await _send(chat_id, "❌ Sinov bajarilmadi. Server logida sababini tekshirish kerak.")
            return {"ok": True}
        elif command == "/lead":
            # Manually record a publicly identified, relevant channel prospect.
            parts = text.partition(" ")[2].split("|")
            if len(parts) != 4 or not all(x.strip() for x in parts):
                await _send(chat_id, "Foydalanish: <code>/lead @username | kanal nomi | mavzu | havola</code>\\nFaqat ochiq kanal ma’lumotlarini kiriting.")
                return {"ok": True}
            username, title, niche, url = [x.strip() for x in parts]
            username = username.lstrip("@")[:100]
            if not username.replace("_", "").isalnum():
                await _send(chat_id, "Kanal username noto‘g‘ri. Masalan: @namuna")
                return {"ok": True}
            conn = _db()
            try:
                conn.execute("""CREATE TABLE IF NOT EXISTS partner_leads (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    username TEXT NOT NULL UNIQUE,
                    title TEXT NOT NULL,
                    niche TEXT NOT NULL,
                    url TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'new',
                    created_at TEXT NOT NULL
                )""")
                conn.execute(
                    "INSERT INTO partner_leads(username,title,niche,url,created_at) VALUES(?,?,?,?,?) "
                    "ON CONFLICT(username) DO UPDATE SET title=excluded.title,niche=excluded.niche,url=excluded.url",
                    (username, title[:160], niche[:120], url[:300], datetime.now(timezone.utc).isoformat())
                )
                conn.commit()
                row = conn.execute("SELECT id FROM partner_leads WHERE username=?", (username,)).fetchone()
                lead_id = int(row["id"])
            finally:
                conn.close()
            await _send(chat_id, f"✅ Hamkorlik nomzodi #{lead_id} saqlandi: @{html.escape(username)}")
            return {"ok": True}
        elif command == "/leads":
            conn = _db()
            try:
                conn.execute("""CREATE TABLE IF NOT EXISTS partner_leads (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    username TEXT NOT NULL UNIQUE,
                    title TEXT NOT NULL,
                    niche TEXT NOT NULL,
                    url TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'new',
                    created_at TEXT NOT NULL
                )""")
                rows = conn.execute("SELECT id,username,title,niche,url,status FROM partner_leads ORDER BY id DESC LIMIT 30").fetchall()
            finally:
                conn.close()
            if not rows:
                await _send(chat_id, "📭 Hozircha nomzod kanallar yo‘q. Qo‘shish: <code>/lead @username | kanal nomi | mavzu | havola</code>")
            else:
                lines = ["🔎 <b>Hamkorlik nomzodlari</b>"]
                for row in rows:
                    lines.append(f"\\n#{row['id']} @{html.escape(row['username'])} — {html.escape(row['title'])} ({html.escape(row['niche'])}) — {html.escape(row['status'])}")
                await _send(chat_id, "".join(lines))
            return {"ok": True}
        elif command == "/invite":
            target = text.partition(" ")[2].strip().lstrip("@")
            if not target or not target.replace("_", "").isalnum():
                await _send(chat_id, "Foydalanish: <code>/invite kanal_username</code>")
                return {"ok": True}
            invitation = (
                f"Assalomu alaykum! @{target} kanali administratsiyasiga ARION Raqamli Studiyasidan hamkorlik taklifi.\\n\\n"
                "Biz reklama dizayni, sotuv matnlari, mahsulot tavsifi, tarjima, video ssenariy va AI biznes kontent tayyorlaymiz. "
                "Kanalingizda reklama joylashtirish bo‘yicha o‘zaro manfaatli hamkorlikni taklif qilamiz. "
                "Faqat sizning roziligingiz va ruxsatingiz bilan ishlaymiz.\\n\\n"
                "Qiziqsangiz, @ArionStudio2026Bot ga yozing. Hamkor kanalni ulash: botni kanalga administrator qilib, "
                "Post Messages huquqini bering va kanalga /arion_partner_on yuboring. "
                "Reklama ko‘pi bilan 24 soatda bir marta chiqadi; istalgan payt /arion_partner_off bilan to‘xtatish mumkin."
            )
            await _send(chat_id, "<b>Yuborish uchun tayyor taklif:</b>\\n\\n" + html.escape(invitation))
            return {"ok": True}
        elif command == "/partner_text":
            invitation = (
                "🤝 <b>ARION bilan hamkorlik!</b>\\n"
                "Telegram kanal egalari va adminlariga taklif: reklama dizayni, sotuv matnlari, mahsulot tavsifi, "
                "tarjima, video ssenariy va AI biznes kontent xizmatlari.\\n"
                "Hamkor kanalga reklama faqat admin roziligi bilan, ko‘pi bilan 24 soatda bir marta joylanadi. "
                "To‘xtatish istalgan payt mumkin.\\n"
                "Ulanish: @ArionStudio2026Bot — botni kanalga admin qiling (Post Messages) va kanalda /arion_partner_on yuboring."
            )
            await _send(chat_id, invitation)
            return {"ok": True}
        elif command == "/lead_done":
            lead_id = text.partition(" ")[2].strip()
            if not lead_id.isdigit():
                await _send(chat_id, "Foydalanish: <code>/lead_done ID</code>")
                return {"ok": True}
            conn = _db()
            try:
                conn.execute("CREATE TABLE IF NOT EXISTS partner_leads (id INTEGER PRIMARY KEY AUTOINCREMENT, username TEXT NOT NULL UNIQUE, title TEXT NOT NULL, niche TEXT NOT NULL, url TEXT NOT NULL, status TEXT NOT NULL DEFAULT 'new', created_at TEXT NOT NULL)")
                cur = conn.execute("UPDATE partner_leads SET status='contacted' WHERE id=?", (int(lead_id),))
                conn.commit()
            finally:
                conn.close()
            await _send(chat_id, "✅ Nomzod bilan aloqa holati yangilandi." if cur.rowcount else "Bunday nomzod ID topilmadi.")
            return {"ok": True}
        elif command == "/partners":
            try:
                rows = await _partner_request("GET", {
                    "select": "channel_title,channel_username,status,last_published_at",
                    "order": "connected_at.desc", "limit": "50",
                })
                if not rows:
                    await _send(chat_id, "🤝 Hozircha hamkor kanallar ulanmagan. Kanal administratori botni admin qilib, kanalga /arion_partner_on yuborishi kerak.")
                else:
                    lines = ["🤝 <b>ARION hamkor kanallari</b>"]
                    for row in rows:
                        title = html.escape(row.get("channel_title") or row.get("channel_username") or "Nomsiz kanal")
                        status = "faol" if row.get("status") == "approved" else "to‘xtatilgan"
                        lines.append(f"\\n• {title} — {status}")
                    await _send(chat_id, "".join(lines))
            except HTTPException:
                await _send(chat_id, "❌ Hamkor kanallar ro‘yxatini olib bo‘lmadi.")
            return {"ok": True}
        elif command == "/orders":
            rows = await _orders_list()
            if not rows:
                await _send(chat_id, "📭 Hozircha buyurtmalar yo‘q.")
            else:
                lines = ["📋 <b>Oxirgi buyurtmalar</b>"]
                for row in rows:
                    preview = html.escape(str(row["message"])[:180])
                    lines.append(
                        f"\\n<b>#{row['id']}</b> — {html.escape(row['status'])}"
                        f"\\n👤 {html.escape(row['full_name'] or 'Noma’lum')}"
                        f"\\n📝 {preview}"
                    )
                lines.append("\\nJavob: <code>/reply ID javob matni</code>"
                             "\\nYakunlash: <code>/done ID</code>")
                await _send(chat_id, "".join(lines))
            return {"ok": True}
        elif command == "/reply":
            parts = text.split(maxsplit=2)
            if len(parts) < 3 or not parts[1].isdigit():
                await _send(chat_id, "Foydalanish: <code>/reply 1 Javob matni</code>")
                return {"ok": True}
            order_id, reply_text = int(parts[1]), parts[2].strip()
            if not reply_text:
                await _send(chat_id, "Javob matni bo‘sh bo‘lmasin.")
                return {"ok": True}
            order = await _orders_customer(order_id)
            if not order:
                await _send(chat_id, f"#{order_id} buyurtma topilmadi.")
                return {"ok": True}
            try:
                customer_id = int(order["telegram_user_id"])
                await _send(customer_id, "💬 <b>ARION operatoridan javob:</b>\\n" + html.escape(reply_text[:3500]))
            except (ValueError, HTTPException):
                await _send(chat_id, "❌ Mijozga xabar yuborilmadi. Telegram ID yoki bot ruxsatini tekshiring.")
                return {"ok": True}
            await _orders_reply(order_id, reply_text)
            await _send(chat_id, f"✅ Javob #{order_id} buyurtma mijoziga yuborildi.")
            return {"ok": True}
        elif command == "/done":
            parts = text.split(maxsplit=1)
            if len(parts) < 2 or not parts[1].isdigit():
                await _send(chat_id, "Foydalanish: <code>/done 1</code>")
                return {"ok": True}
            order_id = int(parts[1])
            found = await _orders_done(order_id)
            await _send(chat_id, f"✅ #{order_id} buyurtma yakunlandi." if found else f"#{order_id} buyurtma topilmadi.")
            return {"ok": True}
        elif command in ("/start", "/help"):
            await _send(
                chat_id,
                "🛠 <b>ARION operator paneli</b>\\n"
                "/orders — oxirgi 10 ta buyurtma\\n"
                "/reply ID matn — mijozga javob yuborish\\n"
                "/done ID — buyurtmani yakunlash\\n"
                "/partners — ulangan hamkor kanallar\\n"
                "/lead @username | nom | mavzu | havola — nomzod saqlash\\n"
                "/leads — nomzodlar ro‘yxati\\n"
                "/invite username — kanal egasiga taklif matni\\n"
                "/partner_text — ommaviy hamkorlik e’loni\\n"
                "/lead_done ID — aloqa holatini belgilash"
            )
            return {"ok": True}
        else:
            await _send(chat_id, "Operator paneli: /orders, /reply ID matn, /done ID")
            return {"ok": True}

    if command in ("/start", "/start@arionstudio2026bot"):
        await _send(chat_id, WELCOME)
    elif command == "/services":
        await _send(chat_id, SERVICES)
    elif command == "/help":
        await _send(chat_id, HELP)
    elif command in ("/myid", "/myid@arionstudio2026bot"):
        await _send(chat_id, f"Sizning Telegram chat ID: <code>{int(chat_id)}</code>\\nBu raqamni hech kimga ommaviy joylamang.")
    elif command == "/order":
        await _send(
            chat_id,
            "📝 <b>ARION’da buyurtma berish</b>\\n\\n"
            "Keyingi xabarda shu shaklda yozing:\\n"
            "1. Xizmat nomi (dizayn / reklama matni / shablon / boshqa)\\n"
            "2. Nima tayyorlash kerakligi va tafsilotlar\\n"
            "3. Ismingiz va bog‘lanish uchun Telegram yoki telefon\\n\\n"
            "Operator ish hajmi, muddat va yakuniy narxni tasdiqlaydi. "
            "To‘lov usuli operator tasdig‘idan keyin yuboriladi. "
            "Buyurtma bazaga saqlangach, sizga raqami ko‘rsatiladi."        )
    elif text.startswith("/"):
        await _send(chat_id, "Bu buyruq topilmadi. /help ni bosing.")
    else:
        # Treat a normal private message as an order/request and persist it.
        order_id = await _orders_insert(user, int(chat_id), text)
        if OPERATOR_CHAT_ID:
            try:
                operator_id = int(OPERATOR_CHAT_ID)
                customer_name = " ".join(x for x in [user.get("first_name"), user.get("last_name")] if x) or "Noma’lum"
                username = str(user.get("username") or "")
                customer_ref = f"@{html.escape(username)}" if username else "username yo‘q"
                notice = (
                    f"🔔 <b>Yangi ARION buyurtmasi #{order_id}</b>\\n\\n"
                    f"👤 Mijoz: {html.escape(customer_name)}\\n"
                    f"📨 Telegram: {customer_ref}\\n"
                    f"🆔 Mijoz ID: <code>{int(user.get('id') or chat_id)}</code>\\n\\n"
                    f"📝 <b>Buyurtma:</b>\\n{html.escape(text[:3500])}"
                )
                await _send(operator_id, notice)
            except (ValueError, HTTPException) as exc:
                logger.error("Operator notification failed: %s", type(exc).__name__)
        else:
            logger.warning("Order %s saved; operator chat ID is not configured", order_id)
        await _send(
            chat_id,
            "✅ Xabaringiz ARION buyurtmalar ro‘yxatiga saqlandi. "
            "Operator ko‘rib chiqib, Telegram orqali javob beradi. "
            "Bu avtomatik tasdiqlangan buyurtma yoki to‘lov emas."
        )
    return {"ok": True}


async def register_webhook_on_startup() -> dict[str, Any]:
    """Register Telegram webhook automatically on Render startup; no owner token needed."""
    if not BOT_TOKEN or not WEBHOOK_SECRET:
        reason = "Telegram token or webhook secret is not configured"
        logger.error("Telegram webhook registration skipped: %s (bot_token=%s, webhook_secret=%s)",
                     reason, bool(BOT_TOKEN), bool(WEBHOOK_SECRET))
        return {"ok": False, "reason": reason}
    base = "".join(os.getenv("RENDER_EXTERNAL_URL", "").split()).rstrip("/")
    if not base:
        reason = "RENDER_EXTERNAL_URL is not available"
        logger.error("Telegram webhook registration skipped: %s", reason)
        return {"ok": False, "reason": reason}
    try:
        result = await _telegram("setWebhook", {
            "url": base + "/v1/integrations/telegram/webhook",
            "secret_token": WEBHOOK_SECRET,
            "allowed_updates": ["message", "channel_post", "inline_query"],
            "drop_pending_updates": False,
        })
        registered = bool(result.get("result"))
        logger.info("Telegram webhook registration completed: registered=%s", registered)
        return {"ok": True, "registered": registered}
    except Exception as exc:
        # Startup must not be blocked by a temporary Telegram API outage.
        logger.error("Telegram webhook registration failed: %s", type(exc).__name__)
        return {"ok": False, "reason": type(exc).__name__}
