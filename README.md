# Reborn Doctor

A free check-up app for Reborn customers on Fire TV, Android TV boxes and Android phones.
One button works out why streams buffer and tells the customer how to fix it, or tells them it's our end.

## Set up (5 minutes, from your phone)

1. Add the Reborn server as a secret: repo **Settings → Secrets and variables → Actions → New repository secret**,
   name `PROVIDER_SERVER`, value e.g. `http://server.example:8080`. It never appears in the code or on screen.
2. Optional, in `app/src/main/java/com/reborn/doctor/Config.kt`:
   - `SUPPORT_WHATSAPP`: support number, e.g. `447700900123` (optional, makes the QR open WhatsApp)
   - `STATUS_URL`: raw link to `status.json` (optional, see below)
   - `REBORN_APP_PACKAGE`: package name of the Reborn TV app
   - `TEST_STREAM_ID`: a reliable 24/7 channel ID (optional)
3. Commit (or re-run the workflow). GitHub Actions builds the APK. Open **Actions → latest run → RebornDoctor-apk**.
4. Install with Downloader like any other APK.

## What it checks

| Check | What it catches |
|---|---|
| Service status | Known outages. Shows "It's not you, it's us" |
| Connection | Offline, Wi-Fi vs Ethernet, VPN on/off |
| Wi-Fi | Weak signal, slow 2.4 GHz band |
| DNS | ISP blocking the Reborn server (compares against Cloudflare DNS) |
| Account | Wrong login, expired or expiring, all connections used by other devices |
| Server response | Ping, jitter and lost replies to the Reborn server |
| Live channel test | Plays a real channel for ~10 s and measures start time and pauses (pauses = buffering) |
| Internet speed | General download speed (Cloudflare) |
| Clock | Wrong device time breaks the EPG and catch-up |
| Device | Low storage, low memory, days since last restart |
| **Diagnosis** | Puts it together, e.g. "internet is fast but channels pause, so your ISP is probably throttling: try a VPN" |

Results come with one-tap fixes (Wi-Fi settings, storage, clear Reborn's cache, date & time, re-login),
a QR code + 6-letter code for support, and a history of past checks.

## Announcing outages (status.json)

Edit `status.json` from your phone on GitHub:

```json
{ "level": "outage", "message": "Sports channels are down. Fix expected by 8pm." }
```

`level` can be `ok`, `issue` (shown as a warning) or `outage` (shown as "It's not you, it's us").
The repo (or wherever the file lives) must be public so the app can read it. Use the **Raw** link in `STATUS_URL`.

## Notes
- The live channel test briefly uses one of the customer's connections, then frees it straight away.
- The server sees User-Agent `RebornDoctor/1.0 (Android)` (change it in `Config.kt`). If the server only allows certain apps, allow this one.
- The release APK is signed with the debug key for now. Swap in the proper Reborn signing key later.
