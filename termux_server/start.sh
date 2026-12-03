#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
if [ ! -d ".venv" ]; then python -m venv .venv; fi
. .venv/bin/activate
python -m pip install --upgrade pip
pip install -r requirements.txt
mkdir -p data
if [ ! -f data/local.token ]; then
  python -c 'import secrets,pathlib; p=pathlib.Path("data/local.token"); p.write_text(secrets.token_urlsafe(48)); p.chmod(0o600)'
fi
echo "ARION lokal server: http://127.0.0.1:8765"
echo "Token fayli: termux_server/data/local.token (uni hech kimga yubormang)"
exec uvicorn main:app --host 127.0.0.1 --port 8765
