#!/usr/bin/env python3
"""ARION local-first API for Termux. Binds to loopback only."""
from __future__ import annotations
import json, os, secrets, sqlite3, time
from pathlib import Path
from typing import Any
from fastapi import FastAPI, Header, HTTPException
from pydantic import BaseModel, Field

ROOT = Path(__file__).resolve().parent
DATA = Path(os.environ.get("ARION_DATA_DIR", str(ROOT / "data")))
DATA.mkdir(parents=True, exist_ok=True)
DB = DATA / "arion-local.sqlite3"
TOKEN_FILE = DATA / "local.token"

def load_token() -> str:
    if TOKEN_FILE.exists():
        token = TOKEN_FILE.read_text().strip()
        if len(token) >= 32:
            return token
    token = secrets.token_urlsafe(48)
    TOKEN_FILE.write_text(token)
    try: TOKEN_FILE.chmod(0o600)
    except OSError: pass
    return token

TOKEN = load_token()
app = FastAPI(title="ARION Local Server", version="5.0.0")

def connect():
    db = sqlite3.connect(DB, timeout=15)
    db.row_factory = sqlite3.Row
    return db

def init_db():
    with connect() as db:
        db.execute("""CREATE TABLE IF NOT EXISTS tasks (
            id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL,
            details TEXT NOT NULL DEFAULT '', state TEXT NOT NULL DEFAULT 'draft',
            created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)""")
        db.execute("""CREATE TABLE IF NOT EXISTS ledger (
            id INTEGER PRIMARY KEY AUTOINCREMENT, label TEXT NOT NULL,
            amount_minor INTEGER NOT NULL CHECK(amount_minor >= 0),
            currency TEXT NOT NULL, kind TEXT NOT NULL CHECK(kind IN ('income','expense')),
            verified INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)""")
        db.execute("""CREATE TABLE IF NOT EXISTS products (
            id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL,
            description TEXT NOT NULL DEFAULT '', status TEXT NOT NULL DEFAULT 'draft',
            price_minor INTEGER NOT NULL DEFAULT 0, currency TEXT NOT NULL DEFAULT 'UZS',
            created_at INTEGER NOT NULL)""")
        db.execute("PRAGMA journal_mode=WAL")
init_db()

def authorize(authorization: str | None):
    if not authorization or not secrets.compare_digest(authorization, "Bearer " + TOKEN):
        raise HTTPException(status_code=401, detail="Ruxsat berilmadi")

class TaskIn(BaseModel):
    title: str = Field(min_length=1, max_length=200)
    details: str = Field(default="", max_length=5000)

class LedgerIn(BaseModel):
    label: str = Field(min_length=1, max_length=200)
    amount_minor: int = Field(ge=0, le=10**15)
    currency: str = Field(default="UZS", min_length=3, max_length=8)
    kind: str = Field(pattern="^(income|expense)$")
    verified: bool = False

class ProductIn(BaseModel):
    title: str = Field(min_length=1, max_length=200)
    description: str = Field(default="", max_length=10000)
    price_minor: int = Field(default=0, ge=0, le=10**15)
    currency: str = Field(default="UZS", min_length=3, max_length=8)

@app.get("/health")
def health():
    return {"ok": True, "service": "ARION Local Server", "version": "5.0.0", "storage": "sqlite", "ai_mode": "not_configured"}

@app.get("/v1/status")
def status(authorization: str | None = Header(default=None)):
    authorize(authorization)
    with connect() as db:
        counts = {table: db.execute(f"SELECT COUNT(*) FROM {table}").fetchone()[0] for table in ("tasks","products","ledger")}
    return {"active": True, "mode": "phone-local", "database": str(DB), "counts": counts, "real_money_custody": False}

@app.get("/v1/tasks")
def list_tasks(authorization: str | None = Header(default=None)):
    authorize(authorization)
    with connect() as db:
        rows = db.execute("SELECT * FROM tasks ORDER BY id DESC LIMIT 200").fetchall()
    return {"items": [dict(r) for r in rows]}

@app.post("/v1/tasks")
def add_task(item: TaskIn, authorization: str | None = Header(default=None)):
    authorize(authorization); now = int(time.time())
    with connect() as db:
        cur = db.execute("INSERT INTO tasks(title,details,created_at,updated_at) VALUES(?,?,?,?)", (item.title,item.details,now,now))
        row = db.execute("SELECT * FROM tasks WHERE id=?", (cur.lastrowid,)).fetchone()
    return dict(row)

@app.get("/v1/products")
def list_products(authorization: str | None = Header(default=None)):
    authorize(authorization)
    with connect() as db:
        rows = db.execute("SELECT * FROM products ORDER BY id DESC LIMIT 200").fetchall()
    return {"items": [dict(r) for r in rows]}

@app.post("/v1/products")
def add_product(item: ProductIn, authorization: str | None = Header(default=None)):
    authorize(authorization); now = int(time.time())
    with connect() as db:
        cur = db.execute("INSERT INTO products(title,description,price_minor,currency,created_at) VALUES(?,?,?,?,?)", (item.title,item.description,item.price_minor,item.currency,now))
        row = db.execute("SELECT * FROM products WHERE id=?", (cur.lastrowid,)).fetchone()
    return dict(row)

@app.get("/v1/ledger")
def list_ledger(authorization: str | None = Header(default=None)):
    authorize(authorization)
    with connect() as db:
        rows = db.execute("SELECT * FROM ledger ORDER BY id DESC LIMIT 500").fetchall()
    return {"items": [dict(r) for r in rows], "note": "Hisob yozuvlari bankdagi haqiqiy tushumni o'z-o'zidan tasdiqlamaydi."}

@app.post("/v1/ledger")
def add_ledger(item: LedgerIn, authorization: str | None = Header(default=None)):
    authorize(authorization); now = int(time.time())
    with connect() as db:
        cur = db.execute("INSERT INTO ledger(label,amount_minor,currency,kind,verified,created_at) VALUES(?,?,?,?,?,?)", (item.label,item.amount_minor,item.currency.upper(),item.kind,int(item.verified),now))
        row = db.execute("SELECT * FROM ledger WHERE id=?", (cur.lastrowid,)).fetchone()
    return dict(row)

@app.get("/v1/report")
def report(authorization: str | None = Header(default=None)):
    authorize(authorization)
    with connect() as db:
        tasks = db.execute("SELECT state,COUNT(*) n FROM tasks GROUP BY state").fetchall()
        products = db.execute("SELECT status,COUNT(*) n FROM products GROUP BY status").fetchall()
        money = db.execute("""SELECT currency,kind,SUM(amount_minor) total,
            SUM(CASE WHEN verified=1 THEN amount_minor ELSE 0 END) verified_total
            FROM ledger GROUP BY currency,kind""").fetchall()
    return {"tasks": [dict(x) for x in tasks], "products": [dict(x) for x in products], "ledger": [dict(x) for x in money], "generated_at": int(time.time())}
