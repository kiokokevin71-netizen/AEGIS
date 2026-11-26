# AEGIS Windows MetaTrader 5 Execution Bridge

Production-grade FastAPI execution bridge connecting the **AEGIS Android** trading dashboard to a locally running **MetaTrader 5** Windows desktop terminal logged into a **Deriv.com Limited** **Demo** trading account.

```text
AEGIS Android App
   │  HTTPS / Tailscale / WireGuard / LAN + Bearer Token (Keystore AES-256)
   ▼
AEGIS Windows Bridge (FastAPI + Pydantic + SQLite Audit)
   │  Official MetaTrader5 Python API (Local Desktop IPC)
   ▼
MetaTrader 5 Desktop Terminal (Windows)
   │
   ▼
Deriv.com Limited Demo Trading Server
```

---

## 1. Safety Guarantees

- **Execution disabled by default**: `execution_enabled` always initializes to `False` on startup and after any MT5 connection loss or restart.
- **Demo-only enforcement (`DEMO_ONLY`)**: Live (`REAL`) accounts are verified as read-only for telemetry and **rejected** on execution authorization and order submission.
- **Broker & server verification**: Verifies that MT5 reports `Deriv.com Limited` (never `Deriv (SVG) LLC`) and reads the real server name directly from MT5 rather than hardcoding it.
- **Zero MT5 passwords in Android**: MT5 account credentials reside only on the Windows host (`.env` or active MT5 terminal session). The Android app connects exclusively to the bridge via `AEGIS_BRIDGE_TOKEN`.
- **Mandatory risk & validation checks**: Every order checks terminal status, demo account verification, broker verification, symbol availability, quote staleness, spread limit, min/max/step volume, mandatory Stop-Loss, Stop-Level distance, duplicate-order window, and open exposure limits.

---

## 2. Prerequisites (Windows Host)

1. **Windows 10 / 11 (64-bit)**
2. **Python 3.11 or newer** (`python --version`)
3. **MetaTrader 5 Desktop Terminal** installed from Deriv and logged into your **Deriv.com Limited** **Demo** account.
4. Enable **Algo Trading** inside MT5 (`Tools -> Options -> Expert Advisors -> Allow algorithmic trading`) if you plan to authorize demo execution later.

---

## 3. Setup & Configuration

1. Open Command Prompt / PowerShell inside `windows_bridge\`.
2. Copy `.env.example` to `.env`:
   ```bat
   copy .env.example .env
   ```
3. Generate a strong random Bearer token (PowerShell):
   ```powershell
   [Convert]::ToBase64String((1..32 | ForEach-Object { Get-Random -Maximum 256 }))
   ```
4. Edit `.env` and configure:
   - `AEGIS_BRIDGE_TOKEN=<your-generated-random-token>`
   - `AEGIS_EXPECTED_BROKER=Deriv.com Limited`
   - `AEGIS_MT5_SERVER=` *(Leave blank to use and display the actual server name reported by your active MT5 terminal, or set it to strictly enforce a specific MT5 server name.)*
   - `AEGIS_HOST=127.0.0.1` *(Use `127.0.0.1` for local/SSH/Tailscale serve, or `0.0.0.0` behind firewall/VPN.)*
   - `AEGIS_PORT=8000`
   - Optional `AEGIS_MT5_LOGIN` / `AEGIS_MT5_PASSWORD` / `AEGIS_MT5_PATH` if you want the bridge to auto-login when launching MT5; otherwise leave blank to attach to the already logged-in MT5 desktop terminal.
   - Optional `AEGIS_SYMBOL_MAP={"XAUUSD":"XAUUSD.m"}` if your broker appends suffixes to `XAUUSD`, `EURUSD`, `GBPUSD`, `BTCUSD`.

---

## 4. Starting the Bridge

Run the startup launcher on Windows:

```bat
start_bridge.bat
```

This script automatically creates `.venv`, installs `requirements.txt`, verifies `.env`, and starts `uvicorn app.main:app`.

Verify bridge health locally:

```powershell
curl http://127.0.0.1:8000/health
```

Verify authenticated diagnostics:

```powershell
curl -H "Authorization: Bearer YOUR_TOKEN" http://127.0.0.1:8000/diagnostics
```

---

## 5. Connecting AEGIS Android Safely (Remote Access)

Do **not** expose an unencrypted HTTP bridge directly on the public internet. Choose one of:

1. **Tailscale (Recommended)**:
   - Install Tailscale on Windows and Android.
   - Either use your Windows Tailscale IP (`http://100.x.y.z:8000`) inside the encrypted Tailscale WireGuard tunnel, or run:
     ```bat
     tailscale serve https / http://127.0.0.1:8000
     ```
     and enter `https://<your-pc>.<tailnet>.ts.net` in the Android **Settings** tab.
2. **Android Emulator on the same Windows PC**:
   - Use `http://10.0.2.2:8000`.
3. **Private Home/Office Wi-Fi LAN**:
   - Set `AEGIS_HOST=0.0.0.0`, allow TCP port `8000` **only** on Private network profiles in Windows Defender Firewall, and use `http://<windows-lan-ip>:8000`.

In the **AEGIS Android** app -> **Settings**:
1. Enter the **Windows Bridge URL** and **Bridge Bearer Token**.
2. Tap **Test Connection** to verify `/health`, broker (`Deriv.com Limited`), actual MT5 server, and `DEMO_ONLY` mode.
3. Tap **Save & Connect Bridge**.
4. Tap **Start Scanning** to analyze live MT5 `XAUUSD`, `EURUSD`, `GBPUSD`, `BTCUSD` candles without placing orders.
5. Only when ready on your **Demo** account, use **Authorize Demo Execution** (requires explicit confirmation).

---

## 6. Bridge API Reference

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/health` | Public | Bridge status, MT5 connection, broker/server verification, operating state |
| `GET` | `/diagnostics` | Bearer | Terminal build, Python version, verified broker/server, uptime (no secrets) |
| `GET` | `/account` | Bearer | Live MT5 login, company, server, balance, equity, margin, free margin, margin level, leverage |
| `GET` | `/symbols` | Bearer | Discovered broker symbols & specs (`XAUUSD`, `EURUSD`, `GBPUSD`, `BTCUSD`) |
| `GET` | `/quotes/{symbol}` | Bearer | Live bid/ask, spread, specs, and M1/M5/M15 OHLC candles |
| `GET` | `/positions` | Bearer | Open MT5 positions |
| `GET` | `/orders` | Bearer | Open MT5 pending orders |
| `GET` | `/history?days=7` | Bearer | Closed MT5 deal history |
| `GET` | `/signals` | Bearer | Real-candle multi-indicator signals (decoupled from execution) |
| `POST` | `/orders/validate` | Bearer | Full pre-trade safety & broker verification dry-run |
| `POST` | `/orders/execute` | Bearer | Demo-only validated order submission to MT5 |
| `POST` | `/positions/close` | Bearer | Close open MT5 position by ticket |
| `POST` | `/positions/modify` | Bearer | Update SL/TP on an open MT5 position |
| `POST` | `/control/start` | Bearer | Start signal scanning and/or explicitly authorize `DEMO_ONLY` execution |
| `POST` | `/control/stop` | Bearer | Emergency stop scanning and/or disable execution |

---

## 7. Automated Tests

Bridge unit tests run on any OS (Windows or Linux) using `pytest` and a deterministic `FakeMT5Gateway` (live MT5 terminal execution must still be verified directly on Windows with MetaTrader 5 open):

```bash
cd windows_bridge
pytest tests/test_bridge.py -v
```

---

## 8. Building & Installing the Android APK

From the repository root:

- **Debug APK**:
  ```bash
  gradle :app:assembleDebug
  ```
  Output: `app/build/outputs/apk/debug/app-debug.apk`
- **Release APK** (requires keystore env vars `KEYSTORE_PATH`, `STORE_PASSWORD`, `KEY_PASSWORD`):
  ```bash
  gradle :app:assembleRelease
  ```

---

## 9. Troubleshooting

- **`HTTP 503: Bridge bearer token is not configured`**: Replace `CHANGE_ME_TO_A_STRONG_RANDOM_TOKEN` in `windows_bridge/.env` with your real random token.
- **`HTTP 503: MT5 terminal is unavailable`**: Launch MetaTrader 5 Desktop on Windows and ensure you are signed in (check bottom-right connection bars in MT5).
- **`Broker mismatch: expected 'Deriv.com Limited'`**: Check `Journal` / `Account` in MT5 to confirm your account company is `Deriv.com Limited`.
- **`Execution is DISABLED by safety policy`**: Execution resets to `false` on every bridge restart or MT5 reconnect. Re-authorize Demo execution explicitly from the Android Settings tab.
- **`Android Cleartext HTTP blocked`**: Public `http://` URLs to non-local hosts are restricted; use `https://` (e.g., Tailscale Serve / reverse proxy), `http://10.0.2.2:8000` (emulator), or a private LAN/Tailscale IP (`192.168.x.x`, `10.x.x.x`, `100.64.x.x-100.127.x.x`).
